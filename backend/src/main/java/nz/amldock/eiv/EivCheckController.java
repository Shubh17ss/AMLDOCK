package nz.amldock.eiv;

import nz.amldock.deal.DealRef;
import nz.amldock.eiv.dto.EivViewDto;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One owner's remote identity checks. Reading them takes read access to the deal. Making a link
 * takes the roles that may add owners, on a deal they may edit.
 */
@RestController
@RequestMapping("/api/deals/{dealId}/ownership/nodes/{nodeId}/eiv")
public class EivCheckController {

    private final EivCheckService eiv;

    public EivCheckController(EivCheckService eiv) {
        this.eiv = eiv;
    }

    @GetMapping
    public EivViewDto view(@DealRef Long dealId, @PathVariable Long nodeId) {
        return eiv.view(dealId, nodeId);
    }

    @PostMapping("/link")
    @PreAuthorize("hasAnyRole('AGENT','AGENT_PA','AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER',"
            + "'ADMIN','SALES_MANAGER')")
    public EivViewDto createLink(@DealRef Long dealId, @PathVariable Long nodeId) {
        return eiv.createLink(dealId, nodeId);
    }
}
