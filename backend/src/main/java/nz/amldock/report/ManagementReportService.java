package nz.amldock.report;

import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.DealScope;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.report.dto.OwnerTypeReportDto;
import nz.amldock.report.dto.PropertyTypeReportDto;
import nz.amldock.report.dto.ReportOverviewDto;
import nz.amldock.report.dto.TrainingReportDto;
import nz.amldock.user.MembershipService;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.Set;

/**
 * Reporting › Management Reports: one firm's (or one branch's) deals, owners and training,
 * aggregated over a window of days.
 *
 * <p>Each section is its own request, so the page can draw the top of the report while the rest
 * is still being counted, and a slow section holds up only itself. Every request resolves and
 * checks its scope the same way, here, before any query runs.
 *
 * <p>Who reads it, and over what:
 * <ul>
 *   <li>ROOT: whichever firm it names;</li>
 *   <li>compliance and support officers, senior managers: their own firm, or one branch of it;</li>
 *   <li>AUDIT and FINANCE: their session's firm, over every branch they hold that role in there,
 *       or one of those branches.</li>
 *   <li>SALES_MANAGER: its own branch of its own firm, whatever the request names.</li>
 * </ul>
 * Other branch line staff (Branch Admin, agents) do not get it.
 */
@Service
public class ManagementReportService {

    private final ManagementReportQuery query;
    private final RealEstateFirmRepository firms;
    private final FirmBranchRepository branches;
    private final MembershipService memberships;

    public ManagementReportService(ManagementReportQuery query, RealEstateFirmRepository firms,
                                   FirmBranchRepository branches, MembershipService memberships) {
        this.query = query;
        this.firms = firms;
        this.branches = branches;
        this.memberships = memberships;
    }

    @Transactional(readOnly = true)
    public ReportOverviewDto overview(ReportParams params) {
        return query.overview(resolve(params));
    }

    @Transactional(readOnly = true)
    public PropertyTypeReportDto propertyTypes(ReportParams params) {
        return query.propertyTypes(resolve(params));
    }

    @Transactional(readOnly = true)
    public OwnerTypeReportDto owners(ReportParams params) {
        return query.owners(resolve(params));
    }

    @Transactional(readOnly = true)
    public TrainingReportDto training(ReportParams params) {
        return query.training(resolve(params));
    }

    /**
     * The firm, branch and window this request may see. Runs inside the caller's read-only
     * transaction so the statement timeout it sets covers the section's queries.
     */
    private ReportScope resolve(ReportParams params) {
        UserPrincipal actor = currentPrincipal();
        // The controller already admits only these roles. Stated again here because DealScope
        // narrows the others in ways that do not suit a firm report (an agent to their own deals,
        // a sales manager to their branch, but not its firm), and a widened controller list should
        // fail closed.
        switch (actor.role()) {
            case ROOT, AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER, AUDIT, FINANCE,
                 SALES_MANAGER -> { }
            default -> throw new ForbiddenException("The management report is not available to your role");
        }

        Long firmId;
        Set<Long> branchIds;
        if (actor.role().isBranchSpecialist()) {
            // Their session's firm, over the branches they hold this role in there. The request's
            // firm is ignored, as it is for every firm-pinned role; a branch outside their seats is
            // refused rather than quietly widened or emptied.
            firmId = actor.realEstateFirmId();
            Set<Long> mine = firmId == null ? Set.of()
                    : memberships.activeBranches(actor.id(), firmId, actor.role());
            if (mine.isEmpty()) {
                throw new ForbiddenException("You have no active branch in this reporting entity");
            }
            if (params.branchId() != null && !mine.contains(params.branchId())) {
                throw new ForbiddenException("That branch is not one of yours");
            }
            branchIds = params.branchId() != null ? Set.of(params.branchId()) : mine;
        } else if (actor.role() == Role.SALES_MANAGER) {
            // Its own branch of its own firm, whatever the request names. DealScope pins the
            // branch but not the firm, and a sales manager with no branch must not fall through
            // to the whole firm.
            firmId = actor.realEstateFirmId();
            if (actor.firmBranchId() == null) {
                throw new ForbiddenException("You have no branch to report on");
            }
            branchIds = Set.of(actor.firmBranchId());
        } else {
            // Pins the firm for officers and managers; ROOT keeps the firm it asked for.
            DealScope asked = DealScope.forActor(actor, params.firmId(), params.branchId());
            firmId = asked.firmId();
            branchIds = asked.branchId() == null ? null : Set.of(asked.branchId());
        }
        if (firmId == null) {
            throw new BadRequestException("Choose a reporting entity to report on");
        }
        final Long reportFirm = firmId;
        RealEstateFirm firm = firms.findById(reportFirm)
                .orElseThrow(() -> new NotFoundException("Reporting entity not found"));
        // The deal queries would merely come back empty for another firm's branch, but the owner and
        // training queries filter on the firm and the branch separately, so it is checked once here.
        if (branchIds != null) {
            for (Long branchId : branchIds) {
                branches.findById(branchId)
                        .filter(b -> reportFirm.equals(b.getRealEstateFirmId()))
                        .orElseThrow(() -> new NotFoundException("Branch not found"));
            }
        }
        DealScope deals = new DealScope(null, reportFirm, null);

        ReportWindow window = ReportWindow.parse(params.from(), params.to(), params.tz(),
                defaultZone(firm.getCountry()));
        query.limitStatementTime();
        return new ReportScope(deals, reportFirm, branchIds, window);
    }

    /** Where a firm's day starts when the client does not say. NZ and AU are the only countries. */
    private static ZoneId defaultZone(String country) {
        return "AU".equals(country) ? ZoneId.of("Australia/Sydney") : ZoneId.of("Pacific/Auckland");
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }
}
