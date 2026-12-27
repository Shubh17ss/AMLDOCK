package nz.amldock.individual;

import nz.amldock.common.web.IdPage;
import nz.amldock.common.web.PageRequests;
import nz.amldock.common.web.SearchProbe;
import nz.amldock.deal.DealScope;
import nz.amldock.ownership.NodeType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * The owners register, paged in SQL. Applies the deal scope through the owner's own firm column
 * where it can, and through owner node → structure → deal otherwise, so the caller's whole book
 * of deals is never loaded to answer for one page. Returns node ids, newest first.
 */
@Repository
public class IndividualQuery {

    /** Server-side forms of the filters the registers used to apply in the browser. */
    public enum Residence {
        /** Country of residence recorded and different from the deal's reporting-entity country. */
        OVERSEAS,
        /** Nobody has recorded a country of residence (or the person record is gone). */
        UNANSWERED
    }

    /**
     * @param allTypes     every kind of owner, not only natural persons
     * @param q            contains-match on the owner's name (3+ characters)
     * @param verification only owners whose live status is this verification outcome; exceptions
     *                     are listed through {@link #registerPage}, which adds past versions
     * @param nodeType     only owners of this one type; outranks {@code allTypes}. The owner picker
     *                     uses it: adding a trust offers the firm's trusts, nothing else
     * @param pepFlagged   only owners whose latest completed PEP check failed, whether it still
     *                     stands as failed or a reviewer has since overridden it to passed. The
     *                     PEPs register, also listed through {@link #registerPage}.
     * @param excludeDealId leave out every record of an owner now on this deal, either side: the
     *                     deal's own, and the copies of them on other deals, which share an
     *                     {@code identity_key}. The owner picker names the deal being added to, so
     *                     nobody is offered twice; null for none
     */
    public record Filter(Long firmId, Long branchId, boolean allTypes, String q,
                         Residence residence, String verification, NodeType nodeType, boolean pepFlagged,
                         Long excludeDealId) {

        /** Asks for a state few owners are in, each with a partial index by branch (V88). */
        boolean sparse() {
            return residence != null || verification != null || pepFlagged;
        }

        /**
         * Beneficial Owners and Overseas Residents: who is on the deals, rather than what was decided
         * about them. Their past half is the owners since removed, marked as they go (V86, V87).
         */
        boolean removedOwners() {
            return verification == null && !pepFlagged && residence != Residence.UNANSWERED;
        }

        /**
         * The registers that read past versions as well as the live owners: Beneficial Owners,
         * Overseas Residents, CDD Exceptions and PEPs. "Residence unanswered" does not: it counts what
         * is still to be asked, and nobody will be asking someone no longer on the deal.
         */
        boolean keepsPast() {
            return removedOwners()
                    || (residence == null && (pepFlagged ? verification == null : EXCEPTION.equals(verification)));
        }

        public Filter(Long firmId, Long branchId, boolean allTypes, String q,
                      Residence residence, String verification, NodeType nodeType) {
            this(firmId, branchId, allTypes, q, residence, verification, nodeType, false, null);
        }

        public Filter(Long firmId, Long branchId, boolean allTypes, String q,
                      Residence residence, String verification, NodeType nodeType, boolean pepFlagged) {
            this(firmId, branchId, allTypes, q, residence, verification, nodeType, pepFlagged, null);
        }

        /** The registers' form, which never narrows to one type. */
        public Filter(Long firmId, Long branchId, boolean allTypes, String q,
                      Residence residence, String verification) {
            this(firmId, branchId, allTypes, q, residence, verification, null, false, null);
        }
    }

    /** A flagged run {@code f} that no later answer has replaced. */
    private static final String STANDING_FLAG = "f.status IN ('FAILED', 'OVERRIDDEN')"
            + " AND NOT EXISTS (SELECT 1 FROM pep_check p"
            + " WHERE p.ownership_node_id = f.ownership_node_id"
            + " AND p.status IN ('PASSED', 'FAILED', 'OVERRIDDEN')"
            + " AND p.id > f.id)";

