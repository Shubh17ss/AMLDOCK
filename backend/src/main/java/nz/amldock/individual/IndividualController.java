package nz.amldock.individual;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletResponse;
import nz.amldock.common.web.PageRequests;
import nz.amldock.common.web.PageResponse;
import nz.amldock.deal.DealRefResolver;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.NodeVerificationStatus;

import java.io.IOException;

/**
 * The natural people on a firm's or branch's deals — what the Beneficial Owners and Overseas
 * Residents registers read.
 *
 * <p>No {@code @PreAuthorize}, matching {@code DealController.list}: the role rule for a list of
 * deals is not a yes/no on the endpoint but a narrowing of what comes back, and it lives in
 * {@code DealScope}. An annotation here would be a second, coarser gate that could only disagree
 * with it.
 */
@RestController
@RequestMapping("/api/individuals")
public class IndividualController {

    private final IndividualService individuals;
    private final DealRefResolver dealRefs;

    public IndividualController(IndividualService individuals, DealRefResolver dealRefs) {
        this.individuals = individuals;
        this.dealRefs = dealRefs;
    }

    /**
     * Both filters are advisory — the caller's own role narrows them further, or ignores them.
     *
     * <p>{@code allTypes} widens the walk from natural persons to every kind of owner, and is
     * <strong>opt-in</strong> rather than the default on purpose. The owner picker shares this
     * endpoint to offer an existing person to copy onto a new INDIVIDUAL node; widening it for
     * everyone would put trusts and companies in that list, where copying one means nothing.
     * The CDD registers ask for the wider set; the picker does not.
     *
     * <p>{@code nodeType} narrows to one type of owner and outranks {@code allTypes}: the picker
     * asks for trusts when a trust is being added, companies for a company.
     *
     * <p>{@code pepFlagged} narrows to owners whose latest completed PEP check failed, overridden or
     * not, now or in a past verified version, and adds that check to each row. The PEPs register.
     *
     * <p>{@code includeVersions} adds, after the live matches, owners a name search finds only in a
     * past verified version of a deal. Opt-in for the owner picker: the registers list who is on
     * the deals now. The exceptions register ({@code verification=VERIFIED_WITH_EXCEPTION}) is the
     * one that needs no asking: an exception stays listed from the version that recorded it.
     *
     * <p>{@code excludeDealId}, a deal's public id, leaves out the owners now on that deal,
     * and their copies on other deals: the picker names the deal being added to, so an owner already
     * there is not offered again.
     */
    @GetMapping
    public PageResponse<IndividualRowDto> list(@RequestParam(required = false) Long firmId,
                                               @RequestParam(required = false) Long branchId,
                                               @RequestParam(defaultValue = "false") boolean allTypes,
                                               @RequestParam(required = false) String q,
                                               @RequestParam(required = false) IndividualQuery.Residence residence,
                                               @RequestParam(required = false) NodeVerificationStatus verification,
                                               @RequestParam(required = false) NodeType nodeType,
                                               @RequestParam(defaultValue = "false") boolean pepFlagged,
                                               @RequestParam(defaultValue = "false") boolean includeVersions,
                                               @RequestParam(required = false) String excludeDealId,
                                               @RequestParam(required = false) Integer page,
                                               @RequestParam(required = false) Integer size) {
        IndividualQuery.Filter f = filter(firmId, branchId, allTypes, q, residence, verification, pepFlagged);
        IndividualQuery.Filter typed = new IndividualQuery.Filter(f.firmId(), f.branchId(), f.allTypes(), f.q(),
                f.residence(), f.verification(), nodeType, f.pepFlagged(),
                dealRefs.resolveNullable(excludeDealId));
        PageRequests paging = PageRequests.of(page, size);
        return includeVersions ? individuals.search(typed, paging) : individuals.list(typed, paging);
    }

    /**
     * Every row matching the same filters as {@link #list}, as a CSV attachment. Built on the
     * server so the file holds the whole register, not just the page on screen.
     */
    @GetMapping(value = "/export", produces = "text/csv")
    public void export(@RequestParam(required = false) Long firmId,
                       @RequestParam(required = false) Long branchId,
                       @RequestParam(defaultValue = "false") boolean allTypes,
                       @RequestParam(required = false) String q,
                       @RequestParam(required = false) IndividualQuery.Residence residence,
                       @RequestParam(required = false) NodeVerificationStatus verification,
                       @RequestParam(defaultValue = "false") boolean pepFlagged,
                       HttpServletResponse response) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"owners.csv\"");
        individuals.export(filter(firmId, branchId, allTypes, q, residence, verification, pepFlagged),
                response.getWriter());
    }

    private static IndividualQuery.Filter filter(Long firmId, Long branchId, boolean allTypes, String q,
                                                 IndividualQuery.Residence residence,
                                                 NodeVerificationStatus verification, boolean pepFlagged) {
        return new IndividualQuery.Filter(firmId, branchId, allTypes, q, residence,
                verification == null ? null : verification.name(), null, pepFlagged, null);
    }

    /**
     * One owner in full, of any type, addressed by node id because that is what a row of the
     * register is. An entity comes with the owners beneath it, which a copy takes along.
     *
     * <p>Feeds the owner picker, which copies an existing owner onto a new deal. No
     * {@code @PreAuthorize} here for the same reason as {@link #list}: the rule is whether the
     * caller can read the deal this person stands on, and it lives in the service.
     */
    @GetMapping("/{nodeId}")
    public IndividualDetailDto detail(@PathVariable Long nodeId) {
        return individuals.detail(nodeId);
    }

    /**
     * One owner as a past verified version of their deal recorded them, addressed by the
     * {@code versionNodeId} of an {@code includeVersions} row. Readable by whoever can read the deal.
     */
    @GetMapping("/versions/{versionNodeId}")
    public IndividualDetailDto pastDetail(@PathVariable Long versionNodeId) {
        return individuals.pastDetail(versionNodeId);
    }
}
