package nz.amldock.user;

import nz.amldock.auth.RefreshTokenRepository;
import nz.amldock.auth.TokenStateCache;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.dto.UpdateUserRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/**
 * Changing a user's role or branch — level 1's call within its own reporting entity since the role
 * redesign, ROOT's anywhere — and what it does to the person's seats:
 * <ul>
 *   <li>up to firm level: the one firm seat replaces every branch seat they held in the entity;</li>
 *   <li>down from firm level: the seat lands at a branch, which has to be named;</li>
 *   <li>a role held in one entity only can't be taken by someone still active in another;</li>
 *   <li>nobody changes their own, and level 2 changes nobody's;</li>
 *   <li>any change ends the sessions in that seat, because their access token claims the old role.</li>
 * </ul>
 * The real {@link MembershipService} runs over {@link MembershipFixture}, so these exercise the
 * seat rules rather than a stub of them.
 */
@ExtendWith(MockitoExtension.class)
class UserServiceRoleChangeTest {

    static final Long FIRM_A = 1L;
    static final Long FIRM_B = 2L;
    static final Long BRANCH_10 = 10L;
    static final Long BRANCH_11 = 11L;
    static final Long BRANCH_12 = 12L;
    static final Long BRANCH_20 = 20L;

    @Mock UserRepository users;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;
    @Mock PasswordEncoder encoder;
    @Mock RefreshTokenRepository refreshTokens;
    @Mock TokenStateCache tokenStates;
    @Mock nz.amldock.auth.otp.OtpCodeRepository otpCodes;

    UserService service;
    MembershipFixture memberships;

    final UserPrincipal amlco =
            new UserPrincipal(2L, "amlco@a.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null, true);
    final UserPrincipal seniorManager =
            new UserPrincipal(3L, "sm@a.com", null, Role.SENIOR_MANAGER, FIRM_A, null, true);

    @BeforeEach
    void setUp() {
        memberships = new MembershipFixture();
        service = new UserService(users, firms, branches, encoder, refreshTokens, tokenStates, otpCodes,
                memberships.repo, new MembershipService(memberships.repo, users, firms));
        for (Long firmId : new Long[]{FIRM_A, FIRM_B}) {
            RealEstateFirm firm = new RealEstateFirm();
            firm.setName(firmId.equals(FIRM_A) ? "Entity A" : "Entity B");
            firm.setActive(true);
            lenient().when(firms.findById(firmId)).thenReturn(Optional.of(firm));
        }
        for (Long b : new Long[]{BRANCH_10, BRANCH_11, BRANCH_12}) {
            lenient().when(branches.findById(b)).thenReturn(Optional.of(branchIn(FIRM_A)));
        }
        lenient().when(branches.findById(BRANCH_20)).thenReturn(Optional.of(branchIn(FIRM_B)));
    }

    private static FirmBranch branchIn(Long firmId) {
        FirmBranch branch = new FirmBranch();
        branch.setRealEstateFirmId(firmId);
        branch.setActive(true);
        return branch;
    }

    private User target(Long id, Role role, Long firmId, Long branchId) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setEmail("target" + id + "@x.com");
        u.setFullName("Target " + id);
        u.setRole(role);
        u.setRealEstateFirmId(firmId);
        u.setFirmBranchId(branchId);
        u.setActive(true);
        lenient().when(users.findById(id)).thenReturn(Optional.of(u));
        memberships.addHome(u);
        return u;
    }

    private static UpdateUserRequest moveTo(Role role, Long branchId) {
        return new UpdateUserRequest(null, null, role, null, branchId, null);
    }

    private List<FirmMembership> seats(Long userId, Long firmId) {
        return memberships.all().stream()
                .filter(m -> m.getUserId().equals(userId) && m.getRealEstateFirmId().equals(firmId))
                .toList();
    }

    /* ---------- across the branch levels ---------- */