    /**
     * Owners whose latest completed PEP check failed: a FAILED or OVERRIDDEN run with no later run
     * that answered (PASSED, FAILED or OVERRIDDEN) after it. A run still queued or in flight, one
     * that errored, or one superseded before it started answered nothing, so it neither adds an
     * owner nor takes one off. Driven from the flagged runs (idx_pep_check_flagged, V80), which are
     * few, rather than from every owner in scope. Left open for {@link #branchSql}; the caller
     * closes the bracket.
     */
    static final String PEP_FLAGGED_SQL = " AND n.id IN ("
            + "SELECT f.ownership_node_id FROM pep_check f WHERE " + STANDING_FLAG;

    /** Inlined as a literal so the partial indexes on it (V57, V82) apply. */
    private static final String EXCEPTION =
            nz.amldock.ownership.NodeVerificationStatus.VERIFIED_WITH_EXCEPTION.name();

    /** See {@link #versionPage}. */
    private static final String NOT_STILL_LIVE_SQL = " AND NOT EXISTS (SELECT 1 FROM ownership_node n"
            + " JOIN ownership_structure s ON s.id = n.ownership_structure_id"
            + " WHERE s.deal_id = v.deal_id AND n.node_type = vn.node_type"
            + " AND lower(n.display_name) = lower(vn.display_name)"
            + " AND (n.id = vn.source_node_id OR n.date_of_birth IS NOT DISTINCT FROM vn.date_of_birth))";

    /** See {@link #versionPage}. */
    private static final String NOT_NOW_ON_EXCLUDED_DEAL_SQL =
            " AND NOT EXISTS (SELECT 1 FROM ownership_node xn"
            + " JOIN ownership_structure xs ON xs.id = xn.ownership_structure_id"
            + " WHERE xs.deal_id = :excludeDeal"
            + " AND (xn.id = vn.source_node_id OR xn.identity_key = vn.identity_key))";

    private static final String NAME_MATCH = " ILIKE :q" + PageRequests.LIKE_ESCAPE;

    private final NamedParameterJdbcTemplate jdbc;
    private final SearchProbe probe;

    public IndividualQuery(NamedParameterJdbcTemplate jdbc, SearchProbe probe) {
        this.jdbc = jdbc;
        this.probe = probe;
    }

    public IdPage page(DealScope scope, Filter f, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String live = liveFromWhere(scope, f, params);

        long total = jdbc.queryForObject(PageRequests.cappedCountSql(live), params, Long.class);
        boolean exact = total <= PageRequests.COUNT_CAP;
        if (total == 0 || (exact && offset >= total)) return new IdPage(List.of(), total, exact);
        params.addValue("limit", limit).addValue("offset", offset);
        List<Long> ids = jdbc.queryForList("SELECT n.id" + live
                + " ORDER BY n.id DESC LIMIT :limit OFFSET :offset", params, Long.class);
        return new IdPage(ids, total, exact);
    }

