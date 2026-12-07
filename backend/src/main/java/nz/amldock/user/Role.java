package nz.amldock.user;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Four levels of access inside a reporting entity, below the platform administrator (ROOT):
 *
 * <pre>
 *   1  AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER   firm level
 *        Identical rights: everything in their reporting entity, every branch of it. That
 *        includes managing users — adding, removing, suspending, and changing the role or branch
 *        of anyone in the entity, one another included.
 *   2  ADMIN (Branch Admin), SALES_MANAGER                            branch level
 *        Identical rights: everything in the CDD section a compliance officer can do, for their
 *        own branch — create, edit, verify, hold, revert and delete deals, build the ownership
 *        structure, rate the risk, mark assurance. Plus their own training. No user management.
 *        One difference: SALES_MANAGER also reads Reporting › Management Reports for its branch.
 *   3  AGENT, AGENT_PA                                                branch level
 *        Create deals, and work their own (and any they are added to) until verified.
 *   4  AUDIT, FINANCE                                                 branch specialists
 *        AUDIT reads every section of its branch and writes nothing but its own settings; it may
 *        hold seats in several branches and several reporting entities. FINANCE keeps the
 *        International Fund Transaction Register and reads the Management Report over the
 *        branches it holds FINANCE in.
 * </pre>
 *
 * <p>Only ROOT and level 1 create or manage users ({@link #managesUsers()}). Level 1 creates
 * every role but ROOT, its own peers included; UserService pins those appointments to the
 * creator's own entity.
 *
 * <p>AML_SUPPORT_OFFICER is the compliance officer under another name: every rule that names one
 * names both.
 *
 * <p>Firm/branch linkage per role:
 * <pre>
 *   ROOT                                                         → no firm, no branch
 *   AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER  → firm required, branch null
 *   SALES_MANAGER, AGENT, AGENT_PA, ADMIN, AUDIT, FINANCE        → firm required, branch required
 * </pre>
 *
 * <p>Mirrored by frontend/src/auth/roles.js.
 */
public enum Role {
    ROOT,
    AML_COMPLIANCE_OFFICER,
    AML_SUPPORT_OFFICER,
    SENIOR_MANAGER,
    SALES_MANAGER,
    AGENT,
    AGENT_PA,
    ADMIN,
    AUDIT,
    FINANCE;

    /**
     * The access level this role sits at, 1 (most) to 4, as laid out above. ROOT, which stands
     * outside the reporting entities, is 0.
     *
     * <p>A description of the levels rather than a rank to compare: who may create or manage whom
     * is {@link #canCreate} and {@link #managesUsers}, and a level-4 role is not "below" an agent
     * in any sense that grants the agent something over it.
     */
    public int level() {
        return switch (this) {
            case ROOT -> 0;
            case AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER -> 1;
            case ADMIN, SALES_MANAGER -> 2;
            case AGENT, AGENT_PA -> 3;
            case AUDIT, FINANCE -> 4;
        };
    }

    /** Every role this one may create. Empty = cannot create users. */
    public Set<Role> creatableRoles() {
        return Arrays.stream(values())
                .filter(this::canCreate)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * ROOT and level 1 create every role but ROOT; nobody else creates anyone. Level 1 creating a
     * peer is deliberate — a reporting entity stands up its own compliance staff without ROOT.
     */
    public boolean canCreate(Role target) {
        return managesUsers() && target != ROOT;
    }

    /**
     * May create, edit, suspend and remove users, and change their role or branch: ROOT, and
     * level 1 within its own reporting entity (UserService draws that line).
     */
    public boolean managesUsers() {
        return this == ROOT || isFirmLevel();
    }

    /**
     * Firm-level compliance staff (level 1): scoped to a firm, visibility across all its branches.
     *
     * This predicate carries meaning beyond linkage (who may be assigned AML training, who manages
     * users). Use {@link #requiresFirm()} / {@link #requiresBranch()} for the linkage question.
     */
    public boolean isFirmLevel() {
        return isComplianceOfficer() || this == SENIOR_MANAGER;
    }

    /** The compliance officer, under either name. */
    public boolean isComplianceOfficer() {
        return this == AML_COMPLIANCE_OFFICER || this == AML_SUPPORT_OFFICER;
    }

    /**
     * Level 2: the branch's own decision-makers. Within their branch they do in the CDD section
     * what a compliance officer does across the firm — see DealLifecycleService.isDecider.
     */
    public boolean isBranchManager() {
        return this == ADMIN || this == SALES_MANAGER;
    }

    /**
     * May hold memberships in more than one reporting entity at once. Everyone else is active in
     * one entity (though possibly in several of its branches).
     */
    public boolean mayServeSeveralFirms() {
        return isFirmLevel() || this == AUDIT;
    }

    /**
     * May delete a record from a register — a compliance document version, a register entry, a
     * training course, provider or session.
     *
     * <p>The firm's compliance staff plus the platform owner. Listed rather than derived from
     * {@link #isFirmLevel()}, which it happens to coincide with: who may delete and who is
     * firm-level staff are different questions, and one should be able to move without dragging
     * the other.
     *
     * <p>Narrower rights sit beside this one rather than inside it: FINANCE may delete entries of
     * its own branch's fund transaction register (InternationalFundTransactionService), and
     * deleting a <em>deal</em> has its own rule (DealService.assertCanDelete).
     *
     * <p>Mirrored by DELETE_ROLES in frontend/src/auth/roles.js.
     */
    public boolean canDeleteRecords() {
        return this == ROOT || this == SENIOR_MANAGER || isComplianceOfficer();
    }

    /**
     * Branch-level line staff (levels 2 and 3): scoped to a single branch within a firm. Excludes
     * the specialists (AUDIT, FINANCE), which are also held per branch but take no part in what
     * this predicate also decides (training assignment, deal work). Use {@link #requiresBranch()}
     * for linkage.
     */
    public boolean isBranchLevel() {
        return this == SALES_MANAGER || this == AGENT || this == AGENT_PA || this == ADMIN;
    }

    /**
     * Sees every reporting entity rather than one. A scoping question only — it grants visibility,
     * never the right to change anything.
     */
    public boolean seesAllFirms() {
        return this == ROOT;
    }

    /**
     * Reads everything, writes nothing. Enforced globally by
     * {@link nz.amldock.auth.AuditReadOnlyFilter} rather than by remembering to leave this role
     * out of every write gate.
     */
    public boolean isReadOnly() {
        return this == AUDIT;
    }

    /**
     * The branch specialists: held per branch, reading (AUDIT) or working (FINANCE) one branch at a
     * time — the session's. See {@link UserPrincipal#pinBranch}.
     */
    public boolean isBranchSpecialist() {
        return this == AUDIT || this == FINANCE;
    }

    public boolean requiresFirm() {
        return this != ROOT;
    }

    public boolean requiresBranch() {
        return isBranchLevel() || this == AUDIT || this == FINANCE;
    }
}
