package nz.amldock.user;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Organisational hierarchy by privilege rank (a user may create any role with a strictly lower
 * rank, never a higher one):
 *
 *   ROOT (4, platform)
 *     └─ AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER (3, firm level)
 *          └─ SALES_MANAGER (2, branch level)
 *               └─ AGENT, AGENT_PA, ADMIN (1, branch level)
 *
 * One exception to "strictly lower": firm-level staff may appoint firm-level peers, so a
 * compliance officer or senior manager can stand up the other compliance roles for their own
 * reporting entity without ROOT. UserService pins those appointments to the creator's firm.
 *
 * AML_SUPPORT_OFFICER is the compliance officer under another name: every rule that names one
 * names both.
 *
 * Two specialist roles sit outside that line of management. Neither may create users. Both are
 * held per branch, and one account may hold them in several branches:
 *   AUDIT (2, branch)    → reads every section of its branch and writes nothing, bar its own
 *                          profile and notification settings. May span reporting entities.
 *   FINANCE (2, branch)  → the International Fund Transaction Register, plus the Management
 *                          Report over the branches it holds FINANCE in.
 *
 * Firm/branch linkage per tier:
 *   ROOT                                                         → no firm, no branch
 *   AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER  → firm required, branch null
 *   SALES_MANAGER, AGENT, AGENT_PA, ADMIN, AUDIT, FINANCE        → firm required, branch required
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

    /** Higher rank = more privilege. A role may only create roles ranked strictly below it. */
    public int privilegeRank() {
        return switch (this) {
            case ROOT -> 4;
            case AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER -> 3;
            // Specialists rank alongside the sales manager: ROOT and firm-level staff may appoint
            // them, a sales manager may not, and canCreate stops them appointing anyone.
            case SALES_MANAGER, AUDIT, FINANCE -> 2;
            case AGENT, AGENT_PA, ADMIN -> 1;
        };
    }

    /** Every role this one may create. Empty = cannot create users. */
    public Set<Role> creatableRoles() {
        return Arrays.stream(values())
                .filter(this::canCreate)
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean canCreate(Role target) {
        // The specialists manage nobody. Without this their rank alone would let them appoint
        // every branch-level role.
        if (this == AUDIT || this == FINANCE) {
            return false;
        }
        // Firm-level peers may appoint each other within their own reporting entity.
        if (isFirmLevel() && target.isFirmLevel()) {
            return true;
        }
        return this.privilegeRank() > target.privilegeRank();
    }

    /**
     * Firm-level compliance staff: scoped to a firm, visibility across all its branches.
     *
     * This predicate carries meaning beyond linkage (who may be assigned AML training, who may
     * appoint firm-level peers). Use {@link #requiresFirm()} / {@link #requiresBranch()} for the
     * linkage question.
     */
    public boolean isFirmLevel() {
        return isComplianceOfficer() || this == SENIOR_MANAGER;
    }

    /** The compliance officer, under either name. */
    public boolean isComplianceOfficer() {
        return this == AML_COMPLIANCE_OFFICER || this == AML_SUPPORT_OFFICER;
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
     * <p>The firm's compliance staff plus the platform owner. The compliance officer was excluded
     * until now, which sat oddly beside the review rights they already hold over the same
     * registers: they could declare a document reviewed but not remove a version filed in error.
     *
     * <p>Listed rather than derived from {@link #isFirmLevel()}, which it happens to coincide
     * with: who may delete and who is firm-level staff are different questions, and one should be
     * able to move without dragging the other.
     *
     * <p>Deleting a <em>deal</em> is a different question again, with its own rule — the deal's
     * author may delete their own — and does not read this. See DealService.
     *
     * <p>Mirrored by DELETE_ROLES in frontend/src/auth/roles.js.
     */
    public boolean canDeleteRecords() {
        return this == ROOT || this == SENIOR_MANAGER || isComplianceOfficer();
    }

    /**
     * Branch-level line staff: scoped to a single branch within a firm. Excludes the specialists
     * (AUDIT, FINANCE), which are also held per branch but take no part in what this predicate
     * also decides (training assignment, deal work). Use {@link #requiresBranch()} for linkage.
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