    /** {@code FROM ... WHERE ...} over the live owners ({@code n}) in scope that match the filter. */
    private String liveFromWhere(DealScope scope, Filter f, MapSqlParameterSource params) {
        String pattern = PageRequests.containsPattern(f.q());
        // The owner carries its own branch and firm (V88, V56, kept exact by triggers), so this table
        // alone answers for either: no join through structure and deal, and a register walks the
        // (branch, id DESC) indexes and stops after the page. Only an agent's scope needs the deal,
        // to ask whether it is theirs. Search reads the owner's own name, so it never does.
        boolean joinDeal = scope.creatorId() != null;
        StringBuilder from = new StringBuilder(" FROM ownership_node n");
        if (joinDeal) {
            from.append(" JOIN ownership_structure s ON s.id = n.ownership_structure_id")
                .append(" JOIN deal d ON d.id = s.deal_id");
        }
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (joinDeal) scope.appendWhere(where, params, "d");
        // A whole firm by its own column, for the owner picker. A sparse state is indexed by branch
        // only (V88), so there the firm is its branches.
        if (scope.branchId() == null && scope.firmId() != null && !f.sparse()) {
            where.append(" AND n.real_estate_firm_id = :ownerFirm");
            params.addValue("ownerFirm", scope.firmId());
        } else {
            where.append(branchSql(scope, params, "n.firm_branch_id"));
        }
        if (f.nodeType() != null) {
            // Inlined like the verification status below; safe for the same reason (an enum name).
            where.append(" AND n.node_type = '").append(f.nodeType().name()).append("'");
        } else if (!f.allTypes()) {
            where.append(" AND n.node_type = 'INDIVIDUAL'");
        }
        // Sparse states are read off the owner row (V57: residence_country / is_overseas kept by
        // triggers) and each has a partial index, so a filter that matches few owners costs those
        // few, not every owner in the firm (1.1-1.4 s at 25k deals per firm before).
        if (f.verification() != null) {
            // Inlined, not bound: a partial index (idx_ownership_node_exception) only matches a
            // literal predicate, and the driver's generic prepared plans would not use it. Safe:
            // the value is a NodeVerificationStatus name, validated by the controller.
            String status = nz.amldock.ownership.NodeVerificationStatus.valueOf(f.verification()).name();
            where.append(" AND n.verification_status = '").append(status).append("'");
        }
        if (f.residence() == Residence.OVERSEAS) {
            where.append(" AND n.is_overseas");
        } else if (f.residence() == Residence.UNANSWERED) {
            where.append(" AND n.residence_country IS NULL");
        }
        if (f.pepFlagged()) {
            where.append(PEP_FLAGGED_SQL).append(branchSql(scope, params, "f.firm_branch_id")).append(")");
        }
        if (f.excludeDealId() != null) {
            // By identity, which every live owner has, so it covers the deal's own records too. Read
            // from that one deal's structures: the searched owners need no join to theirs.
            where.append(" AND n.identity_key NOT IN (SELECT xn.identity_key FROM ownership_node xn"
                    + " JOIN ownership_structure xs ON xs.id = xn.ownership_structure_id"
                    + " WHERE xs.deal_id = :excludeDeal)");
            params.addValue("excludeDeal", f.excludeDealId());
        }
        if (pattern != null) {
            where.append(nameSql(scope, true, pattern, "ownership_node", "n"));
            params.addValue("q", pattern);
        }
        return from.toString() + where;
    }

    /**
     * One row of a register that keeps past versions.
     *
     * @param nodeId        the owner; when {@code versionNodeId} is set, possibly no longer live
     * @param versionNodeId the {@code deal_version_node} the row is read from, or null when the
     *                      owner qualifies as they stand on the live deal
     */
    public record RegisterRef(Long nodeId, Long versionNodeId) {}

    /** One page of {@link RegisterRef}s; {@code total} and {@code exact} as in {@link IdPage}. */
    public record RegisterPage(List<RegisterRef> refs, long total, boolean exact) {}

    /**
     * A register that keeps past versions: Beneficial Owners, Overseas Residents, CDD Exceptions and
     * PEPs ({@link Filter#keepsPast}). Every owner who qualifies as they stand now, plus every owner who
     * does not but did in a past verified version: removed from the deal, re-verified, re-screened.
     * Each once, as the live owner if they qualify, else from the newest version in which they did.
     * Newest owner first.
     *
     * <p>Neither half looks for its owners by comparing versions with deals. Exceptions and PEPs
     * start from the qualifying rows, which are few and each have a partial index (V57 and V87, V80
     * and V85). Nearly every owner qualifies for Beneficial Owners, so there it is the removed ones
     * that are few, and they are marked as they go (V86), with whether they were overseas (V87).
     * Each of those rows carries its branch, first in its index (V88), so a register reads one
     * branch's and no others.
     *
     * <p>One statement over both sources rather than one after the other: the total and the paging
     * then hold at any size, where stopping at the count cap would silently drop records.
     *
     * <p>Takes the filter's firm, branch, type and name. Versions are scoped on the live deal, like
     * the live rows.
     */
    public RegisterPage registerPage(DealScope scope, Filter f, int limit, long offset) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String live = liveFromWhere(scope, f, params);
        String past = pastFromWhere(scope, f, params);

