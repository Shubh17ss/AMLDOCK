package nz.amldock.user;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The role model is a security boundary, so the "who may create whom" matrix and the four levels
 * are pinned here rather than left to the enum's logic.
 */
class RoleTest {

    private static final Role[] LEVEL_1 = {
            Role.AML_COMPLIANCE_OFFICER, Role.AML_SUPPORT_OFFICER, Role.SENIOR_MANAGER};
    private static final Role[] EVERYONE_ELSE = {
            Role.ADMIN, Role.SALES_MANAGER, Role.AGENT, Role.AGENT_PA, Role.AUDIT, Role.FINANCE};

    @Test
    void levelOneMayCreateEveryRoleButRootTheirPeersIncluded() {
        for (Role actor : LEVEL_1) {
            assertThat(actor.managesUsers()).as("%s manages users", actor).isTrue();
            assertThat(actor.creatableRoles())
                    .as("%s creates", actor)
                    .hasSize(Role.values().length - 1)
                    .doesNotContain(Role.ROOT);
        }
    }

    @Test
    void nobodyMayCreateRoot() {
        for (Role actor : Role.values()) {
            assertThat(actor.canCreate(Role.ROOT))
                    .as("%s must not be able to create ROOT", actor)
                    .isFalse();
        }
    }

    @Test
    void rootMayCreateEveryoneButRoot() {
        assertThat(Role.ROOT.managesUsers()).isTrue();
        assertThat(Role.ROOT.creatableRoles()).hasSize(Role.values().length - 1);
    }

    /** Levels 2–4 manage nobody: the sales manager lost its branch user page in this redesign. */
    @Test
    void onlyRootAndLevelOneManageUsers() {
        for (Role actor : EVERYONE_ELSE) {
            assertThat(actor.managesUsers()).as("%s manages users", actor).isFalse();
            assertThat(actor.creatableRoles()).as("%s creates", actor).isEmpty();
        }
    }

    @Test
    void theFourLevels() {
        assertThat(Role.ROOT.level()).isZero();
        for (Role r : LEVEL_1) assertThat(r.level()).as(r.name()).isEqualTo(1);
        assertThat(Role.ADMIN.level()).isEqualTo(2);
        assertThat(Role.SALES_MANAGER.level()).isEqualTo(2);
        assertThat(Role.AGENT.level()).isEqualTo(3);
        assertThat(Role.AGENT_PA.level()).isEqualTo(3);
        assertThat(Role.AUDIT.level()).isEqualTo(4);
        assertThat(Role.FINANCE.level()).isEqualTo(4);
    }

    /** Level 2 is the branch admin and the sales manager, alike. */
    @Test
    void theBranchManagersAreTheBranchAdminAndTheSalesManager() {
        for (Role r : Role.values()) {
            assertThat(r.isBranchManager()).as(r.name())
                    .isEqualTo(r == Role.ADMIN || r == Role.SALES_MANAGER);
        }
        assertThat(Role.ADMIN.isBranchLevel()).isTrue();
        assertThat(Role.SALES_MANAGER.isBranchLevel()).isTrue();
    }

    /** The support officer is the compliance officer under another name. */
    @Test
    void aSupportOfficerIsAComplianceOfficerInAllButName() {
        Role so = Role.AML_SUPPORT_OFFICER, co = Role.AML_COMPLIANCE_OFFICER;
        assertThat(so.level()).isEqualTo(co.level());
        assertThat(so.isFirmLevel()).isTrue();
        assertThat(so.isComplianceOfficer()).isTrue();
        assertThat(so.canDeleteRecords()).isTrue();
        assertThat(so.requiresBranch()).isFalse();
        assertThat(so.creatableRoles()).isEqualTo(co.creatableRoles());
    }

    /** V74: the specialists are held per branch, and only the auditor spans entities. */
    @Test
    void theBranchSpecialistsNeedABranchAndAppointNobody() {
        for (Role r : new Role[]{Role.AUDIT, Role.FINANCE}) {
            assertThat(r.requiresFirm()).as("%s firm", r).isTrue();
            assertThat(r.requiresBranch()).as("%s branch", r).isTrue();
            assertThat(r.isBranchSpecialist()).isTrue();
            assertThat(r.isBranchLevel()).as("%s is no line staff", r).isFalse();
            assertThat(r.seesAllFirms()).isFalse();
            assertThat(r.creatableRoles()).isEmpty();
        }
        assertThat(Role.AUDIT.mayServeSeveralFirms()).isTrue();
        assertThat(Role.FINANCE.mayServeSeveralFirms()).isFalse();
        assertThat(Role.SENIOR_MANAGER.canCreate(Role.AUDIT)).isTrue();
        assertThat(Role.SALES_MANAGER.canCreate(Role.AUDIT)).isFalse();
    }

    @Test
    void onlyRootSeesEveryFirm() {
        for (Role r : Role.values()) {
            assertThat(r.seesAllFirms()).as(r.name()).isEqualTo(r == Role.ROOT);
            assertThat(r.requiresFirm()).as(r.name()).isEqualTo(r != Role.ROOT);
        }
    }
}
