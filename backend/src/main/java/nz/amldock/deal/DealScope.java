package nz.amldock.deal;

import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.user.UserPrincipal;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/**
 * Which deals a caller may list: the set-level twin of {@link DealLifecycleService#assertCanRead}.
 * Use that one for a single deal, this one for a list, because asserting per row would throw on
 * the first deal outside the caller's scope instead of leaving it out.
 *
 * <p>The requested firm and branch are <em>overwritten</em> by whatever the actor's own role
 * pins, not merely intersected with it. An agent asking for another branch still gets only their
 * own deals in the branch they are working in.
 *
 * <p>Every deal-scoped list goes through this one rule: the deals list, the dashboard summary,
 * the individuals register (which reaches people through their deals) and the assurance register.
 * A second transcription of it would be a second thing to keep right.
 *
 * @param creatorId set for agents: deals they created, plus any they have been added to
 * @param firmId    deals on any branch of this firm (for agents, their session's firm)
 * @param branchId  deals on this branch
 */
public record DealScope(Long creatorId, Long firmId, Long branchId) {

    /**
     * A switch with no default, so a new role fails to compile here rather than defaulting into
     * whichever branch happens to be last.
     */
    public static DealScope forActor(UserPrincipal actor, Long firmIdFilter, Long branchIdFilter) {
        Long creator = null;
        Long firm = firmIdFilter;
        Long branch = branchIdFilter;
        switch (actor.role()) {
            // Their own deals plus any they have been added to (deal_user), within the branch they
            // are working in. Moving to another firm (NV-07) or branch (audit finding 31) leaves
            // the old one's deals behind; an agent seated in several switches between them.
            case AGENT, AGENT_PA -> {
                creator = actor.id();
                firm = actor.realEstateFirmId();
                branch = actor.firmBranchId();
            }
            // An auditor reads its session's branch; one seated in several switches between them.
            case ADMIN, SALES_MANAGER, AUDIT -> branch = actor.firmBranchId();
            case AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER -> firm = actor.realEstateFirmId();
            // Sees every firm, so the caller's filters stand as given.
            case ROOT -> { /* honour passed filters verbatim */ }
            // Finance works in the fund register, not the CDD workspace. Stated rather than left
            // to fall through, which would have handed over every deal.
            case FINANCE -> throw new ForbiddenException("Deals are outside the finance role");
        }
        return new DealScope(creator, firm, branch);
    }

    /**
     * True when the scope narrows to one agent, branch or firm. Searches then test the scoped rows
     * directly (cost tracks the scope); only an unscoped, platform-wide search uses sub-selects
     * that let the trigram indexes find matches across the platform.
     */
    public boolean isNarrow() {
        return creatorId != null || branchId != null || firmId != null;
    }

    /**
     * Appends this scope as {@code AND ...} predicates on the deal table aliased {@code d}.
     * Optional parts are left out entirely rather than written as {@code :x IS NULL OR ...},
     * which keeps the plans index-friendly and sidesteps Postgres' untyped-null parameters.
     */
    public void appendWhere(StringBuilder sql, MapSqlParameterSource params, String d) {
        if (creatorId != null) {
            // A UNION of two indexed lookups (idx_deal_created_by, idx_deal_user_user), not
            // "created_by = :me OR id IN (deal_user ...)": that OR defeats both indexes and scanned
            // every deal on the platform, 650-800 ms per call at 500k deals
            // (perf/reports/2026-10-06-scale-500k.md). This costs the agent's own deals, whatever
            // the size of the platform.
            sql.append(" AND ").append(d).append(".id IN (SELECT sc.id FROM deal sc WHERE sc.created_by_user_id = :scopeCreator")
               .append(" UNION SELECT du.deal_id FROM deal_user du WHERE du.user_id = :scopeCreator)");
            params.addValue("scopeCreator", creatorId);
        }
        if (branchId != null) {
            sql.append(" AND ").append(d).append(".firm_branch_id = :scopeBranch");
            params.addValue("scopeBranch", branchId);
        }
        if (firmId != null) {
            sql.append(" AND ").append(d).append(".firm_branch_id IN ")
               .append("(SELECT fb.id FROM firm_branch fb WHERE fb.real_estate_firm_id = :scopeFirm)");
            params.addValue("scopeFirm", firmId);
        }
    }
}
