package nz.amldock.document.uploadlink;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.document.uploadlink.dto.UploadLinkDto;
import nz.amldock.document.uploadlink.dto.UploadLinkViewDto;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.email.UploadLinkEmail;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The staff side of a deal's upload link: make one, stop it, email it. Everyone who may add documents
 * to the deal may do all three; anyone else who can read the deal sees how the link is going, but
 * never the link. {@link GuestUploadService} is the customer's side.
 */
@Service
public class UploadLinkService {

    private static final Logger log = LoggerFactory.getLogger(UploadLinkService.class);
    /** How long someone is kept waiting to hear that the email went. */
    private static final long SEND_TIMEOUT_SECONDS = 15;

    private final DealUploadLinkRepository links;
    private final UploadLinkTokens tokens;
    private final UploadLinkSettings settings;
    private final DealRepository deals;
    private final FirmBranchRepository branches;
    private final RealEstateFirmRepository firms;
    private final UserRepository users;
    private final DealLifecycleService lifecycle;
    private final AuditService audit;
    private final UploadLinkEmail linkEmail;
    private final EmailService email;
    private final TransactionTemplate tx;

    public UploadLinkService(DealUploadLinkRepository links, UploadLinkTokens tokens, UploadLinkSettings settings,
                             DealRepository deals, FirmBranchRepository branches, RealEstateFirmRepository firms,
                             UserRepository users, DealLifecycleService lifecycle, AuditService audit,
                             UploadLinkEmail linkEmail, EmailService email, PlatformTransactionManager transactions) {
        this.links = links;
        this.tokens = tokens;
        this.settings = settings;
        this.deals = deals;
        this.branches = branches;
        this.firms = firms;
        this.users = users;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.linkEmail = linkEmail;
        this.email = email;
        this.tx = new TransactionTemplate(transactions);
    }

    @Transactional(readOnly = true)
    public UploadLinkViewDto view(Long dealId) {
        Deal deal = mustLoadDeal(dealId);
        lifecycle.assertCanRead(deal, currentPrincipal(), firmIdFor(deal));
        return viewOf(deal);
    }

