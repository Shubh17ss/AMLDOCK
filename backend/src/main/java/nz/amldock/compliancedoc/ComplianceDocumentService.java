package nz.amldock.compliancedoc;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.audit.dto.AuditLogDto;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.compliancedoc.dto.ComplianceDocumentDto;
import nz.amldock.compliancedoc.dto.ComplianceUploadUrlRequest;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.dto.DownloadUrlResponse;
import nz.amldock.document.dto.UploadUrlResponse;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Firm-level compliance documents (risk assessment / compliance programme / annual report).
 * Versioned per firm + category; bytes flow client-to-S3 via the same presigned flow as
 * deal documents. Scope: users see their own firm's register; ROOT manages a platform-level
 * (firm-less) register.
 */
@Service
public class ComplianceDocumentService {

    /** Audit entityType for compliance-document rows. */
    private static final String ENTITY_TYPE = "ComplianceDocument";
    /** Audit entityType for the per-register review schedule. */
    private static final String REVIEW_ENTITY_TYPE = "DocumentReview";

    private final ComplianceDocumentRepository docs;
    private final DocumentReviewRepository reviews;
    private final UserRepository users;
    private final FirmBranchRepository branches;
    private final ScopeStatusGuard scope;
    private final FileStorageService storage;
    private final AuditService audit;
    private final long maxBytes;
    private final Duration uploadTtl;
    private final Duration downloadTtl;

    public ComplianceDocumentService(ComplianceDocumentRepository docs,
                                     DocumentReviewRepository reviews,
                                     UserRepository users,
                                     FirmBranchRepository branches,
                                     ScopeStatusGuard scope,
                                     FileStorageService storage,
                                     AuditService audit,
                                     @Value("${S3_MAX_BYTES:26214400}") long maxBytes,
                                     @Value("${S3_UPLOAD_TTL_MINUTES:5}") long uploadTtlMinutes,
                                     @Value("${S3_DOWNLOAD_TTL_MINUTES:5}") long downloadTtlMinutes) {
        this.docs = docs;
        this.reviews = reviews;
        this.users = users;
        this.branches = branches;
        this.scope = scope;
        this.storage = storage;
        this.audit = audit;
        this.maxBytes = maxBytes;
        this.uploadTtl = Duration.ofMinutes(uploadTtlMinutes);
        this.downloadTtl = Duration.ofMinutes(downloadTtlMinutes);
    }

    @Transactional
    public UploadUrlResponse presignUpload(ComplianceUploadUrlRequest req) {
        assertNotReadOnly(currentPrincipal());
        if (req.sizeBytes() > maxBytes) {
            throw new BadRequestException("File exceeds " + (maxBytes / 1024 / 1024) + " MB limit");
        }
        // Compliance documents are PDF-only.
        boolean pdfContentType = "application/pdf".equalsIgnoreCase(req.contentType());
        boolean pdfExtension = req.filename() != null && req.filename().toLowerCase().endsWith(".pdf");
        if (!pdfContentType || !pdfExtension) {
            throw new BadRequestException("Only PDF files can be uploaded");
        }
        UserPrincipal actor = currentPrincipal();
        Long firmId = resolveTargetFirm(actor, req.realEstateFirmId());
        Long branchId = resolveBranch(actor.pinBranch(req.firmBranchId()), firmId);
        scope.assertWritable(firmId, branchId);

        int nextVersion = (firmId == null
                ? docs.findTopByCategoryAndRealEstateFirmIdIsNullOrderByVersionNoDesc(req.category())
                : docs.findTopByCategoryAndRealEstateFirmIdOrderByVersionNoDesc(req.category(), firmId))
                .map(d -> d.getVersionNo() + 1).orElse(1);

        String key = buildKey(firmId, req.category(), req.filename());

        ComplianceDocument d = new ComplianceDocument();
        d.setCategory(req.category());
        d.setName(req.name().trim());
        d.setChangeNotes(req.changeNotes() == null || req.changeNotes().isBlank() ? null : req.changeNotes().trim());
        d.setVersionNo(nextVersion);
        d.setS3Key(key);
        d.setOriginalFilename(req.filename());
        d.setContentType(req.contentType());
        d.setSizeBytes(req.sizeBytes());
        d.setStatus(DocumentStatus.PENDING);
        d.setRealEstateFirmId(firmId);
        d.setFirmBranchId(branchId);
        d.setUploadedByUserId(actor.id());
        ComplianceDocument saved = docs.save(d);

        String url = storage.presignIncomingUpload(key, req.contentType(), uploadTtl);
        return new UploadUrlResponse(saved.getId(), key, url, req.contentType(), (int) uploadTtl.toSeconds());
    }

