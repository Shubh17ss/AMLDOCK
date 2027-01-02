package nz.amldock.eiv;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.document.OcrStatus;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.ownership.VerificationReset;
import nz.amldock.property.PropertyRepository;
import nz.amldock.user.User;
import nz.amldock.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Takes one check at a time through its conversation with the EIV service: ask for the result, file
 * the report on the owner, have the service erase its copy.
 *
 * <p>Every step can be repeated. The report goes to a key fixed by the check and the row is locked
 * while it is filed, so a retry after a crash overwrites the same object and files one document.
 * No transaction is open during a network call.
 */
@Service
public class EivCheckWorker {

    private static final Logger log = LoggerFactory.getLogger(EivCheckWorker.class);

    /** Longer than every network call one check can make, so two workers never hold the same one. */
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(5);
    /** The EIV service keeps uncollected photos for a day. After that there is nothing to wait for. */
    private static final Duration GIVE_UP_AFTER = Duration.ofHours(25);

    /** Most people do the check soon after getting the link. One left for later is asked about less. */
    private static final Duration POLL_OFTEN_FOR = Duration.ofHours(1);

    private final EivCheckRepository checks;
    private final EivClient client;
    private final EivSettings settings;
    private final FileStorageService storage;
    private final DocumentRepository documents;
    private final DealRepository deals;
    private final PropertyRepository properties;
    private final UserRepository users;
    private final VerificationReset verificationReset;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public EivCheckWorker(EivCheckRepository checks,
                          EivClient client,
                          EivSettings settings,
                          FileStorageService storage,
                          DocumentRepository documents,
                          DealRepository deals,
                          PropertyRepository properties,
                          UserRepository users,
                          VerificationReset verificationReset,
                          AuditService audit,
                          PlatformTransactionManager transactions) {
        this.checks = checks;
        this.client = client;
        this.settings = settings;
        this.storage = storage;
        this.documents = documents;
        this.deals = deals;
        this.properties = properties;
        this.users = users;
        this.verificationReset = verificationReset;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
    }

    public List<Long> claim(int batchSize) {
        return tx.execute(t -> {
            List<Long> ids = checks.findDueIds(batchSize);
            if (!ids.isEmpty()) checks.holdUntil(ids, Instant.now().plus(LEASE));
            return ids;
        });
    }

    public void run(Long checkId) {
        EivCheck check = checks.findById(checkId).orElse(null);
        if (check == null) return;   // the owner was removed after the claim
        try {
            if (check.getStatus() == EivCheckStatus.PENDING) ask(check);
            else erase(check);
        } catch (RuntimeException e) {
            tryLater(checkId, e);
        }
    }

    private void ask(EivCheck check) {
        if (!dealIsOpen(check)) {
            settle(check, EivCheckStatus.CANCELLED, AuditAction.EIV_CHECK_CANCELLED,
                    "stopped, because the deal is no longer open");
            return;
        }
        Optional<EivClient.Result> found = client.result(check.getRemoteId());
        String status = found.map(EivClient.Result::status).orElse("EXPIRED");
        switch (status) {
            case "COMPLETED" -> complete(check, found.orElseThrow());
            case "EXPIRED" -> settle(check, EivCheckStatus.EXPIRED, AuditAction.EIV_CHECK_EXPIRED,
                    "ran out before it was finished");
            default -> tx.executeWithoutResult(t -> checks.findLocked(check.getId())
                    .filter(c -> c.getStatus() == EivCheckStatus.PENDING)
                    .ifPresent(c -> {
                        c.setFailedPolls(0);
                        Instant now = Instant.now();
                        c.setNextPollAt(now.plus(now.isBefore(c.getCreatedAt().plus(POLL_OFTEN_FOR))
                                ? settings.pollEvery() : settings.pollLaterEvery()));
                    }));
        }
    }

