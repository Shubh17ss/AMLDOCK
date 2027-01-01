package nz.amldock.eiv;

import jakarta.validation.Valid;
import nz.amldock.deal.DealRef;
import nz.amldock.eiv.dto.EivViewDto;
import nz.amldock.eiv.dto.EmailEivLinkRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One owner's remote identity checks. Reading them takes read access to the deal. Making a link, or
 * emailing it, takes the roles that may add owners, on a deal they may edit.
 */
@RestController
@RequestMapping("/api/deals/{dealId}/ownership/nodes/{nodeId}/eiv")
public class EivCheckController {

    private static final String LINK_ROLES = "hasAnyRole('AGENT','AGENT_PA','AML_COMPLIANCE_OFFICER',"
            + "'AML_SUPPORT_OFFICER','SENIOR_MANAGER','ADMIN','SALES_MANAGER')";

    private final EivCheckService eiv;

    public EivCheckController(EivCheckService eiv) {
        this.eiv = eiv;
    }

    @GetMapping
    public EivViewDto view(@DealRef Long dealId, @PathVariable Long nodeId) {
        return eiv.view(dealId, nodeId);
    }

    @PostMapping("/link")
    @PreAuthorize(LINK_ROLES)
    public EivViewDto createLink(@DealRef Long dealId, @PathVariable Long nodeId) {
        return eiv.createLink(dealId, nodeId);
    }

    /** Names the check, so a screen left open cannot send a newer link than the one it shows. */
    @PostMapping("/{checkId}/email")
    @PreAuthorize(LINK_ROLES)
    public EivViewDto emailLink(@DealRef Long dealId, @PathVariable Long nodeId, @PathVariable Long checkId,
                                @Valid @RequestBody EmailEivLinkRequest req) {
        return eiv.emailLink(dealId, nodeId, checkId, req.email().trim());
    }
}