    @Transactional
    public ComplianceDocumentDto confirmUpload(Long documentId) {
        ComplianceDocument doc = docs.findById(documentId)
                .orElseThrow(() -> new NotFoundException("Document " + documentId + " not found"));
        // Scope first: the idempotent return below must not hand another firm's document back.
        UserPrincipal actor = currentPrincipal();
        assertNotReadOnly(actor);
        assertSameScope(actor, doc);
        scope.assertWritable(doc.getRealEstateFirmId(), doc.getFirmBranchId());
        if (doc.getStatus() == DocumentStatus.ACTIVE) {
            return toDto(doc); // idempotent
        }
        if (doc.getStatus() == DocumentStatus.DELETED) {
            throw new BadRequestException("Document is deleted");
        }

        // Moves the bytes off the key the presigned URL writes to, so that URL can no longer
        // change what was confirmed (F7).
        long actualSize = storage.promoteUpload(doc.getS3Key()).orElseThrow(
                () -> new BadRequestException("Object not found in S3 yet — was the upload successful?"));
        if (actualSize != doc.getSizeBytes()) {
            doc.setSizeBytes(actualSize);
        }
        doc.setStatus(DocumentStatus.ACTIVE);

        audit.record(AuditAction.DOCUMENT_UPLOADED, ENTITY_TYPE, doc.getId(),
                "Uploaded " + doc.getName() + " (v" + doc.getVersionNo() + ", " + doc.getCategory() + ")");

        return toDto(doc);
    }

    /**
     * Versions in the selected scope. Firm resolves like uploads (ROOT may pick any
     * firm; others are pinned to their own). A branch narrows strictly to that
     * branch's revisions; no branch selected shows the whole firm register.
     */
    @Transactional(readOnly = true)
    public List<ComplianceDocumentDto> list(ComplianceDocCategory category, Long requestedFirmId, Long requestedBranchId) {
        UserPrincipal actor = currentPrincipal();
        Long firmId = resolveTargetFirm(actor, requestedFirmId);
        Long branchId = actor.pinBranch(requestedBranchId);
        List<ComplianceDocument> rows = firmId == null
                ? docs.findAllByCategoryAndRealEstateFirmIdIsNullAndStatusOrderByVersionNoDesc(category, DocumentStatus.ACTIVE)
                : docs.findAllByCategoryAndRealEstateFirmIdAndStatusOrderByVersionNoDesc(category, firmId, DocumentStatus.ACTIVE);
        return rows.stream()
                .filter((d) -> branchId == null || branchId.equals(d.getFirmBranchId()))
                .map(this::toDto).toList();
    }

    // Not readOnly — writes a DOCUMENT_DOWNLOADED audit row.
    @Transactional
    public DownloadUrlResponse presignDownload(Long id) {
        ComplianceDocument d = docs.findById(id)
                .orElseThrow(() -> new NotFoundException("Document " + id + " not found"));
        if (d.getStatus() != DocumentStatus.ACTIVE) {
            throw new NotFoundException("Document " + id + " not found");
        }
        assertSameScope(currentPrincipal(), d);
        String url = storage.presignDownload(d.getS3Key(), d.getOriginalFilename(), downloadTtl);
        audit.record(AuditAction.DOCUMENT_DOWNLOADED, ENTITY_TYPE, d.getId(),
                "Download URL issued for " + d.getName() + " (v" + d.getVersionNo() + ")");
        return new DownloadUrlResponse(url, (int) downloadTtl.toSeconds());
    }

    /** Deletes are gated by Role.canDeleteRecords() — and by @PreAuthorize on the controller. */
    @Transactional
    public void delete(Long id) {
        ComplianceDocument d = docs.findById(id)
                .orElseThrow(() -> new NotFoundException("Document " + id + " not found"));
        UserPrincipal actor = currentPrincipal();
        if (!actor.role().canDeleteRecords()) {
            throw new ForbiddenException(
                    "Only ROOT, a senior manager or a compliance officer may delete a document");
        }
        if (actor.role() != Role.ROOT) assertSameScope(actor, d);
        scope.assertWritable(d.getRealEstateFirmId(), d.getFirmBranchId());
        if (d.getStatus() == DocumentStatus.DELETED) return;

        storage.delete(d.getS3Key());
        d.setStatus(DocumentStatus.DELETED);
        audit.record(AuditAction.DOCUMENT_DELETED, ENTITY_TYPE, d.getId(),
                "Deleted " + d.getName() + " (v" + d.getVersionNo() + ")");
    }

