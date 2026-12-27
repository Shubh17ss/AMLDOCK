package nz.amldock.individual;

import nz.amldock.common.web.SearchProbe;
import nz.amldock.deal.DealScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Owner search matches the owner's name only, in whichever shape is cheap for the term: a rare name
 * through its index, a common one tested on the scope's rows. Neither needs the deal.
 */
class IndividualQuerySearchTest {

    static final DealScope FIRM = new DealScope(null, 1L, null);
    static final DealScope BRANCH = new DealScope(null, 1L, 10L);
    static final DealScope AGENT = new DealScope(7L, null, null);
    static final DealScope PLATFORM = new DealScope(null, null, null);

    NamedParameterJdbcTemplate jdbc;
    SearchProbe probe;
    IndividualQuery query;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        probe = mock(SearchProbe.class);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        query = new IndividualQuery(jdbc, probe);
    }

    @Test
    void aRareNameIsLookedUpThroughItsIndexWithoutJoiningTheDeal() {
        when(probe.fewerThan(anyString(), anyString(), anyLong())).thenReturn(true);
        assertThat(countSql(FIRM, "Smith Ltd"))
                .contains("n.id IN (SELECT nn.id FROM ownership_node nn WHERE nn.display_name ILIKE")
                .doesNotContain("JOIN deal");
    }

    @Test
    void leavingOutADealDoesNotJoinTheDeal() {
        query.page(FIRM, new IndividualQuery.Filter(null, null, false, null, null, null, null, false, 5L), 25, 0);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        assertThat(sql.getValue()).contains("n.identity_key NOT IN", "xs.deal_id = :excludeDeal").doesNotContain("JOIN deal");
    }

    @Test
    void aCommonNameIsTestedOnTheOwnerRowWithoutJoiningTheDeal() {
        when(probe.fewerThan(anyString(), anyString(), anyLong())).thenReturn(false);
        assertThat(countSql(FIRM, "Smith"))
                .contains("n.display_name || '' ILIKE")
                .doesNotContain("JOIN deal", "n.id IN (SELECT nn.id");
    }

    @Test
    void aBranchIsReadOffTheOwnersOwnColumnAndTestedRowByRow() {
        assertThat(countSql(BRANCH, "Smith")).contains("n.firm_branch_id = (SELECT", "n.display_name || '' ILIKE")
                .doesNotContain("JOIN deal");
        verify(probe, never()).fewerThan(anyString(), anyString(), anyLong());
    }

    /** The branch is only what the caller asked for; the firm is theirs. */
    @Test
    void aBranchAskedForWithinAFirmMustBeOneOfItsOwn() {
        assertThat(countSql(BRANCH, null))
                .contains("sb.id = :scopeBranch AND sb.real_estate_firm_id = :ownerFirm");
    }

    @Test
    void thePlatformIsProbedToo() {
        when(probe.fewerThan(anyString(), anyString(), anyLong())).thenReturn(true);
        assertThat(countSql(PLATFORM, "Smith Ltd")).contains("n.id IN (SELECT nn.id");
    }

    @Test
    void agentsAreNotProbedTheirFewDealsAreTestedRowByRow() {
        assertThat(countSql(AGENT, "Smith")).contains("JOIN deal d ON", "n.display_name || '' ILIKE");
        verify(probe, never()).fewerThan(anyString(), anyString(), anyLong());
    }

    @Test
    void searchNeverReadsTheDealReferenceOrTheAddress() {
        when(probe.fewerThan(anyString(), anyString(), anyLong())).thenReturn(true);
        assertThat(countSql(BRANCH, "217 Queen")).doesNotContain("reference", "property");
    }

    @Test
    void shortTextIsNoSearchSoNoProbe() {
        assertThat(countSql(FIRM, "ab")).doesNotContain("ILIKE", "JOIN deal");
        verify(probe, never()).fewerThan(anyString(), anyString(), anyLong());
    }

    @Test
    void pastVersionsAreScopedOnTheLiveDealAndLeaveOutOwnersStillOnIt() {
        when(probe.fewerThan(anyString(), anyString(), anyLong())).thenReturn(true);
        assertThat(versionCountSql(BRANCH, "Smith Ltd")).contains(
                "FROM deal_version_node vn", "d.firm_branch_id = :scopeBranch",
                "vn.id IN (SELECT nn.id FROM deal_version_node nn WHERE nn.display_name ILIKE",
                "NOT EXISTS (SELECT 1 FROM ownership_node n", "vn.node_type = 'INDIVIDUAL'");
    }

    @Test
    void anAgentsPastVersionsAreTheirOwnDealsOnly() {
        assertThat(versionCountSql(AGENT, "Smith")).contains(":scopeCreator", "vn.display_name || '' ILIKE");
        verify(probe, never()).fewerThan(anyString(), anyString(), anyLong());
    }

    @Test
    void pastVersionsAreNeverListedWithoutASearch() {
        assertThat(query.versionPage(FIRM, new IndividualQuery.Filter(null, null, false, "ab", null, null), 25, 0).total())
                .isZero();
        verify(jdbc, never()).queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class));
    }

    @Test
    void exceptionsReadTheLiveOwnersAndEveryVersionInOneScopedStatement() {
        query.registerPage(BRANCH, new IndividualQuery.Filter(null, null, true, null, null,
                "VERIFIED_WITH_EXCEPTION"), 25, 0);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        String[] halves = sql.getValue().split("UNION ALL");
        assertThat(halves).hasSize(2);
        assertThat(halves[0]).contains("FROM ownership_node n", "n.firm_branch_id = (SELECT",
                "n.verification_status = 'VERIFIED_WITH_EXCEPTION'");
        assertThat(halves[1]).contains("FROM deal_version_node vn", "vn.exception_branch_id = (SELECT",
                "vn.verification_status = 'VERIFIED_WITH_EXCEPTION'");
        assertThat(sql.getValue()).doesNotContain("JOIN deal");
    }

    @Test
    void pepsStartFromTheBranchsOwnFlaggedResultsInBothHalves() {
        assertThat(pepHalves(BRANCH)[0]).contains("FROM pep_check f", "f.firm_branch_id = (SELECT")
                .doesNotContain("JOIN deal");
        assertThat(pepHalves(BRANCH)[1]).contains("FROM deal_version_pep_check pc", "pc.firm_branch_id = (SELECT")
                .doesNotContain("JOIN deal d");
        // A whole firm is its branches.
        assertThat(pepHalves(FIRM)[1]).contains("pc.firm_branch_id IN (SELECT").doesNotContain("JOIN deal d");
        // An agent still has to ask the deal whether it is theirs.
        assertThat(pepHalves(AGENT)[1]).contains(":scopeCreator");
    }

    private String[] pepHalves(DealScope scope) {
        org.mockito.Mockito.clearInvocations(jdbc);
        query.registerPage(scope, new IndividualQuery.Filter(null, null, false, null, null, null, null, true), 25, 0);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        String[] halves = sql.getValue().split("UNION ALL");
        assertThat(halves).hasSize(2);
        return halves;
    }

    private String versionCountSql(DealScope scope, String q) {
        query.versionPage(scope, new IndividualQuery.Filter(null, null, false, q, null, null), 25, 0);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        return sql.getValue();
    }

    private String countSql(DealScope scope, String q) {
        query.page(scope, new IndividualQuery.Filter(null, null, false, q, null, null), 25, 0);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(SqlParameterSource.class), eq(Long.class));
        return sql.getValue();
    }
}
