package nz.amldock.document.uploadlink;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentService;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.document.OcrStatus;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.document.uploadlink.dto.GuestLinkDto;
import nz.amldock.document.uploadlink.dto.GuestReceiptDto;
import nz.amldock.document.uploadlink.dto.GuestUploadDto;
import nz.amldock.document.uploadlink.dto.GuestUploadRequest;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.User;
import nz.amldock.user.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The customer's side of an upload link. Nobody is signed in here: holding the link is the only proof
 * there is, so all it can do is add a file. Nothing already on the deal can be read through it.
 *
 * <p>Whether the deal still takes documents is asked on every call, so verifying or closing a deal, or
 * deactivating its branch or firm, shuts the link at once.
 */
@Service
public class GuestUploadService {

    /**
     * How long past a link's expiry a file already on its way may still be confirmed: the life of its
     * upload address, plus time for a slow phone to finish sending.
     */
    private static final Duration SENDING_TIME = Duration.ofMinutes(5);

    private final DealUploadLinkRepository links;
    private final UploadLinkSettings settings;
    private final DocumentRepository documents;
    private final DealRepository deals;
    private final FirmBranchRepository branches;
    private final RealEstateFirmRepository firms;
    private final UserRepository users;
    private final FileStorageService storage;
    private final AuditService audit;

    public GuestUploadService(DealUploadLinkRepository links, UploadLinkSettings settings, DocumentRepository documents,
                              DealRepository deals, FirmBranchRepository branches, RealEstateFirmRepository firms,
                              UserRepository users, FileStorageService storage, AuditService audit) {
        this.links = links;
        this.settings = settings;
        this.documents = documents;
        this.deals = deals;
        this.branches = branches;
        this.firms = firms;
        this.users = users;
        this.storage = storage;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public GuestLinkDto view(String token) {
        DealUploadLink link = links.findByTokenHash(UploadLinkTokens.hash(token))
                .orElseThrow(GuestUploadService::unknownLink);
        RealEstateFirm firm = openFirm(link).orElse(null);
        UploadLinkStatus status = link.status(Instant.now());
        if (status == UploadLinkStatus.WORKING && firm == null) status = UploadLinkStatus.STOPPED;
        boolean named = firm != null && (status == UploadLinkStatus.WORKING || status == UploadLinkStatus.FULL);
        return new GuestLinkDto(status,
                named ? firm.getName() : null,
                named ? users.findById(link.getCreatedByUserId()).map(User::getFullName).orElse(null) : null,
                link.getExpiresAt(), link.getMaxFiles(), link.getReceivedCount(),
                settings.maxBytes(), GuestFileRules.EXTENSIONS);
    }

    /** Reserves one of the link's places for a file and says where to send its bytes. */
    @Transactional
    public GuestUploadDto start(String token, GuestUploadRequest req) {
        DealUploadLink link = mustLock(token);
        Instant now = Instant.now();
        assertUsable(link, now, link.getExpiresAt());

        String filename = GuestFileRules.cleanName(req.filename());
        String contentType = GuestFileRules.contentTypeFor(filename);
        if (req.sizeBytes() > settings.maxBytes()) {
            throw new BadRequestException("This file is over the " + (settings.maxBytes() / 1024 / 1024) + " MB limit");
        }
        if (link.getAttemptCount() >= settings.maxAttempts()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                    "This link has been tried too many times. Ask for a new one.");
        }
        long sending = documents.countByUploadLinkIdAndStatusAndCreatedAtAfter(
                link.getId(), DocumentStatus.PENDING, now.minus(settings.uploadTtl()));
        if (link.getReceivedCount() + sending >= link.getMaxFiles()) {
            throw new ApiException(HttpStatus.CONFLICT, "This link takes " + link.getMaxFiles()
                    + " files, and the rest are still being sent. Try again in a few minutes.");
        }
        link.attempted();

        Document d = new Document();
        d.setS3Key(DocumentService.buildKey(link.getDealId(), null, filename));
        d.setOriginalFilename(filename);
        d.setContentType(contentType);
        d.setSizeBytes(req.sizeBytes());
        d.setDocumentType(DocumentType.OTHER);
        d.setStatus(DocumentStatus.PENDING);
        d.setDealId(link.getDealId());
        d.setUploadLinkId(link.getId());
        // The column needs a person. Whoever asked for the files answers for them, and may delete them.
        d.setUploadedByUserId(link.getCreatedByUserId());
        d.setOcrStatus(OcrStatus.NOT_APPLICABLE);
        Document saved = documents.save(d);

        String url = storage.presignIncomingUpload(saved.getS3Key(), contentType, req.sizeBytes(), settings.uploadTtl());
        return new GuestUploadDto(saved.getId(), url, contentType, (int) settings.uploadTtl().toSeconds());
    }