    /**
     * Activity trail for a category's register in the selected scope — document uploads,
     * downloads and deletions (across every revision, including deleted ones) plus the
     * register's review actions (date set / marked complete), newest first. Firm resolves
     * like {@link #list}: non-ROOT callers are pinned to their own firm, so the id sets
     * handed to the audit lookup are already scope-safe.
     */
    @Transactional(readOnly = true)
    public List<AuditLogDto> activity(ComplianceDocCategory category, Long requestedFirmId, Long requestedBranchId) {
        UserPrincipal actor = currentPrincipal();
        Long firmId = resolveTargetFirm(actor, requestedFirmId);
        Long branchId = actor.pinBranch(requestedBranchId);
        List<ComplianceDocument> rows = firmId == null
                ? docs.findAllByCategoryAndRealEstateFirmIdIsNull(category)
                : docs.findAllByCategoryAndRealEstateFirmId(category, firmId);
        List<Long> docIds = rows.stream()
                .filter((d) -> branchId == null || branchId.equals(d.getFirmBranchId()))
                .map(ComplianceDocument::getId)
                .toList();
        List<Long> reviewIds = reviews.findScoped(ReviewableModules.forCategory(category), firmId, branchId)
                .map((r) -> List.of(r.getId())).orElseGet(List::of);

        return java.util.stream.Stream
                .concat(audit.listForEntities(ENTITY_TYPE, docIds).stream(),
                        audit.listForEntities(REVIEW_ENTITY_TYPE, reviewIds).stream())
                .sorted(java.util.Comparator.comparing(AuditLogDto::createdAt).reversed())
                .toList();
    }

    /* ---------- helpers ---------- */

    /** ROOT may target any firm (or the platform register when null); everyone else is pinned to their own. */
    private static Long resolveTargetFirm(UserPrincipal actor, Long requestedFirmId) {
        if (actor.role().seesAllFirms()) return requestedFirmId;
        return actor.realEstateFirmId();
    }

    /** A branch tag must belong to the target firm; null means firm-wide. */
    private Long resolveBranch(Long branchId, Long firmId) {
        if (branchId == null) return null;
        if (firmId == null) throw new BadRequestException("A branch requires a firm");
        FirmBranch branch = branches.findById(branchId)
                .orElseThrow(() -> new BadRequestException("Branch " + branchId + " not found"));
        if (!firmId.equals(branch.getRealEstateFirmId())) {
            throw new BadRequestException("Branch does not belong to this firm");
        }
        return branch.getId();
    }

    /** A user may only touch documents in their own firm's register (ROOT: the firm-less register). */
    private static void assertSameScope(UserPrincipal actor, ComplianceDocument doc) {
        boolean sameFirm = actor.realEstateFirmId() == null
                ? doc.getRealEstateFirmId() == null
                : actor.realEstateFirmId().equals(doc.getRealEstateFirmId());
        if (!sameFirm && !actor.role().seesAllFirms()) {
            throw new ForbiddenException("This document belongs to another firm");
        }
        if (!actor.reachesBranch(doc.getFirmBranchId())) {
            throw new ForbiddenException("This document belongs to another branch");
        }
    }

    private ComplianceDocumentDto toDto(ComplianceDocument d) {
        String email = users.findById(d.getUploadedByUserId()).map(User::getEmail).orElse(null);
        String branchName = d.getFirmBranchId() == null
                ? null
                : branches.findById(d.getFirmBranchId()).map(FirmBranch::getName).orElse(null);
        return ComplianceDocumentDto.from(d, branchName, email);
    }

    private String buildKey(Long firmId, ComplianceDocCategory category, String filename) {
        String sanitised = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        String scope = firmId == null ? "platform" : "firms/" + firmId;
        return "compliance/" + scope + "/" + category.name().toLowerCase() + "/" + UUID.randomUUID() + "-" + sanitised;
    }

    private UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }

    /**
     * AUDIT reaches upload through read scope (it sees every firm), so the "writes nothing" rule
     * is stated here too rather than resting on AuditReadOnlyFilter alone.
     */
    private static void assertNotReadOnly(UserPrincipal actor) {
        if (actor.role().isReadOnly()) {
            throw new ForbiddenException("The audit role has read-only access");
        }
    }
}