    private void complete(EivCheck check, EivClient.Result result) {
        // Someone who chose another way took no photos we may keep, so there is no report.
        boolean hasReport = !"ALTERNATIVE_REQUESTED".equals(result.outcome());
        String key = "deals/" + check.getDealId() + "/nodes/" + check.getOwnershipNodeId()
                + "/eiv-" + check.getRemoteId() + ".pdf";
        long size = 0;
        if (hasReport) {
            byte[] pdf = client.report(check.getRemoteId(), check.getSubjectName(), check.getSubjectDob(),
                    propertyOf(check), users.findById(check.getRequestedByUserId())
                            .map(EivCheckService::nameOf).orElse(null));
            storage.put(key, "application/pdf", pdf);
            size = pdf.length;
        }
        long bytes = size;
        boolean filed = Boolean.TRUE.equals(tx.execute(t -> {
            if (checks.lockOwner(check.getOwnershipNodeId()).isEmpty()) return false;
            EivCheck c = checks.findLocked(check.getId()).orElse(null);
            if (c == null) return false;
            // Another worker got here first. The object belongs to the document it filed.
            if (c.getStatus() == EivCheckStatus.COMPLETED) return true;
            // Replaced, or the deal signed off, while we were collecting it.
            if (c.getStatus() != EivCheckStatus.PENDING || !dealIsOpen(c)) return false;
            c.record(result);
            c.settle(EivCheckStatus.COMPLETED, Instant.now());
            if (hasReport) c.setDocumentId(file(c, key, bytes).getId());
            record(c, AuditAction.EIV_CHECK_COMPLETED, "completed: " + switch (String.valueOf(result.outcome())) {
                case "MATCH" -> "face matches the ID, ID verification pending";
                case "NO_MATCH" -> "face does not match the ID";
                case "ALTERNATIVE_REQUESTED" -> "they asked to be identified another way";
                default -> "needs review";
            });
            return true;
        }));
        if (!filed) {
            if (hasReport) storage.delete(key);
            // Comes straight back, to be cancelled or erased for what it now is.
            tx.executeWithoutResult(t -> checks.findLocked(check.getId()).ifPresent(c -> c.setNextPollAt(Instant.now())));
        }
    }

    private Document file(EivCheck c, String key, long size) {
        Document d = new Document();
        d.setS3Key(key);
        d.setOriginalFilename("Remote identity check.pdf");
        d.setContentType("application/pdf");
        d.setSizeBytes(size);
        d.setDocumentType(DocumentType.ELECTRONIC_ID_VERIFICATION_RESULT);
        d.setStatus(DocumentStatus.ACTIVE);
        d.setDealId(c.getDealId());
        d.setOwnershipNodeId(c.getOwnershipNodeId());
        d.setUploadedByUserId(c.getRequestedByUserId());
        d.setOcrStatus(OcrStatus.NOT_APPLICABLE);
        Document saved = documents.save(d);
        // New evidence on an owner already verified: the decision did not see it.
        verificationReset.clearForDocument(saved, "remote identity check added");
        return saved;
    }

    private void erase(EivCheck check) {
        client.delete(check.getRemoteId());
        tx.executeWithoutResult(t -> checks.findLocked(check.getId()).ifPresent(EivCheck::erasedRemotely));
    }

    private void settle(EivCheck check, EivCheckStatus status, AuditAction action, String what) {
        tx.executeWithoutResult(t -> checks.findLocked(check.getId())
                .filter(c -> c.getStatus() == EivCheckStatus.PENDING)
                .ifPresent(c -> {
                    c.settle(status, Instant.now());
                    record(c, action, what);
                }));
    }

    private void tryLater(Long checkId, RuntimeException cause) {
        tx.executeWithoutResult(t -> checks.findLocked(checkId).ifPresent(c -> {
            Instant now = Instant.now();
            int failed = c.getFailedPolls() + 1;
            log.warn("EIV check {} could not be processed, attempt {}", checkId, failed, cause);
            if (now.isAfter(c.getLinkExpiresAt().plus(GIVE_UP_AFTER))) {
                if (c.getStatus() == EivCheckStatus.PENDING) {
                    c.settle(EivCheckStatus.EXPIRED, now);
                    record(c, AuditAction.EIV_CHECK_EXPIRED, "ended, because its result could not be collected");
                }
                // The service has deleted the photos by itself by now.
                c.erasedRemotely();
                return;
            }
            long seconds = settings.pollEvery().toSeconds() << Math.min(failed, 5);
            c.setFailedPolls(failed);
            c.setNextPollAt(now.plusSeconds(Math.min(seconds, MAX_BACKOFF.toSeconds())));
        }));
    }

    private boolean dealIsOpen(EivCheck check) {
        return deals.findById(check.getDealId()).map(Deal::getStatus).filter(DealLifecycleService::isOpen).isPresent();
    }

    private String propertyOf(EivCheck check) {
        return deals.findById(check.getDealId()).map(Deal::getPropertyId).flatMap(properties::findById)
                .map(DealService::formatAddress).orElse(null);
    }

    /** Audits under the person who made the link, so the row stays visible in their firm's trail. */
    private void record(EivCheck c, AuditAction action, String what) {
        audit.recordForUser(c.getRequestedByUserId(),
                users.findById(c.getRequestedByUserId()).map(User::getEmail).orElse(null),
                action, "OwnershipNode", c.getOwnershipNodeId(),
                "Remote identity check for \"" + c.getSubjectName() + "\" " + what);
    }
}
