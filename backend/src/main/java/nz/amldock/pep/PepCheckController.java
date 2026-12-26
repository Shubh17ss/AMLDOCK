package nz.amldock.pep;

import jakarta.validation.Valid;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.deal.DealRef;
import nz.amldock.pep.dto.PepDossierDto;
import nz.amldock.pep.dto.PepOverrideRequest;
import nz.amldock.pep.dto.PepViewDto;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * One owner's PEP screening. Reading it takes read access to the deal. Running a screen or clearing
 * a failed one takes the roles that may mark the deal verified, the same set that verifies owners.
 */
@RestController
@RequestMapping("/api/deals/{dealId}/ownership/nodes/{nodeId}/pep")
public class PepCheckController {

    private static final String REVIEWER_ROLES =
            "hasAnyRole('AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER','ADMIN','SALES_MANAGER')";

    private final PepCheckService pep;
    private final AuditService audit;

    public PepCheckController(PepCheckService pep, AuditService audit) {
        this.pep = pep;
        this.audit = audit;
    }

    /** {@code version} asks for the result that version of the deal was verified with. */
    @GetMapping
    public PepViewDto view(@DealRef Long dealId, @PathVariable Long nodeId,
                           @RequestParam(required = false) Integer version) {
        return version == null ? pep.view(dealId, nodeId) : pep.viewInVersion(dealId, version, nodeId);
    }

    @PostMapping("/run")
    @PreAuthorize(REVIEWER_ROLES)
    public PepViewDto run(@DealRef Long dealId, @PathVariable Long nodeId) {
        PepViewDto view = pep.runManual(dealId, nodeId);
        audit.record(AuditAction.PEP_CHECK_REQUESTED, "OwnershipNode", nodeId,
                "Requested a PEP check on \"" + (view.latest() == null ? nodeId : view.latest().queryName()) + "\"");
        return view;
    }

    @PostMapping("/{checkId}/override")
    @PreAuthorize(REVIEWER_ROLES)
    public PepViewDto override(@DealRef Long dealId, @PathVariable Long nodeId, @PathVariable Long checkId,
                               @Valid @RequestBody PepOverrideRequest req) {
        PepViewDto view = pep.override(dealId, nodeId, checkId, req.note());
        audit.record(AuditAction.PEP_CHECK_OVERRIDDEN, "OwnershipNode", nodeId,
                "Overrode failed PEP check on \"" + view.latest().queryName() + "\" to passed: " + req.note().trim());
        return view;
    }

    /**
     * The record behind one of this owner's matches: offices held, designations, relations and the
     * sources for each. Ids may contain dots, hence the pattern.
     */
    @GetMapping("/entities/{entityId:.+}")
    public PepDossierDto entity(@DealRef Long dealId, @PathVariable Long nodeId, @PathVariable String entityId) {
        return pep.entity(dealId, nodeId, entityId);
    }
}
