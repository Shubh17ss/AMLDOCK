package nz.amldock.deal.assurance;

import nz.amldock.deal.DealRef;
import jakarta.validation.Valid;
import nz.amldock.common.web.PageRequests;
import nz.amldock.common.web.PageResponse;
import nz.amldock.deal.assurance.dto.AssuranceDealDto;
import nz.amldock.deal.assurance.dto.AssuranceVersionDto;
import nz.amldock.deal.assurance.dto.UpdateAssuranceRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * The assurance register, and the verdict a reviewer records on a signed-off version.
 *
 * <p>The register is the deciders' own workspace — level 1 across the firm, level 2 (branch
 * admins, sales managers) for their branch, both scoped by DealScope — so it is not open to every
 * role that can read a deal: an agent has no use for a list of other people's sign-offs. ROOT and
 * AUDIT read it too, because checking that assurance is being done is part of what they are there
 * for.
 */
@RestController
public class AssuranceController {

    private final AssuranceService assurance;

    public AssuranceController(AssuranceService assurance) {
        this.assurance = assurance;
    }

    /**
     * @param from start of the date range, inclusive (an instant — the client sends the start of
     *             its local day)
     * @param to   end of the range, inclusive (the end of the client's local day)
     * @param assurance filter on the latest version's verdict: AWAITING, ASSURED or ACTION_REQUIRED
     */
    @GetMapping("/api/assurance")
    @PreAuthorize("hasAnyRole('AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER',"
            + "'ADMIN','SALES_MANAGER','ROOT','AUDIT')")
    public PageResponse<AssuranceDealDto> list(@RequestParam(required = false) Long firmId,
                                               @RequestParam(required = false) Long branchId,
                                               @RequestParam(required = false) Instant from,
                                               @RequestParam(required = false) Instant to,
                                               @RequestParam(required = false) String q,
                                               @RequestParam(required = false) AssuranceQuery.Verdict assurance,
                                               @RequestParam(required = false) Integer page,
                                               @RequestParam(required = false) Integer size) {
        return this.assurance.list(new AssuranceQuery.Filter(firmId, branchId, from, to, q, assurance),
                PageRequests.of(page, size));
    }

    @PutMapping("/api/deals/{dealId}/versions/{versionNo}/assurance")
    @PreAuthorize("hasAnyRole('AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER','ADMIN','SALES_MANAGER')")
    public AssuranceVersionDto update(@DealRef Long dealId, @PathVariable Integer versionNo,
                                      @Valid @RequestBody UpdateAssuranceRequest req) {
        return assurance.update(dealId, versionNo, req);
    }
}
