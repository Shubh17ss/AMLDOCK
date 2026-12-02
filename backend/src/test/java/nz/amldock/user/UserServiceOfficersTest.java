package nz.amldock.user;

import nz.amldock.auth.RefreshTokenRepository;
import nz.amldock.auth.TokenStateCache;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.dto.CreateUserRequest;
import nz.amldock.user.dto.UpdateUserRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The role redesign's user-management rules:
 * <ul>
 *   <li>a senior manager may manage (suspend, remove) compliance and support officers; officers
 *       still may not manage a senior manager or each other, and nobody removes themselves;</li>
 *   <li>firm-level staff may appoint auditors (no longer ROOT's alone);</li>
 *   <li>an account seated in several branches is acted on one seat at a time.</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class UserServiceOfficersTest {

    static final Long FIRM_A = 1L;
    static final Long BRANCH_10 = 10L;
    static final Long BRANCH_11 = 11L;

    @Mock UserRepository users;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;
    @Mock PasswordEncoder encoder;
    @Mock RefreshTokenRepository refreshTokens;
    @Mock TokenStateCache tokenStates;

    UserService service;
    MembershipFixture memberships;

    final UserPrincipal seniorManager =
            new UserPrincipal(2L, "sm@a.com", null, Role.SENIOR_MANAGER, FIRM_A, null, true);
    final UserPrincipal amlco =
            new UserPrincipal(3L, "amlco@a.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null, true);
    final UserPrincipal amlso =
            new UserPrincipal(4L, "amlso@a.com", null, Role.AML_SUPPORT_OFFICER, FIRM_A, null, true);

    @BeforeEach
    void setUp() {
        memberships = new MembershipFixture();
        service = new UserService(users, firms, branches, encoder, refreshTokens, tokenStates,
                memberships.repo, new MembershipService(memberships.repo, users, firms));
        RealEstateFirm firm = new RealEstateFirm();
        firm.setActive(true);
        lenient().when(firms.findById(FIRM_A)).thenReturn(Optional.of(firm));
        for (Long b : new Long[]{BRANCH_10, BRANCH_11}) {
            FirmBranch branch = new FirmBranch();
            branch.setRealEstateFirmId(FIRM_A);
            branch.setActive(true);
            lenient().when(branches.findById(b)).thenReturn(Optional.of(branch));
        }
    }

    private User target(Long id, Role role, Long branchId) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setEmail("target" + id + "@x.com");
        u.setFullName("Target " + id);
        u.setRole(role);
        u.setRealEstateFirmId(FIRM_A);
        u.setFirmBranchId(branchId);
        u.setActive(true);
        lenient().when(users.findById(id)).thenReturn(Optional.of(u));
        memberships.addHome(u);
        return u;
    }

    private static UpdateUserRequest setActive(boolean active) {
        return new UpdateUserRequest(null, null, null, null, null, active);
    }

    /* ---------- senior manager over officers ---------- */

    @Test
    void aSeniorManagerMaySuspendAComplianceOfficer() {
        User officer = target(50L, Role.AML_COMPLIANCE_OFFICER, null);

        service.update(seniorManager, 50L, null, setActive(false));

        assertThat(officer.isActive()).isFalse();
    }

    @Test
    void aSeniorManagerMayRemoveASupportOfficer() {
        User officer = target(51L, Role.AML_SUPPORT_OFFICER, null);

        service.delete(seniorManager, 51L, null);

        // Their only membership, so the account goes (its row cascades in the database).
        verify(users).delete(officer);
    }

    @Test
    void aSeniorManagerStillCannotManageAnotherSeniorManager() {
        target(52L, Role.SENIOR_MANAGER, null);

        assertThatThrownBy(() -> service.delete(seniorManager, 52L, null))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("platform administrator");
    }

    @Test
    void aSeniorManagerCannotRemoveThemselves() {
        target(2L, Role.SENIOR_MANAGER, null);

        assertThatThrownBy(() -> service.delete(seniorManager, 2L, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("your own account");
    }

    @Test
    void officersCannotManageASeniorManager() {
        target(52L, Role.SENIOR_MANAGER, null);

        for (UserPrincipal officer : new UserPrincipal[]{amlco, amlso}) {
            assertThatThrownBy(() -> service.delete(officer, 52L, null))
                    .isInstanceOf(ForbiddenException.class);
        }
    }

    @Test
    void officersCannotDeleteEachOther() {
        target(53L, Role.AML_SUPPORT_OFFICER, null);

        assertThatThrownBy(() -> service.delete(amlco, 53L, null))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("senior manager");
    }

    /** Status is the one thing firm-level peers may change on each other. */
    @Test
    void butMaySuspendEachOther() {
        User officer = target(54L, Role.AML_COMPLIANCE_OFFICER, null);

        service.update(amlso, 54L, null, setActive(false));

        assertThat(officer.isActive()).isFalse();
    }

    @Test
    void aSupportOfficerManagesBranchStaffLikeAComplianceOfficer() {
        User agent = target(55L, Role.AGENT, BRANCH_10);

        service.update(amlso, 55L, null, setActive(false));

        assertThat(agent.isActive()).isFalse();
    }

    /* ---------- appointing the branch specialists ---------- */

    @Test
    void firmLevelStaffMayAppointAnAuditorToABranch() {
        when(users.findByEmailIgnoreCase(any())).thenReturn(Optional.empty());
        when(users.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            ReflectionTestUtils.setField(u, "id", 70L);
            return u;
        });

        UserService.Created created = service.create(amlso, new CreateUserRequest(
                "auditor@x.com", "Auditor", Role.AUDIT, FIRM_A, BRANCH_10));

        assertThat(created.member().role()).isEqualTo(Role.AUDIT);
        assertThat(created.member().branchId()).isEqualTo(BRANCH_10);
    }

    @Test
    void anAuditorNeedsABranch() {
        assertThatThrownBy(() -> service.create(seniorManager, new CreateUserRequest(
                "auditor@x.com", "Auditor", Role.AUDIT, FIRM_A, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("requires firmBranchId");
    }

    /* ---------- one seat at a time ---------- */

    @Test
    void anAccountInTwoBranchesIsActedOnBySeat() {
        target(56L, Role.AGENT, BRANCH_10);
        FirmMembership second = memberships.add(56L, Role.AGENT, FIRM_A, BRANCH_11, true);

        assertThatThrownBy(() -> service.update(amlco, 56L, null, setActive(false)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("several branches");

        service.update(amlco, 56L, null, second.getId(), setActive(false));

        assertThat(second.isActive()).isFalse();
        assertThat(memberships.all().stream()
                .filter(m -> m.getUserId().equals(56L) && m.getFirmBranchId().equals(BRANCH_10))
                .findFirst().orElseThrow().isActive()).isTrue();
    }

    @Test
    void removingOneSeatKeepsTheAccountAndTheOtherSeat() {
        target(57L, Role.FINANCE, BRANCH_10);
        FirmMembership second = memberships.add(57L, Role.FINANCE, FIRM_A, BRANCH_11, true);

        service.delete(seniorManager, 57L, null, second.getId());

        assertThat(memberships.all()).filteredOn(m -> m.getUserId().equals(57L))
                .extracting(FirmMembership::getFirmBranchId).containsExactly(BRANCH_10);
    }
}
