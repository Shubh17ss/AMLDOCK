package nz.amldock.user.vetting;

import jakarta.validation.Valid;
import nz.amldock.document.dto.DownloadUrlResponse;
import nz.amldock.document.dto.UploadUrlResponse;
import nz.amldock.user.UserController;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.vetting.dto.SaveUserVettingRequest;
import nz.amldock.user.vetting.dto.UserVettingDocumentDto;
import nz.amldock.user.vetting.dto.UserVettingDto;
import nz.amldock.user.vetting.dto.VettingUploadUrlRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A person's vetting, for the same people who may edit the person. {@code firmId} and
 * {@code membershipId} mean what they do on {@link UserController}: they say which row of the user
 * list was opened. Every seat in one entity leads to the same record.
 */
@RestController
@RequestMapping("/api/users/{id}/vetting")
@PreAuthorize(UserController.USER_MANAGER_ROLES)
public class UserVettingController {

    private final UserVettingService vetting;

    public UserVettingController(UserVettingService vetting) {
        this.vetting = vetting;
    }

    @GetMapping
    public UserVettingDto get(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                              @RequestParam(required = false) Long firmId,
                              @RequestParam(required = false) Long membershipId) {
        return vetting.get(principal, id, firmId, membershipId);
    }

    @PutMapping
    public UserVettingDto save(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                               @RequestParam(required = false) Long firmId,
                               @RequestParam(required = false) Long membershipId,
                               @Valid @RequestBody SaveUserVettingRequest req) {
        return vetting.save(principal, id, firmId, membershipId, req);
    }

    @PostMapping("/documents/upload-url")
    public UploadUrlResponse presignUpload(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                                           @RequestParam(required = false) Long firmId,
                                           @RequestParam(required = false) Long membershipId,
                                           @Valid @RequestBody VettingUploadUrlRequest req) {
        return vetting.presignUpload(principal, id, firmId, membershipId, req);
    }

    @PostMapping("/documents/{documentId}/confirm")
    public UserVettingDocumentDto confirmUpload(@AuthenticationPrincipal UserPrincipal principal,
                                                @PathVariable Long id, @PathVariable Long documentId,
                                                @RequestParam(required = false) Long firmId,
                                                @RequestParam(required = false) Long membershipId) {
        return vetting.confirmUpload(principal, id, firmId, membershipId, documentId);
    }

    @GetMapping("/documents/{documentId}/download-url")
    public DownloadUrlResponse presignDownload(@AuthenticationPrincipal UserPrincipal principal,
                                               @PathVariable Long id, @PathVariable Long documentId,
                                               @RequestParam(required = false) Long firmId,
                                               @RequestParam(required = false) Long membershipId) {
        return vetting.presignDownload(principal, id, firmId, membershipId, documentId);
    }

    @DeleteMapping("/documents/{documentId}")
    public ResponseEntity<Void> deleteDocument(@AuthenticationPrincipal UserPrincipal principal,
                                               @PathVariable Long id, @PathVariable Long documentId,
                                               @RequestParam(required = false) Long firmId,
                                               @RequestParam(required = false) Long membershipId) {
        vetting.deleteDocument(principal, id, firmId, membershipId, documentId);
        return ResponseEntity.noContent().build();
    }
}
