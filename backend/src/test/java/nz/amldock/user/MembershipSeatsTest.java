package nz.amldock.user;

import nz.amldock.common.exception.ApiException;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;

/**
 * V74: one membership per seat — the firm-level seat of an entity, or one per branch. An account
 * may hold several branch seats in one entity (one role each), never a firm seat beside them, and
 * only firm-level staff and auditors may span entities.
 */
@ExtendWith(MockitoExtension.class)
class MembershipSeatsTest {

    static final Long FIRM_A = 1L;
    static final Long FIRM_B = 2L;
    static final Long BRANCH_A1 = 10L;
    static final Long BRANCH_A2 = 11L;
    static final Long BRANCH_B1 = 20L;

    @Mock UserRepository users;
    @Mock RealEstateFirmRepository firms;

    MembershipFixture rows;
    MembershipService service;

    @BeforeEach
    void setUp() {
        rows = new MembershipFixture();
        service = new MembershipService(rows.repo, users, firms);
        for (Long id : new Long[]{FIRM_A, FIRM_B}) {
            RealEstateFirm f = new RealEstateFirm();
            f.setName("Entity " + id);
            lenient().when(firms.findById(id)).thenReturn(Optional.of(f));
        }
    }

    private User account(Long id, Role role, Long firmId, Long branchId) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setEmail("user" + id + "@x.com");
        u.setRole(role);
        u.setRealEstateFirmId(firmId);
        u.setFirmBranchId(branchId);
        u.setActive(true);
        rows.addHome(u);
        return u;
    }

    private static void assertConflict(Runnable r, String message) {
        assertThatThrownBy(r::run)
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining(message);
    }

    /* ---------- several branches of one entity ---------- */

    @Test
    void anAgentMayBeSeatedInASecondBranchOfTheSameEntity() {
        User u = account(5L, Role.AGENT, FIRM_A, BRANCH_A1);

        MembershipService.Joined joined = service.join(u, Role.AGENT, FIRM_A, BRANCH_A2, false);

        assertThat(joined.existed()).isFalse();
        assertThat(service.activeOf(5L)).extracting(FirmMembership::getFirmBranchId)
                .containsExactly(BRANCH_A1, BRANCH_A2);
        // The home stays where it was.
        assertThat(u.getFirmBranchId()).isEqualTo(BRANCH_A1);
    }

    @Test
    void theRoleMayDifferBetweenBranches() {
        User u = account(5L, Role.AGENT, FIRM_A, BRANCH_A1);

        service.join(u, Role.SALES_MANAGER, FIRM_A, BRANCH_A2, false);

        assertThat(service.seat(5L, FIRM_A, BRANCH_A1)).get()
                .extracting(FirmMembership::getRole).isEqualTo(Role.AGENT);
        assertThat(service.seat(5L, FIRM_A, BRANCH_A2)).get()
                .extracting(FirmMembership::getRole).isEqualTo(Role.SALES_MANAGER);
    }

    @Test
    void theSameBranchTwiceIsAConflict() {
        User u = account(5L, Role.FINANCE, FIRM_A, BRANCH_A1);

        assertConflict(() -> service.join(u, Role.FINANCE, FIRM_A, BRANCH_A1, false),
                "already a member of this branch");
    }

    @Test
    void aFirmSeatAndABranchSeatDoNotMix() {
        User officer = account(5L, Role.AML_SUPPORT_OFFICER, FIRM_A, null);
        assertConflict(() -> service.join(officer, Role.AGENT, FIRM_A, BRANCH_A1, false),
                "firm-wide role and a branch role");

        User agent = account(6L, Role.AGENT, FIRM_A, BRANCH_A1);
        assertConflict(() -> service.join(agent, Role.SENIOR_MANAGER, FIRM_A, null, false),
                "firm-wide role and a branch role");
    }

    @Test
    void activeBranchesAreTheSeatsHeldInThatRole() {
        User u = account(5L, Role.FINANCE, FIRM_A, BRANCH_A1);
        service.join(u, Role.FINANCE, FIRM_A, BRANCH_A2, false);

        assertThat(service.activeBranches(5L, FIRM_A, Role.FINANCE))
                .containsExactlyInAnyOrder(BRANCH_A1, BRANCH_A2);
        assertThat(service.activeBranches(5L, FIRM_A, Role.AUDIT)).isEmpty();
    }

    @Test
    void aSwitchedOffSeatLeavesTheBranchSet() {
        User u = account(5L, Role.FINANCE, FIRM_A, BRANCH_A1);
        FirmMembership second = service.join(u, Role.FINANCE, FIRM_A, BRANCH_A2, false).membership();

        service.setActive(u, second, false, false);

        assertThat(service.activeBranches(5L, FIRM_A, Role.FINANCE)).containsExactly(BRANCH_A1);
    }

    /* ---------- across entities ---------- */

    @Test
    void anAuditorMaySpanEntities() {
        User u = account(5L, Role.AUDIT, FIRM_A, BRANCH_A1);

        service.join(u, Role.AUDIT, FIRM_B, BRANCH_B1, false);

        assertThat(service.activeOf(5L)).extracting(FirmMembership::getRealEstateFirmId)
                .containsExactly(FIRM_A, FIRM_B);
    }

    @Test
    void aSupportOfficerMaySpanEntitiesLikeAComplianceOfficer() {
        User u = account(5L, Role.AML_SUPPORT_OFFICER, FIRM_A, null);

        service.join(u, Role.AML_COMPLIANCE_OFFICER, FIRM_B, null, false);

        assertThat(service.activeOf(5L)).hasSize(2);
    }

    @Test
    void financeStaysInOneEntity() {
        User u = account(5L, Role.FINANCE, FIRM_A, BRANCH_A1);

        assertConflict(() -> service.join(u, Role.FINANCE, FIRM_B, BRANCH_B1, false),
                "Deactivate them there");
    }

    @Test
    void anAuditorCannotJoinWhereItsOtherSeatIsAnAgents() {
        User u = account(5L, Role.AGENT, FIRM_A, BRANCH_A1);

        assertConflict(() -> service.join(u, Role.AUDIT, FIRM_B, BRANCH_B1, false),
                "Only compliance officers, support officers, senior managers and auditors");
    }

    /* ---------- sessions ---------- */

    @Test
    void aRenewedSessionKeepsItsBranch() {
        User u = account(5L, Role.AGENT, FIRM_A, BRANCH_A1);
        service.join(u, Role.AGENT, FIRM_A, BRANCH_A2, false);

        assertThat(service.activeIn(5L, FIRM_A, BRANCH_A2)).get()
                .extracting(FirmMembership::getFirmBranchId).isEqualTo(BRANCH_A2);
        // A branch it no longer holds falls back to another active seat in the entity.
        assertThat(service.activeIn(5L, FIRM_A, 99L)).get()
                .extracting(FirmMembership::getFirmBranchId).isEqualTo(BRANCH_A1);
    }

    @Test
    void switchingHomeToAnotherBranchMovesTheAccountRow() {
        User u = account(5L, Role.AGENT, FIRM_A, BRANCH_A1);
        FirmMembership second = service.join(u, Role.SALES_MANAGER, FIRM_A, BRANCH_A2, false).membership();

        service.makeHome(u, second);
        service.syncAccount(u);

        assertThat(u.getFirmBranchId()).isEqualTo(BRANCH_A2);
        assertThat(u.getRole()).isEqualTo(Role.SALES_MANAGER);
    }
}