    @Test
    void anAgentMovedToFinanceKeepsTheirSeatAndBranch() {
        User agent = target(50L, Role.AGENT, FIRM_A, BRANCH_10);

        service.update(amlco, 50L, null, moveTo(Role.FINANCE, null));

        assertThat(seats(50L, FIRM_A)).singleElement().satisfies(m -> {
            assertThat(m.getRole()).isEqualTo(Role.FINANCE);
            assertThat(m.getFirmBranchId()).isEqualTo(BRANCH_10);
        });
        assertThat(agent.getRole()).isEqualTo(Role.FINANCE);
        // Their token claims AGENT: every session in this seat ends at once.
        FirmMembership seat = seats(50L, FIRM_A).get(0);
        assertThat(seat.getTokenVersion()).isEqualTo(1);
        verify(refreshTokens).revokeAllForMembership(eq(seat.getId()), any());
        assertThat(agent.getTokenVersion()).isZero();
    }

    @Test
    void aBranchMoveWithinTheFirmKeepsTheRole() {
        target(51L, Role.SALES_MANAGER, FIRM_A, BRANCH_10);

        service.update(seniorManager, 51L, null, moveTo(null, BRANCH_11));

        assertThat(seats(51L, FIRM_A)).singleElement().satisfies(m -> {
            assertThat(m.getRole()).isEqualTo(Role.SALES_MANAGER);
            assertThat(m.getFirmBranchId()).isEqualTo(BRANCH_11);
        });
    }

    /* ---------- up to firm level ---------- */

    /**
     * The firm seat covers every branch, and a firm seat and branch seats are never held together
     * in one entity — so the other seats fold into it, switched-off ones included.
     */
    @Test
    void movingUpToFirmLevelReplacesEveryBranchSeatWithTheOneFirmSeat() {
        User finance = target(52L, Role.FINANCE, FIRM_A, BRANCH_10);
        FirmMembership home = seats(52L, FIRM_A).get(0);
        memberships.add(52L, Role.FINANCE, FIRM_A, BRANCH_11, true);
        memberships.add(52L, Role.FINANCE, FIRM_A, BRANCH_12, false);

        service.update(amlco, 52L, null, home.getId(), moveTo(Role.AML_SUPPORT_OFFICER, null));

        assertThat(seats(52L, FIRM_A)).singleElement().satisfies(m -> {
            assertThat(m.getId()).isEqualTo(home.getId());
            assertThat(m.getRole()).isEqualTo(Role.AML_SUPPORT_OFFICER);
            assertThat(m.getFirmBranchId()).isNull();
            assertThat(m.isActive()).isTrue();
        });
        assertThat(finance.getRole()).isEqualTo(Role.AML_SUPPORT_OFFICER);
        assertThat(finance.getFirmBranchId()).isNull();
    }

    /** Auditors and officers may both span entities, so the other entity's seat is no obstacle. */
    @Test
    void anAuditorInTwoEntitiesMayBecomeAnOfficerInOne() {
        target(53L, Role.AUDIT, FIRM_A, BRANCH_10);
        memberships.add(53L, Role.AUDIT, FIRM_B, BRANCH_20, true);

        service.update(amlco, 53L, null, moveTo(Role.AML_COMPLIANCE_OFFICER, null));

        assertThat(seats(53L, FIRM_A)).singleElement()
                .extracting(FirmMembership::getRole).isEqualTo(Role.AML_COMPLIANCE_OFFICER);
        assertThat(seats(53L, FIRM_B)).singleElement()
                .extracting(FirmMembership::getRole).isEqualTo(Role.AUDIT);
    }

    /* ---------- down from firm level ---------- */