        long total = jdbc.queryForObject(PageRequests.cappedCountSql(" FROM (SELECT n.id, CAST(NULL AS BIGINT)" + live
                + " UNION ALL (" + pastSelect(f) + past + pastOrder(f) + ")) ex"), params, Long.class);
        boolean exact = total <= PageRequests.COUNT_CAP;
        if (total == 0 || (exact && offset >= total)) return new RegisterPage(List.of(), total, exact);
        return new RegisterPage(registerRefs(f, live, past, params, limit, offset), total, exact);
    }

    /**
     * The next owners of the same register after {@code beforeNodeId} (null for the first), without
     * the total. For the export, which reads all of it: continuing from the last row costs the same
     * at the end as at the start, where an offset reads everything before it again each time.
     */
    public List<RegisterRef> registerAfter(DealScope scope, Filter f, int limit, Long beforeNodeId) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String live = liveFromWhere(scope, f, params);
        String past = pastFromWhere(scope, f, params);
        if (beforeNodeId != null) {
            live += " AND n.id < :before";
            past += " AND vn.source_node_id < :before";
            params.addValue("before", beforeNodeId);
        }
        return registerRefs(f, live, past, params, limit, 0);
    }

    /**
     * Both halves in order and cut to what the page can need before they are merged. Without the cut
     * each was read whole: 112 ms a page rather than 0.1 for a firm of 25k deals.
     */
    private List<RegisterRef> registerRefs(Filter f, String live, String past, MapSqlParameterSource params,
                                           int limit, long offset) {
        params.addValue("limit", limit).addValue("offset", offset).addValue("reach", offset + limit);
        return jdbc.query("SELECT ex.node_id, ex.version_node_id FROM ("
                        + "(SELECT n.id AS node_id, CAST(NULL AS BIGINT) AS version_node_id" + live
                        + " ORDER BY n.id DESC LIMIT :reach) UNION ALL (" + pastSelect(f) + past
                        + " ORDER BY vn.source_node_id DESC" + (f.removedOwners() ? "" : ", vn.id DESC") + " LIMIT :reach)) ex"
                        + " ORDER BY ex.node_id DESC LIMIT :limit OFFSET :offset", params,
                (rs, i) -> new RegisterRef(rs.getLong("node_id"), rs.getObject("version_node_id", Long.class)));
    }

    /** One row an owner: their newest qualifying copy, except that a removed owner has only one marked. */
    private static String pastSelect(Filter f) {
        return f.removedOwners() ? "SELECT vn.source_node_id, vn.id"
                : "SELECT DISTINCT ON (vn.source_node_id) vn.source_node_id, vn.id";
    }

    /** What {@code DISTINCT ON} needs to pick by. */
    private static String pastOrder(Filter f) {
        return f.removedOwners() ? "" : " ORDER BY vn.source_node_id DESC, vn.id DESC";
    }

    /** The version half of {@link #registerPage}: owners the live half does not list. */
    private String pastFromWhere(DealScope scope, Filter f, MapSqlParameterSource params) {
        if (f.pepFlagged()) {
            return branchKeyedFromWhere(scope, f, params, " FROM deal_version_pep_check pc"
                            + " JOIN deal_version_node vn ON vn.deal_version_id = pc.deal_version_id"
                            + " AND vn.source_node_id = pc.source_node_id",
                    "pc.status IN ('FAILED', 'OVERRIDDEN')", "pc.firm_branch_id")
                    // Of the type the live half lists: one re-typed since is not listed there.
                    + " AND NOT EXISTS (SELECT 1 FROM ownership_node ln"
                    + " JOIN pep_check f ON f.ownership_node_id = ln.id"
                    + " WHERE ln.id = vn.source_node_id AND ln.node_type = vn.node_type AND " + STANDING_FLAG + ")";
        }
        if (f.removedOwners()) {
            // Marked only while the owner is off the deal: one added back is unmarked (V87).
            return branchKeyedFromWhere(scope, f, params, " FROM deal_version_node vn",
                    f.residence() == Residence.OVERSEAS ? "vn.removed_overseas" : "vn.removed_branch_id IS NOT NULL",
                    "vn.removed_branch_id");
        }
        return branchKeyedFromWhere(scope, f, params, " FROM deal_version_node vn",
                "vn.verification_status = '" + EXCEPTION + "'", "vn.exception_branch_id")
                + " AND NOT EXISTS (SELECT 1 FROM ownership_node ln WHERE ln.id = vn.source_node_id"
                + " AND ln.verification_status = '" + EXCEPTION + "')";
    }

    /**
     * {@code from} and {@code where} over a register's past rows, narrowed to the scope by the branch
     * those rows carry themselves (V88), as the live half is by the owner's. The deal is joined only
     * for an agent: asking it for the branch as well made the planner start from every deal there.
     */
    private String branchKeyedFromWhere(DealScope scope, Filter f, MapSqlParameterSource params,
                                        String from, String where, String branchColumn) {
        StringBuilder sql = new StringBuilder(from);
        boolean joinDeal = scope.creatorId() != null;
        if (joinDeal) {
            sql.append(" JOIN deal_version v ON v.id = vn.deal_version_id JOIN deal d ON d.id = v.deal_id");
        }
        sql.append(" WHERE ").append(where).append(branchSql(scope, params, branchColumn));
        if (joinDeal) scope.appendWhere(sql, params, "d");
        appendVersionOwner(sql, scope, true, f, params);
        return sql.toString();
    }

    /**
     * Narrows a row's own branch column to the scope, so other branches' rows are never read.
     *
     * <p>With a firm in scope as well, the branch must be one of its own. The firm is the actor's and
     * the branch is only what they asked for ({@link DealScope#forActor}), so without this an officer
     * could name another firm's branch and be shown it.
     */
    private static String branchSql(DealScope scope, MapSqlParameterSource params, String column) {
        if (scope.firmId() != null) params.addValue("ownerFirm", scope.firmId());
        if (scope.branchId() != null) {
            params.addValue("scopeBranch", scope.branchId());
            return " AND " + column + (scope.firmId() == null ? " = :scopeBranch"
                    : " = (SELECT sb.id FROM firm_branch sb"
                    + " WHERE sb.id = :scopeBranch AND sb.real_estate_firm_id = :ownerFirm)");
        }
        return scope.firmId() == null ? "" : " AND " + column
                + " IN (SELECT sb.id FROM firm_branch sb WHERE sb.real_estate_firm_id = :ownerFirm)";
    }

    /**
     * {@code FROM ... WHERE ...} over the owners past versions hold ({@code vn}), in scope and
     * matching the filter's type and name.
     */
    private String versionFromWhere(DealScope scope, Filter f, MapSqlParameterSource params) {
        StringBuilder sql = new StringBuilder(" FROM deal_version_node vn"
                + " JOIN deal_version v ON v.id = vn.deal_version_id"
                + " JOIN deal d ON d.id = v.deal_id WHERE 1 = 1");
        scope.appendWhere(sql, params, "d");
        appendVersionOwner(sql, scope, false, f, params);
        return sql.toString();
    }

    /** The filter's type and name, on a version's owners ({@code vn}). */
    private void appendVersionOwner(StringBuilder sql, DealScope scope, boolean branchOnRow, Filter f,
                                    MapSqlParameterSource params) {
        if (f.nodeType() != null) {
            sql.append(" AND vn.node_type = '").append(f.nodeType().name()).append("'");
        } else if (!f.allTypes()) {
            sql.append(" AND vn.node_type = 'INDIVIDUAL'");
        }
        String pattern = PageRequests.containsPattern(f.q());
        if (pattern != null) {
            sql.append(nameSql(scope, branchOnRow, pattern, "deal_version_node", "vn"));
            params.addValue("q", pattern);
        }
    }

    /**
     * Owners found only in a past verified version of a deal: removed from it, renamed on it or
     * changed type since. Matches name and type only, and needs a real search term. Returns
     * {@code deal_version_node} ids.
     *
     * <p>Each owner once, from the newest version in which they match. Left out while the deal still
     * has a live owner of that type and name who is the same node, or another entered with the same
     * date of birth (removed and added back): the live search already offers that one.
     *
     * <p>Whoever is now on the excluded deal is left out of every deal's versions, whatever name a
     * version has them under. Those gone from it are still offered. A version copy without an
     * identity (its owner was deleted before V81) can only be matched by the node it came from.
     *
     * <p>Scoped on the live deal, because a version is exactly as readable as its deal.
     */
    public IdPage versionPage(DealScope scope, Filter f, int limit, long offset) {
        if (PageRequests.containsPattern(f.q()) == null) return IdPage.empty();
        MapSqlParameterSource params = new MapSqlParameterSource();
        String matching = versionFromWhere(scope, f, params) + NOT_STILL_LIVE_SQL;
        if (f.excludeDealId() != null) {
            matching += NOT_NOW_ON_EXCLUDED_DEAL_SQL;
            params.addValue("excludeDeal", f.excludeDealId());
        }

        long total = jdbc.queryForObject(PageRequests.cappedCountSql(
                " FROM (SELECT DISTINCT vn.source_node_id" + matching + ") past"), params, Long.class);
        boolean exact = total <= PageRequests.COUNT_CAP;
        if (limit <= 0 || total == 0 || (exact && offset >= total)) return new IdPage(List.of(), total, exact);
        params.addValue("limit", limit).addValue("offset", offset);
        // Version copies are only ever appended, so the highest id is the newest version.
        List<Long> ids = jdbc.queryForList("SELECT past.id FROM (SELECT DISTINCT ON (vn.source_node_id)"
                + " vn.source_node_id, vn.id" + matching + " ORDER BY vn.source_node_id, vn.id DESC) past"
                + " ORDER BY past.source_node_id DESC LIMIT :limit OFFSET :offset", params, Long.class);
        return new IdPage(ids, total, exact);
    }

    /**
     * The name search, in whichever shape is cheap for this term. Owner name only: the picker and
     * the registers search for a person, and the deal reference and address arms used to force a
     * join of every owner in the firm to its deal (~220 of 316 ms at 25k deals per firm,
     * perf/reports/2026-10-06-scale-500k.md, "big firms").
     *
     * <ul>
     *   <li><b>Agent</b>: their deals are few, so the name is tested on the scoped rows.</li>
     *   <li><b>A branch</b>, when the rows carry theirs ({@code branchOnRow}, V88): the same. Asking
     *       how common the term is took longer than testing the branch's rows.</li>
     *   <li><b>Everyone else</b>: ask the name's trigram index how common the term is
     *       ({@link SearchProbe}). Rare: the matches through the index, intersected with the
     *       scope, costing the matches. Common: tested on the scope's owners newest first, which
     *       fills the page and the count cap within a few rows.</li>
     * </ul>
     */
    private String nameSql(DealScope scope, boolean branchOnRow, String pattern, String table, String alias) {
        // "|| ''" keeps the name's index out of it. Left to choose, the planner also read every match
        // on the platform from that index (200k for a common name) to test a list of 200.
        String onRow = " AND " + alias + ".display_name || ''" + NAME_MATCH;
        if (scope.creatorId() != null || (scope.branchId() != null && branchOnRow)) return onRow;
        String matches = "FROM " + table + " nn WHERE nn.display_name" + NAME_MATCH;
        return probe.fewerThan(matches, pattern, SearchProbe.CAP)
                ? " AND " + alias + ".id IN (SELECT nn.id " + matches + ")"
                : onRow;
    }
}
