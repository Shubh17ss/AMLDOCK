package nz.amldock.report;

import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.MembershipService;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Which branches a management report covers. Officers and managers: their firm, or the branch they
 * pick. AUDIT and FINANCE: every branch they hold that role in within their session's firm, or one
 * of those — never another.
 */
@ExtendWith(MockitoExtension.class)
class ManagementReportScopeTest {

    static final long FIRM = 1L;
    static final long OTHER_FIRM = 2L;
    static final long BRANCH_A = 10L;
    static final long BRANCH_B = 11L;
    static final long BRANCH_C = 12L;

    @Mock ManagementReportQuery query;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;
    @Mock MembershipService memberships;

    ManagementReportService service;

    @BeforeEach
    void setUp() {
        service = new ManagementReportService(query, firms, branches, memberships);
        lenient().when(firms.findById(any())).thenReturn(Optional.of(new RealEstateFirm()));
        for (long id : new long[]{BRANCH_A, BRANCH_B, BRANCH_C}) {
            FirmBranch b = new FirmBranch();
            b.setRealEstateFirmId(FIRM);
            lenient().when(branches.findById(id)).thenReturn(Optional.of(b));
        }
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(Role role, Long firmId, Long branchId) {
        UserPrincipal p = new UserPrincipal(7L, "u@x.com", null, role, firmId, branchId, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    private static ReportParams params(Long firmId, Long branchId) {
        return new ReportParams(firmId, branchId, "2026-07-01", "2026-11-30", "Pacific/Auckland");
    }

    private ReportScope scopeOf(ReportParams params) {
        service.overview(params);
        ArgumentCaptor<ReportScope> scope = ArgumentCaptor.forClass(ReportScope.class);
        verify(query).overview(scope.capture());
        return scope.getValue();
    }

    @Test
    void financeReportsOverEveryBranchItHoldsFinanceIn() {
        signIn(Role.FINANCE, FIRM, BRANCH_A);
        when(memberships.activeBranches(7L, FIRM, Role.FINANCE)).thenReturn(Set.of(BRANCH_A, BRANCH_B));

        ReportScope scope = scopeOf(params(OTHER_FIRM, null));

        assertThat(scope.firmId()).as("the asked-for firm is ignored").isEqualTo(FIRM);
        assertThat(scope.branchIds()).containsExactlyInAnyOrder(BRANCH_A, BRANCH_B);
    }

    @Test
    void anAuditorMayNarrowToOneOfItsBranches() {
        signIn(Role.AUDIT, FIRM, BRANCH_A);
        when(memberships.activeBranches(7L, FIRM, Role.AUDIT)).thenReturn(Set.of(BRANCH_A, BRANCH_B));

        assertThat(scopeOf(params(null, BRANCH_B)).branchIds()).containsExactly(BRANCH_B);
    }

    @Test
    void butNotToABranchItIsNotIn() {
        signIn(Role.AUDIT, FIRM, BRANCH_A);
        when(memberships.activeBranches(7L, FIRM, Role.AUDIT)).thenReturn(Set.of(BRANCH_A, BRANCH_B));

        assertThatThrownBy(() -> service.overview(params(null, BRANCH_C)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void aSpecialistWithNoActiveSeatIsTurnedAway() {
        signIn(Role.FINANCE, FIRM, BRANCH_A);
        when(memberships.activeBranches(7L, FIRM, Role.FINANCE)).thenReturn(Set.of());

        assertThatThrownBy(() -> service.overview(params(null, null)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void aSupportOfficerReportsOnItsWholeFirmOrOneBranch() {
        signIn(Role.AML_SUPPORT_OFFICER, FIRM, null);

        ReportScope scope = scopeOf(params(OTHER_FIRM, null));

        assertThat(scope.firmId()).isEqualTo(FIRM);
        assertThat(scope.branchIds()).isNull();
    }

    @Test
    void aSalesManagerReportsOnItsOwnBranchOnly() {
        signIn(Role.SALES_MANAGER, FIRM, BRANCH_A);

        ReportScope unnamed = scopeOf(params(OTHER_FIRM, null));
        assertThat(unnamed.firmId()).as("the asked-for firm is ignored").isEqualTo(FIRM);
        assertThat(unnamed.branchIds()).containsExactly(BRANCH_A);
    }

    @Test
    void aSalesManagerCannotWidenToAnotherBranch() {
        signIn(Role.SALES_MANAGER, FIRM, BRANCH_A);

        assertThat(scopeOf(params(null, BRANCH_B)).branchIds()).containsExactly(BRANCH_A);
    }

    @Test
    void aSalesManagerWithNoBranchIsTurnedAway() {
        signIn(Role.SALES_MANAGER, FIRM, null);

        assertThatThrownBy(() -> service.overview(params(null, null)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void otherBranchLineStaffAreTurnedAway() {
        for (Role role : new Role[]{Role.ADMIN, Role.AGENT, Role.AGENT_PA}) {
            signIn(role, FIRM, BRANCH_A);
            assertThatThrownBy(() -> service.overview(params(null, null)))
                    .as(role.name()).isInstanceOf(ForbiddenException.class);
        }
    }
}