    @Test
    void movingDownFromFirmLevelNeedsABranch() {
        target(54L, Role.SENIOR_MANAGER, FIRM_A, null);

        assertThatThrownBy(() -> service.update(amlco, 54L, null, moveTo(Role.AGENT, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("requires firmBranchId");

        service.update(amlco, 54L, null, moveTo(Role.AGENT, BRANCH_10));

        assertThat(seats(54L, FIRM_A)).singleElement().satisfies(m -> {
            assertThat(m.getRole()).isEqualTo(Role.AGENT);
            assertThat(m.getFirmBranchId()).isEqualTo(BRANCH_10);
        });
    }

    /** A switched-off seat of theirs at the destination is their own past, not a conflict. */
    @Test
    void anOldSwitchedOffSeatAtTheBranchMakesRoom() {
        target(55L, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null);
        FirmMembership firmSeat = seats(55L, FIRM_A).get(0);
        memberships.add(55L, Role.AGENT, FIRM_A, BRANCH_10, false);

        // Two rows here, so the request names its seat — as the user list, one row per seat, does.
        service.update(seniorManager, 55L, null, firmSeat.getId(), moveTo(Role.ADMIN, BRANCH_10));

        assertThat(seats(55L, FIRM_A)).singleElement().satisfies(m -> {
            assertThat(m.getRole()).isEqualTo(Role.ADMIN);
            assertThat(m.getFirmBranchId()).isEqualTo(BRANCH_10);
            assertThat(m.isActive()).isTrue();
        });
    }

    @Test
    void anActiveSeatAtTheDestinationBranchIsAConflict() {
        target(56L, Role.AGENT, FIRM_A, BRANCH_10);
        memberships.add(56L, Role.AGENT, FIRM_A, BRANCH_11, true);
        FirmMembership home = seats(56L, FIRM_A).get(0);

        assertThatThrownBy(() -> service.update(amlco, 56L, null, home.getId(), moveTo(null, BRANCH_11)))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }

    /** An agent belongs to one entity; an officer of two can't become one in either. */
    @Test
    void anOfficerInTwoEntitiesCannotBecomeAnAgentInOne() {
        User officer = target(57L, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null);
        memberships.add(57L, Role.AML_COMPLIANCE_OFFICER, FIRM_B, null, true);

        assertThatThrownBy(() -> service.update(amlco, 57L, null, moveTo(Role.AGENT, BRANCH_10)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("one reporting entity only");
        assertThat(officer.getRole()).isEqualTo(Role.AML_COMPLIANCE_OFFICER);
    }

    /* ---------- who may ---------- */

    @Test
    void nobodyChangesTheirOwnRole() {
        target(2L, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null);

        assertThatThrownBy(() -> service.update(amlco, 2L, null, moveTo(Role.AGENT, BRANCH_10)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("your own role");
    }

    @Test
    void nobodyIsMadeRoot() {
        target(58L, Role.AGENT, FIRM_A, BRANCH_10);

        assertThatThrownBy(() -> service.update(amlco, 58L, null, moveTo(Role.ROOT, null)))
                .isInstanceOf(ForbiddenException.class);
    }

    /** Level 2 manages no users, its own branch's included. */
    @Test
    void aBranchManagerChangesNobodysRole() {
        target(59L, Role.AGENT, FIRM_A, BRANCH_10);

        for (Role role : new Role[]{Role.SALES_MANAGER, Role.ADMIN}) {
            UserPrincipal manager = new UserPrincipal(60L, "mgr@a.com", null, role, FIRM_A, BRANCH_10, true);
            assertThatThrownBy(() -> service.update(manager, 59L, null, moveTo(Role.AGENT_PA, null)))
                    .as(role.name())
                    .isInstanceOf(ForbiddenException.class);
        }
        assertThat(seats(59L, FIRM_A)).singleElement()
                .extracting(FirmMembership::getRole).isEqualTo(Role.AGENT);
    }

    @Test
    void anotherFirmsOfficerCannotReachTheUser() {
        target(61L, Role.AGENT, FIRM_A, BRANCH_10);
        UserPrincipal foreign =
                new UserPrincipal(4L, "amlco@b.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_B, null, true);

        assertThatThrownBy(() -> service.update(foreign, 61L, null, moveTo(Role.FINANCE, null)))
                .isInstanceOf(nz.amldock.common.exception.NotFoundException.class);
    }
}