    @Transactional
    public UploadLinkViewDto create(Long dealId) {
        Deal deal = mustLoadForWrite(dealId);
        links.lockDeal(dealId);
        UserPrincipal actor = currentPrincipal();
        Instant now = Instant.now();

        links.findLockedCurrent(dealId).ifPresent(current -> {
            if (current.status(now) == UploadLinkStatus.WORKING) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "This deal already has a working upload link. Stop it first to make a new one.");
            }
            current.end(now);
            // Now, not at commit: Hibernate inserts before it updates, and there is one current link per deal.
            links.saveAndFlush(current);
        });
        if (links.countByCreatedByUserIdAndCreatedAtAfter(actor.id(), now.minus(Duration.ofDays(1)))
                >= settings.linksPerUserPerDay()) {
            log.warn("User {} has made {} upload links in a day", actor.id(), settings.linksPerUserPerDay());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "You've made " + settings.linksPerUserPerDay()
                    + " upload links in the last 24 hours. Try again later.");
        }

        String nonce = tokens.newNonce();
        links.saveAndFlush(new DealUploadLink(dealId, actor.id(), nonce,
                UploadLinkTokens.hash(tokens.tokenFor(nonce)), now.plus(settings.ttl()), settings.maxFiles()));
        audit.record(AuditAction.UPLOAD_LINK_CREATED, "Deal", dealId,
                "Created a customer upload link for deal " + dealId);
        return viewOf(deal);
    }

    /** Ends a link now. Files already received stay. Stopping one that is no longer working does nothing. */
    @Transactional
    public UploadLinkViewDto stop(Long dealId, Long linkId) {
        Deal deal = mustLoadForWrite(dealId);
        DealUploadLink link = mustLoadLink(dealId, linkId);
        Instant now = Instant.now();
        if (link.status(now) == UploadLinkStatus.WORKING) {
            link.end(now);
            audit.record(AuditAction.UPLOAD_LINK_STOPPED, "Deal", dealId,
                    "Stopped the customer upload link for deal " + dealId);
        }
        return viewOf(deal);
    }

    /**
     * Emails a working link, once. Sent to the wrong person, it should be stopped and replaced rather
     * than sent again.
     *
     * <p>Marked as emailed before the message is handed over, under the link's lock, so two people
     * sending at once send one. No transaction is open while it goes.
     */
    public UploadLinkViewDto email(Long dealId, Long linkId, String to) {
        UserPrincipal actor = currentPrincipal();
        EmailMessage message = tx.execute(t -> claimEmail(dealId, linkId, to, actor));
        boolean sent;
        try {
            sent = deliver(message, dealId, linkId, actor).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // Still queued. It counts as sent unless it fails later, which undoes the mark.
            sent = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sent = true;
        } catch (ExecutionException e) {
            log.error("Could not finish emailing upload link {}", linkId, e);
            sent = false;
        }
        if (!sent) {
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Could not send the email. Try again in a moment, or copy the link and send it yourself.");
        }
        return tx.execute(t -> viewOf(mustLoadDeal(dealId)));
    }

    private EmailMessage claimEmail(Long dealId, Long linkId, String to, UserPrincipal actor) {
        Deal deal = mustLoadForWrite(dealId);
        DealUploadLink link = mustLoadLink(dealId, linkId);
        Instant now = Instant.now();
        String url = link.status(now) == UploadLinkStatus.WORKING
                ? tokens.tokenOf(link).map(settings::urlFor).orElse(null) : null;
        if (url == null) {
            throw new ApiException(HttpStatus.CONFLICT, "This link no longer works. Create a new one to send.");
        }
        if (link.getEmailedAt() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "This link has already been emailed to "
                    + link.getEmailedTo() + ". Stop it and create a new one to send another.");
        }
        link.emailed(to, now);
        RealEstateFirm firm = firms.findById(firmIdFor(deal))
                .orElseThrow(() -> new NotFoundException("Reporting entity not found"));
        String sender = users.findById(actor.id()).map(User::getFullName)
                .orElseThrow(() -> new NotFoundException("User not found"));
        return linkEmail.render(to, sender, firm.getName(), url, link.getMaxFiles(), link.getExpiresAt(),
                firm.getCountry());
    }

    /** Sends, then audits it or takes the mark off again. That runs even if nobody is still waiting. */
    private CompletableFuture<Boolean> deliver(EmailMessage message, Long dealId, Long linkId, UserPrincipal actor) {
        CompletableFuture<Boolean> sending;
        try {
            sending = email.send(message);
        } catch (RuntimeException e) {
            sending = CompletableFuture.failedFuture(e);
        }
        return sending.handle((ok, failure) -> {
            boolean sent = failure == null && Boolean.TRUE.equals(ok);
            if (!sent) log.warn("Upload link {} could not be emailed", linkId, failure);
            try {
                tx.executeWithoutResult(t -> links.findLocked(linkId).ifPresent(link -> {
                    if (sent) {
                        audit.recordForUser(actor.id(), actor.email(), AuditAction.UPLOAD_LINK_EMAILED, "Deal", dealId,
                                "Emailed the customer upload link for deal " + dealId + " to " + message.to());
                    } else {
                        link.notEmailed();
                    }
                }));
            } catch (RuntimeException e) {
                log.error("Could not record that emailing upload link {} {}", linkId, sent ? "worked" : "failed", e);
            }
            return sent;
        });
    }

    private UploadLinkViewDto viewOf(Deal deal) {
        boolean mayCreate = mayAddDocuments(deal);
        UploadLinkDto link = links.findFirstByDealIdOrderByIdDesc(deal.getId())
                .map(l -> toDto(l, mayCreate)).orElse(null);
        return new UploadLinkViewDto(mayCreate, settings.maxFiles(), settings.ttl().toMinutes(), link);
    }

    private UploadLinkDto toDto(DealUploadLink l, boolean showUrl) {
        UploadLinkStatus status = l.status(Instant.now());
        String url = showUrl && status == UploadLinkStatus.WORKING
                ? tokens.tokenOf(l).map(settings::urlFor).orElse(null) : null;
        return new UploadLinkDto(l.getId(), status, url, l.getExpiresAt(), l.getMaxFiles(), l.getReceivedCount(),
                users.findById(l.getCreatedByUserId()).map(User::getFullName).orElse(null),
                l.getCreatedAt(), l.getEmailedTo(), l.getEmailedAt());
    }

    private boolean mayAddDocuments(Deal deal) {
        try {
            lifecycle.assertCanUploadDocuments(deal, currentPrincipal(), firmIdFor(deal));
            return true;
        } catch (ApiException e) {
            return false;
        }
    }

    private Deal mustLoadForWrite(Long dealId) {
        Deal deal = mustLoadDeal(dealId);
        lifecycle.assertCanUploadDocuments(deal, currentPrincipal(), firmIdFor(deal));
        return deal;
    }

    private DealUploadLink mustLoadLink(Long dealId, Long linkId) {
        return links.findLocked(linkId).filter(l -> l.getDealId().equals(dealId))
                .orElseThrow(() -> new NotFoundException("Upload link " + linkId + " not found"));
    }

    private Deal mustLoadDeal(Long dealId) {
        return deals.findById(dealId).orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
    }

    private Long firmIdFor(Deal deal) {
        return branches.findById(deal.getFirmBranchId()).map(FirmBranch::getRealEstateFirmId).orElse(null);
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new ForbiddenException("Not authenticated");
    }
}
