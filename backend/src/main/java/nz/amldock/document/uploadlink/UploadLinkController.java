package nz.amldock.document.uploadlink;

import jakarta.validation.Valid;
import nz.amldock.deal.DealRef;
import nz.amldock.document.uploadlink.dto.EmailUploadLinkRequest;
import nz.amldock.document.uploadlink.dto.UploadLinkViewDto;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A deal's customer upload link, for its staff. Who may do what is the service's upload rule. */
@RestController
@RequestMapping("/api/deals/{dealId}/upload-link")
public class UploadLinkController {

    private final UploadLinkService links;

    public UploadLinkController(UploadLinkService links) {
        this.links = links;
    }

    @GetMapping
    public UploadLinkViewDto view(@DealRef Long dealId) {
        return links.view(dealId);
    }

    @PostMapping
    public UploadLinkViewDto create(@DealRef Long dealId) {
        return links.create(dealId);
    }

    /** Names the link, as the email does, so a screen left open cannot act on a newer one. */
    @DeleteMapping("/{linkId}")
    public UploadLinkViewDto stop(@DealRef Long dealId, @PathVariable Long linkId) {
        return links.stop(dealId, linkId);
    }

    @PostMapping("/{linkId}/email")
    public UploadLinkViewDto email(@DealRef Long dealId, @PathVariable Long linkId,
                                   @Valid @RequestBody EmailUploadLinkRequest req) {
        return links.email(dealId, linkId, req.email().trim());
    }
}
