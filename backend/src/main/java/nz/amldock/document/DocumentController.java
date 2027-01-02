package nz.amldock.document;

import jakarta.validation.Valid;
import nz.amldock.document.dto.ConfirmUploadRequest;
import nz.amldock.document.dto.DocumentDto;
import nz.amldock.document.dto.DownloadUrlResponse;
import nz.amldock.document.dto.MoveDocumentRequest;
import nz.amldock.document.dto.PresignUploadBody;
import nz.amldock.deal.DealRefResolver;
import nz.amldock.document.dto.UploadUrlResponse;
import nz.amldock.document.dto.ViewUrlResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final DocumentService documents;
    // Deals are named by their public id on the wire; the service works on the internal one.
    private final DealRefResolver dealRefs;

    public DocumentController(DocumentService documents, DealRefResolver dealRefs) {
        this.documents = documents;
        this.dealRefs = dealRefs;
    }

    @PostMapping("/upload-url")
    public UploadUrlResponse presignUpload(@Valid @RequestBody PresignUploadBody body) {
        return documents.presignUpload(body.toRequest(dealRefs.resolve(body.dealId())));
    }

    @PostMapping("/confirm")
    public DocumentDto confirmUpload(@Valid @RequestBody ConfirmUploadRequest req) {
        return documents.confirmUpload(req.documentId());
    }

    @GetMapping
    public List<DocumentDto> list(@RequestParam(required = false) String dealId,
                                  @RequestParam(required = false) Long nodeId) {
        if (nodeId != null) return documents.listForNode(nodeId);
        if (dealId != null) return documents.listForDeal(dealRefs.resolve(dealId));
        return List.of();
    }

    @GetMapping("/{id}")
    public DocumentDto get(@PathVariable Long id) {
        return documents.get(id);
    }

    @GetMapping("/{id}/download-url")
    public DownloadUrlResponse downloadUrl(@PathVariable Long id) {
        return documents.presignDownload(id);
    }

    /** Like the download URL, but the browser opens the file in a tab instead of saving it. */
    @GetMapping("/{id}/view-url")
    public ViewUrlResponse viewUrl(@PathVariable Long id) {
        return documents.presignView(id);
    }

    /**
     * Moves a document from the owner it is filed on to one other owner on the same deal. Who may
     * do it is the delete rule, checked in the service for the same reason.
     */
    @PostMapping("/{id}/move")
    public DocumentDto move(@PathVariable Long id, @Valid @RequestBody MoveDocumentRequest req) {
        return documents.move(id, req.targetNodeId(), req.documentType(), req.filename());
    }

    /**
     * The role check lives in {@link DocumentService#delete} rather than here, because it is not
     * a role check alone: the uploader may remove their own document while the deal is still
     * editable. A @PreAuthorize naming only ROOT and SENIOR_MANAGER used to 403 every broker
     * clearing a mis-scanned ID from their own deal form.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        documents.delete(id);
        return ResponseEntity.noContent().build();
    }
}
