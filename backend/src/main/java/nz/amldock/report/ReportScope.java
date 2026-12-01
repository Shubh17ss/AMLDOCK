package nz.amldock.report;

import nz.amldock.deal.DealScope;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.util.Set;

/**
 * What one report request covers, resolved and checked by {@link ManagementReportService}.
 *
 * @param deals     the firm-wide deal scope, for the deal-based sections
 * @param firmId    the firm, always set: there is no platform-wide report
 * @param branchIds the branches, or null for the whole firm; known to belong to {@code firmId}.
 *                  One for a branch picked in the toolbar; several for an auditor or finance user
 *                  reporting over every branch they hold a seat in.
 */
record ReportScope(DealScope deals, long firmId, Set<Long> branchIds, ReportWindow window) {

    ReportScope {
        branchIds = branchIds == null ? null : Set.copyOf(branchIds);
    }

    /** {@link DealScope#appendWhere}, narrowed to {@link #branchIds} when set. */
    void appendDealWhere(StringBuilder sql, MapSqlParameterSource params, String d) {
        deals.appendWhere(sql, params, d);
        if (branchIds != null) {
            sql.append(" AND ").append(d).append(".firm_branch_id IN (:reportBranches)");
            params.addValue("reportBranches", branchIds);
        }
    }
}