    /**
     * Puts a file that has arrived on the deal. One that isn't what its name says is deleted, and that
     * is kept although the call fails.
     */
    @Transactional(noRollbackFor = NotWhatItSaysException.class)
    public GuestReceiptDto confirm(String token, Long fileId) {
        DealUploadLink link = mustLock(token);
        Document doc = documents.findByIdAndUploadLinkId(fileId, link.getId())
                .filter(d -> d.getStatus() != DocumentStatus.DELETED)
                .orElseThrow(() -> new NotFoundException("File not found"));
        if (doc.getStatus() == DocumentStatus.ACTIVE) return receipt(link); // already confirmed
        assertUsable(link, Instant.now(), link.getExpiresAt().plus(settings.uploadTtl()).plus(SENDING_TIME));

        // Off the key the upload address writes to first, so what is checked is what is kept.
        long size = storage.promoteUpload(doc.getS3Key()).orElseThrow(
                () -> new BadRequestException("This file didn't arrive. Try sending it again."));
        Optional<String> actual = GuestFileRules.detect(doc.getContentType(),
                storage.readHead(doc.getS3Key(), GuestFileRules.HEAD_BYTES));
        if (actual.isEmpty()) {
            storage.delete(doc.getS3Key());
            doc.setStatus(DocumentStatus.DELETED);
            throw new NotWhatItSaysException();
        }
        doc.setContentType(actual.get());
        doc.setSizeBytes(size);
        doc.setStatus(DocumentStatus.ACTIVE);
        link.received();
        // Under whoever made the link, so the firm finds it in its own trail. The address is the customer's.
        audit.recordForUser(link.getCreatedByUserId(),
                users.findById(link.getCreatedByUserId()).map(User::getEmail).orElse(null),
                AuditAction.DOCUMENT_RECEIVED, "Document", doc.getId(),
                "Customer sent " + doc.getOriginalFilename() + " through the upload link for deal " + doc.getDealId());
        return receipt(link);
    }

    private static GuestReceiptDto receipt(DealUploadLink link) {
        return new GuestReceiptDto(link.getReceivedCount(), link.getMaxFiles());
    }

    private DealUploadLink mustLock(String token) {
        return links.findLockedByTokenHash(UploadLinkTokens.hash(token)).orElseThrow(GuestUploadService::unknownLink);
    }

    private void assertUsable(DealUploadLink link, Instant now, Instant until) {
        UploadLinkStatus status = link.status(now);
        if (status == UploadLinkStatus.FULL) {
            throw gone("This link has received all " + link.getMaxFiles() + " files it can take.");
        }
        if (status == UploadLinkStatus.STOPPED || openFirm(link).isEmpty()) {
            throw gone("This link is no longer in use. Ask the person who sent it for a new one.");
        }
        if (!now.isBefore(until)) {
            throw gone("This link has expired. Ask the person who sent it for a new one.");
        }
    }

    /** The firm behind the link, or empty when its deal no longer takes documents. */
    private Optional<RealEstateFirm> openFirm(DealUploadLink link) {
        Deal deal = deals.findById(link.getDealId()).orElse(null);
        if (deal == null || !DealLifecycleService.isOpen(deal.getStatus())) return Optional.empty();
        return branches.findById(deal.getFirmBranchId()).filter(FirmBranch::isActive)
                .flatMap(b -> firms.findById(b.getRealEstateFirmId())).filter(RealEstateFirm::isActive);
    }

    private static ApiException gone(String message) {
        return new ApiException(HttpStatus.GONE, message);
    }

    static NotFoundException unknownLink() {
        return new NotFoundException("This link isn't valid. Check you opened all of it, or ask for a new one.");
    }

    /** Its own type so the deletion it follows is committed. */
    static final class NotWhatItSaysException extends ApiException {
        NotWhatItSaysException() {
            super(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "This file is damaged or isn't the type its name says. Send a PDF, a photo or a Word (.docx) file.");
        }
    }
}
