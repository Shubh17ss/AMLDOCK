package nz.amldock.user.vetting;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.dto.DownloadUrlResponse;
import nz.amldock.document.dto.UploadUrlResponse;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.document.storage.StoredFileReaper;
import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.user.AccountDeleting;
import nz.amldock.user.MembershipService;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import nz.amldock.user.UserService;
import nz.amldock.user.vetting.dto.SaveUserVettingRequest;
import nz.amldock.user.vetting.dto.UserVettingDocumentDto;
import nz.amldock.user.vetting.dto.UserVettingDto;
import nz.amldock.user.vetting.dto.VettingUploadUrlRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Staff vetting: the checklist, note and documents a reporting entity keeps on one of its people.
 *
 * <p>Whoever may edit the person may read and edit their vetting, their own included — the
 * controller admits the user managers, and {@link UserService#findVisibleById} holds level 1 to
 * its own entity. The entity a record belongs to is always the one that lookup resolved, never one
 * the request named directly.
 */
@Service
public class UserVettingService {

    /** The audit trail files vetting under the person it is about. */
    private static final String ENTITY_TYPE = "User";

    private final UserVettingRepository vettings;
    private final UserVettingDocumentRepository documents;
    private final UserService userService;
    private final UserRepository users;
    private final ScopeStatusGuard scope;
    private final FileStorageService storage;
    private final StoredFileReaper files;
    private final AuditService audit;
    private final long maxBytes;
    private final Duration uploadTtl;
    private final Duration downloadTtl;

    public UserVettingService(UserVettingRepository vettings,
                              UserVettingDocumentRepository documents,
                              UserService userService,
                              UserRepository users,
                              ScopeStatusGuard scope,
                              FileStorageService storage,
                              StoredFileReaper files,
                              AuditService audit,
                              @Value("${S3_MAX_BYTES:26214400}") long maxBytes,
                              @Value("${S3_UPLOAD_TTL_MINUTES:5}") long uploadTtlMinutes,
                              @Value("${S3_DOWNLOAD_TTL_MINUTES:5}") long downloadTtlMinutes) {
        this.vettings = vettings;
        this.documents = documents;
        this.userService = userService;
        this.users = users;
        this.scope = scope;
        this.storage = storage;
        this.files = files;
        this.audit = audit;
        this.maxBytes = maxBytes;
        this.uploadTtl = Duration.ofMinutes(uploadTtlMinutes);
        this.downloadTtl = Duration.ofMinutes(downloadTtlMinutes);
    }

    /** The person whose vetting a request is about, and the entity it is kept in. */
    private record Subject(User user, Long firmId) {
        String label() { return MembershipService.label(user); }
    }

    /* ---------- checklist and note ---------- */

    @Transactional(readOnly = true)
    public UserVettingDto get(UserPrincipal actor, Long userId, Long firmId, Long membershipId) {
        Subject s = subject(actor, userId, firmId, membershipId);
        return vettings.findByUserIdAndRealEstateFirmId(s.user().getId(), s.firmId())
                .map(this::toDto)
                .orElseGet(UserVettingDto::empty);
    }

    @Transactional
    public UserVettingDto save(UserPrincipal actor, Long userId, Long firmId, Long membershipId,
                               SaveUserVettingRequest req) {
        Subject s = writableSubject(actor, userId, firmId, membershipId);
        String other = req.otherChecked() ? trimToNull(req.otherDetails()) : null;
        if (req.otherChecked() && other == null) {
            throw new BadRequestException("Say what the other check was, or untick Others");
        }

        vettings.createIfAbsent(s.user().getId(), s.firmId());
        UserVetting v = vettings.findForUpdate(s.user().getId(), s.firmId()).orElseThrow();
        if (v.getVersion() != req.version()) {
            throw new ApiException(HttpStatus.CONFLICT, "Someone else has changed this person's vetting since"
                    + " you opened it. Copy anything you've typed, then close and reopen to see their changes.");
        }

        List<String> changes = new ArrayList<>();
        note(changes, "Checked Criminal History", v.isCriminalHistoryChecked(), req.criminalHistoryChecked());
        note(changes, "Verified Qualification/Licence", v.isQualificationVerified(), req.qualificationVerified());
        note(changes, "Any Conflict of Interest", v.isConflictOfInterest(), req.conflictOfInterest());
        note(changes, "Met In Person", v.isMetInPerson(), req.metInPerson());
        note(changes, "Obtained and Verified References", v.isReferencesVerified(), req.referencesVerified());
        note(changes, "Reviewed Application", v.isApplicationReviewed(), req.applicationReviewed());
        note(changes, "Others", v.isOtherChecked(), req.otherChecked());
        if (v.isOtherChecked() && other != null && !other.equals(v.getOtherDetails())) {
            changes.add("Others reworded");
        }

        v.setCriminalHistoryChecked(req.criminalHistoryChecked());
        v.setQualificationVerified(req.qualificationVerified());
        v.setConflictOfInterest(req.conflictOfInterest());
        v.setMetInPerson(req.metInPerson());
        v.setReferencesVerified(req.referencesVerified());
        v.setApplicationReviewed(req.applicationReviewed());
        v.setOther(other);

        String notes = trimToNull(req.notes());
        if (!Objects.equals(notes, v.getNotes())) {
            v.setNotes(notes);
            v.setNotesUpdatedAt(Instant.now());
            v.setNotesUpdatedByUserId(actor.id());
            // The trail says it changed, not what it says: a vetting note can be sensitive.
            changes.add("note updated");
        }

        if (!changes.isEmpty()) {
            // Flushed so the version handed back is the one the next save has to name.
            vettings.saveAndFlush(v);
            audit.record(AuditAction.USER_VETTING_UPDATED, ENTITY_TYPE, s.user().getId(),
                    "Vetting of " + s.label() + " in reporting entity " + s.firmId() + ": "
                            + String.join("; ", changes));
        }
        return toDto(v);
    }

    private static void note(List<String> changes, String check, boolean before, boolean after) {
        if (before != after) changes.add((after ? "ticked " : "unticked ") + check);
    }

    /* ---------- documents ---------- */

    @Transactional
    public UploadUrlResponse presignUpload(UserPrincipal actor, Long userId, Long firmId, Long membershipId,
                                           VettingUploadUrlRequest req) {
        if (req.sizeBytes() > maxBytes) {
            throw new BadRequestException("File exceeds " + (maxBytes / 1024 / 1024) + " MB limit");
        }
        Subject s = writableSubject(actor, userId, firmId, membershipId);
        vettings.createIfAbsent(s.user().getId(), s.firmId());
        UserVetting v = vettings.findByUserIdAndRealEstateFirmId(s.user().getId(), s.firmId()).orElseThrow();

        UserVettingDocument d = new UserVettingDocument();
        d.setUserVettingId(v.getId());
        d.setOriginalFilename(req.filename());
        d.setContentType(req.contentType());
        d.setSizeBytes(req.sizeBytes());
        d.setDocumentStatus(DocumentStatus.PENDING);
        d.setUploadedByUserId(actor.id());
        d.setS3Key(buildKey(s, req.filename()));
        documents.save(d);

        String url = storage.presignIncomingUpload(d.getS3Key(), req.contentType(), req.sizeBytes(), uploadTtl);
        return new UploadUrlResponse(d.getId(), d.getS3Key(), url, req.contentType(), (int) uploadTtl.toSeconds());
    }

    @Transactional
    public UserVettingDocumentDto confirmUpload(UserPrincipal actor, Long userId, Long firmId,
                                                Long membershipId, Long documentId) {
        Subject s = writableSubject(actor, userId, firmId, membershipId);
        UserVettingDocument d = mustLoad(s, documentId);
        if (d.getDocumentStatus() != DocumentStatus.ACTIVE) {
            // Moves the bytes off the key the presigned URL writes to, so that URL can no longer
            // change what was confirmed (F7).
            d.setSizeBytes(storage.promoteUpload(d.getS3Key()).orElseThrow(
                    () -> new BadRequestException("Object not found in S3 yet — was the upload successful?")));
            d.setDocumentStatus(DocumentStatus.ACTIVE);
            audit.record(AuditAction.DOCUMENT_UPLOADED, ENTITY_TYPE, s.user().getId(),
                    "Attached " + d.getOriginalFilename() + " to the vetting of " + s.label());
        }
        return toDto(d, namesOf(idsOf(d.getUploadedByUserId())));
    }

    // Not readOnly — writes a DOCUMENT_DOWNLOADED audit row.
    @Transactional
    public DownloadUrlResponse presignDownload(UserPrincipal actor, Long userId, Long firmId,
                                               Long membershipId, Long documentId) {
        Subject s = subject(actor, userId, firmId, membershipId);
        UserVettingDocument d = mustLoad(s, documentId);
        if (d.getDocumentStatus() != DocumentStatus.ACTIVE) {
            throw new NotFoundException("That file has not finished uploading");
        }
        String url = storage.presignDownload(d.getS3Key(), d.getOriginalFilename(), downloadTtl);
        audit.record(AuditAction.DOCUMENT_DOWNLOADED, ENTITY_TYPE, s.user().getId(),
                "Download URL issued for " + d.getOriginalFilename() + " from the vetting of " + s.label());
        return new DownloadUrlResponse(url, (int) downloadTtl.toSeconds());
    }

    @Transactional
    public void deleteDocument(UserPrincipal actor, Long userId, Long firmId, Long membershipId, Long documentId) {
        Subject s = writableSubject(actor, userId, firmId, membershipId);
        UserVettingDocument d = mustLoad(s, documentId);
        documents.delete(d);
        files.deleteAfterCommit(List.of(d.getS3Key()));
        audit.record(AuditAction.DOCUMENT_DELETED, ENTITY_TYPE, s.user().getId(),
                "Removed " + d.getOriginalFilename() + " from the vetting of " + s.label());
    }

    /**
     * The rows cascade with the account; the stored files don't. In the transaction of the delete
     * that raised it, so nothing is removed if that is refused.
     */
    @EventListener
    public void onAccountDeleting(AccountDeleting event) {
        files.deleteAfterCommit(files.keys(StoredFileReaper.VETTING_KEYS_OF_USERS.formatted(":userId"),
                Map.of("userId", event.userId())));
    }

    /* ---------- helpers ---------- */

    private Subject subject(UserPrincipal actor, Long userId, Long firmId, Long membershipId) {
        UserService.Member m = userService.findVisibleById(actor, userId, firmId, membershipId);
        if (m.firmId() == null) {
            throw new BadRequestException("Platform accounts belong to no reporting entity and are not vetted here");
        }
        return new Subject(m.user(), m.firmId());
    }

    private Subject writableSubject(UserPrincipal actor, Long userId, Long firmId, Long membershipId) {
        Subject s = subject(actor, userId, firmId, membershipId);
        // The entity only: the record is entity-wide, so one closed branch doesn't freeze it.
        scope.assertFirmWritable(s.firmId());
        return s;
    }

    /** One 404 for every miss: ids are sequential, and different answers would map which exist. */
    private UserVettingDocument mustLoad(Subject s, Long documentId) {
        return vettings.findByUserIdAndRealEstateFirmId(s.user().getId(), s.firmId())
                .flatMap(v -> documents.findByIdAndUserVettingId(documentId, v.getId()))
                .orElseThrow(() -> new NotFoundException("File not found"));
    }

    private UserVettingDto toDto(UserVetting v) {
        List<UserVettingDocument> rows = documents.findAllByUserVettingIdAndDocumentStatusOrderByIdDesc(
                v.getId(), DocumentStatus.ACTIVE);
        Set<Long> ids = idsOf(v.getNotesUpdatedByUserId());
        rows.forEach(d -> ids.addAll(idsOf(d.getUploadedByUserId())));
        Map<Long, String> names = namesOf(ids);
        return UserVettingDto.from(v, names.get(v.getNotesUpdatedByUserId()),
                rows.stream().map(d -> toDto(d, names)).toList());
    }

    private static UserVettingDocumentDto toDto(UserVettingDocument d, Map<Long, String> names) {
        return UserVettingDocumentDto.from(d, names.get(d.getUploadedByUserId()));
    }

    private static Set<Long> idsOf(Long id) {
        Set<Long> ids = new HashSet<>();
        if (id != null) ids.add(id);
        return ids;
    }

    /** A HashMap, because a deleted author's null id is looked up in it. */
    private Map<Long, String> namesOf(Set<Long> ids) {
        Map<Long, String> names = new HashMap<>();
        users.findAllById(ids).forEach(u -> names.put(u.getId(), u.getFullName()));
        return names;
    }

    private static String buildKey(Subject s, String filename) {
        String sanitised = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return "user-vetting/firms/" + s.firmId() + "/" + s.user().getId() + "/" + UUID.randomUUID()
                + "-" + sanitised;
    }

    private static String trimToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
