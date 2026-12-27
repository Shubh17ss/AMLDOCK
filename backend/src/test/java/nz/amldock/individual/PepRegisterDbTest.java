package nz.amldock.individual;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.common.web.PageRequests;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.deal.DealStatus;
import nz.amldock.deal.TransactionType;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.deal.version.DealVersionService;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipService;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.pep.PepCheckService;
import nz.amldock.pep.PepCheckStatus;
import nz.amldock.property.dto.PropertyInput;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The PEPs register against the real schema. A failed or manually passed check has to stay on record
 * whatever becomes of the owner, so one the live deal no longer shows is listed from the newest
 * verified version that holds it.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class PepRegisterDbTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Autowired DealService deals;
    @Autowired DealRepository dealRows;
    @Autowired DealVersionService versions;
    @Autowired OwnershipService ownership;
    @Autowired IndividualService individuals;
    @Autowired PepCheckService pep;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockBean FileStorageService storage;
    @MockBean EmailService email;

    final List<Long> firms = new java.util.ArrayList<>();
    Long firm;
    Long branch;
    Long deal;
    NodeDto tom;

    @BeforeEach
    void setUp() {
        firm = newFirm();
        branch = newBranch(firm);
        signInOfficer(firm);
        deal = newDeal();
        tom = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Tom Marsh", Map.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        for (Long f : firms) {
            Map<String, Object> p = Map.of("f", f);
            String dealsOfFirm = "SELECT d.id FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id"
                    + " WHERE b.real_estate_firm_id = :f";
            jdbc.update("UPDATE ownership_node SET trust_deed_document_id = NULL WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM document WHERE deal_id IN (" + dealsOfFirm + ")", p);
            jdbc.update("DELETE FROM ownership_edge WHERE parent_node_id IN"
                    + " (SELECT id FROM ownership_node WHERE real_estate_firm_id = :f)", p);
            jdbc.update("DELETE FROM ownership_node WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM ownership_structure WHERE deal_id IN (" + dealsOfFirm + ")", p);
            List<Long> props = jdbc.queryForList("SELECT property_id FROM deal WHERE id IN (" + dealsOfFirm + ")", p, Long.class);
            List<Long> clients = jdbc.queryForList("SELECT client_id FROM deal WHERE id IN (" + dealsOfFirm + ")", p, Long.class);
            jdbc.update("DELETE FROM deal WHERE id IN (" + dealsOfFirm + ")", p);
            if (!props.isEmpty()) jdbc.update("DELETE FROM property WHERE id IN (:ids)", Map.of("ids", props));
            if (!clients.isEmpty()) jdbc.update("DELETE FROM client WHERE id IN (:ids)", Map.of("ids", clients));
            jdbc.update("DELETE FROM beneficial_owner WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM app_user WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", p);
        }
    }

    @Test
    void aStandingResultIsOneRowOnTheLiveDeal() {
        run(tom, "FAILED");
        verifyAndReopen();

        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.nodeId()).isEqualTo(tom.id());
            assertThat(r.versionNo()).isNull();
            assertThat(r.pep().status()).isEqualTo(PepCheckStatus.FAILED);
        });
    }

    @Test
    void aFailureOnARemovedOwnerStaysListedFromItsVersion() {
        run(tom, "FAILED");
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);

        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.displayName()).isEqualTo("Tom Marsh");
            assertThat(r.versionNo()).isEqualTo(1);
            assertThat(r.pep().status()).isEqualTo(PepCheckStatus.FAILED);
            assertThat(r.pep().matchCount()).isEqualTo(2);
            assertThat(r.pep().completedAt()).isNotNull();
            assertThat(r.dealId()).isEqualTo(dealRows.findById(deal).orElseThrow().getPublicId());
        });
    }

    @Test
    void aManualPassOnARemovedOwnerKeepsWhoAndWhy() {
        pep.override(deal, tom.id(), run(tom, "FAILED"), "Different person");
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);

        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.pep().status()).isEqualTo(PepCheckStatus.OVERRIDDEN);
            assertThat(r.pep().overrideBy()).isEqualTo("Owner copy");
            assertThat(r.pep().overrideNote()).isEqualTo("Different person");
        });
    }

    @Test
    void aFailureALaterCheckPassedStaysListedFromTheVersionThatHasIt() {
        run(tom, "FAILED");
        verifyAndReopen();
        run(tom, "PASSED");
        verifyAndReopen();

        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.versionNo()).isEqualTo(1);
            assertThat(r.pep().status()).isEqualTo(PepCheckStatus.FAILED);
        });
    }

    @Test
    void theNewestVersionWithAFlaggedResultIsTheOneShown() {
        Long failed = run(tom, "FAILED");
        verifyAndReopen();
        pep.override(deal, tom.id(), failed, "Different person");
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);

        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.versionNo()).isEqualTo(2);
            assertThat(r.pep().status()).isEqualTo(PepCheckStatus.OVERRIDDEN);
        });
    }

    @Test
    void anOwnerWhoOnlyEverPassedIsNotListed() {
        run(tom, "PASSED");
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);

        assertThat(register(null)).isEmpty();
    }

    @Test
    void liveAndPastResultsAreSearchedPagedAndExportedAsOneList() throws IOException {
        NodeDto ann = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
        NodeDto jane = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Jane Whitcombe", Map.of()));
        run(tom, "FAILED");
        run(ann, "FAILED");
        run(jane, "FAILED");
        verifyAndReopen();
        ownership.deleteNode(deal, ann.id(), true);

        // Newest owner first, the removed one in her place among the live ones.
        assertThat(register(null)).extracting(IndividualRowDto::displayName)
                .containsExactly("Jane Whitcombe", "Ann Marsh", "Tom Marsh");
        assertThat(register("marsh")).extracting(IndividualRowDto::displayName)
                .containsExactly("Ann Marsh", "Tom Marsh");
        var second = individuals.list(filter(null), PageRequests.of(1, 1));
        assertThat(second.totalElements()).isEqualTo(3);
        assertThat(second.items()).extracting(IndividualRowDto::displayName).containsExactly("Ann Marsh");

        StringBuilder csv = new StringBuilder();
        assertThat(individuals.export(filter(null), csv)).isEqualTo(3);
        List<String> lines = csv.toString().lines().toList();
        assertThat(lines.get(0)).endsWith("Property,Version,Party");
        assertThat(lines.get(2)).startsWith("\"Ann Marsh\"").contains("\"Failed\",\"2\"").endsWith("\"v1\",\"Vendor\"");
        assertThat(lines.get(3)).startsWith("\"Tom Marsh\"").endsWith("\"\",\"Vendor\"");
    }

    @Test
    void aPastResultIsSeenOnlyByThoseWhoCanReadTheDeal() {
        run(tom, "FAILED");
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);
        Long otherBranch = newBranch(firm);

        signInAs(Role.ADMIN, branch);
        assertThat(register(null)).hasSize(1);
        signInAs(Role.ADMIN, otherBranch);
        assertThat(register(null)).isEmpty();
        signInAs(Role.AGENT, branch);
        assertThat(register(null)).isEmpty();

        signInOfficer(newFirm());
        assertThat(register(null)).isEmpty();
    }

    /** Firm-wide reads trust the firm stored on each result, so it has to follow the deal. */
    @Test
    void resultsFollowADealMovedToAnotherFirm() {
        NodeDto ann = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
        run(tom, "FAILED");
        run(ann, "FAILED");
        verifyAndReopen();
        ownership.deleteNode(deal, ann.id(), true);
        Long otherFirm = newFirm();
        Long otherBranch = newBranch(otherFirm);

        jdbc.update("UPDATE deal SET firm_branch_id = :b WHERE id = :d", Map.of("b", otherBranch, "d", deal));
        assertThat(register(null)).isEmpty();
        signInOfficer(otherFirm);
        assertThat(register(null)).hasSize(2);

        // The same when the branch itself changes hands.
        jdbc.update("UPDATE firm_branch SET real_estate_firm_id = :f WHERE id = :b", Map.of("f", firm, "b", otherBranch));
        assertThat(register(null)).isEmpty();
        signInOfficer(firm);
        assertThat(register(null)).hasSize(2);
    }

    /** The app always asks for one branch, and a branch is read off the rows' own column (V88). */
    @Test
    void aBranchListsItsOwnRowsAndADealMovedBetweenBranchesTakesThemAlong() {
        NodeDto ann = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
        run(tom, "FAILED");
        run(ann, "FAILED");
        verifyAndReopen();
        ownership.deleteNode(deal, ann.id(), true);
        Long otherBranch = newBranch(firm);
        assertThat(onBranch(branch)).hasSize(2);
        assertThat(onBranch(otherBranch)).isEmpty();

        jdbc.update("UPDATE deal SET firm_branch_id = :b WHERE id = :d", Map.of("b", otherBranch, "d", deal));
        assertThat(onBranch(branch)).isEmpty();
        assertThat(onBranch(otherBranch)).hasSize(2);
        assertThat(register(null)).hasSize(2);

        // Naming another firm's branch opens nothing.
        signInOfficer(newFirm());
        assertThat(onBranch(otherBranch)).isEmpty();
    }

    /* ---------- helpers ---------- */

    private List<IndividualRowDto> onBranch(Long branchId) {
        return individuals.list(new IndividualQuery.Filter(null, branchId, false, null, null, null, null, true), PageRequests.of(0, 25)).items();
    }

    private IndividualQuery.Filter filter(String q) {
        return new IndividualQuery.Filter(null, null, false, q, null, null, null, true);
    }

    private List<IndividualRowDto> register(String q) {
        return individuals.list(filter(q), PageRequests.of(0, 25)).items();
    }

    /** One settled PEP run for an owner, as the worker leaves it. */
    private Long run(NodeDto owner, String status) {
        return jdbc.queryForObject("INSERT INTO pep_check (deal_id, ownership_node_id, query_name, query_dob,"
                + " query_country, status, trigger_type, match_count, created_at, completed_at)"
                + " VALUES (:d, :n, :name, '1980-01-01', 'NZ', :s, 'AUTO', :m, now(), now()) RETURNING id",
                Map.of("d", deal, "n", owner.id(), "name", owner.displayName(), "s", status,
                        "m", "PASSED".equals(status) ? 0 : 2), Long.class);
    }

    /** Freezes the deal as verifying it does, leaving its owners editable as a reopen would. */
    private void verifyAndReopen() {
        Deal d = dealRows.findById(deal).orElseThrow();
        d.setStatus(DealStatus.VERIFIED);   // detached: the row itself stays in REVIEW
        versions.snapshotIfVerified(d, (UserPrincipal) SecurityContextHolder.getContext()
                .getAuthentication().getPrincipal(), "Verified", DealStatus.REVIEW);
    }

    private void signInAs(Role role, Long branchId) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(-1L, "someone@test.invalid", null, role, firm, branchId, true), null, List.of()));
    }

    private Long newFirm() {
        Long id = jdbc.queryForObject("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "CDD exceptions PEP " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        firms.add(id);
        return id;
    }

    private Long newBranch(Long firmId) {
        return jdbc.queryForObject("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, :n, :p) RETURNING id",
                Map.of("f", firmId, "n", "Branch " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
    }

    private final Map<Long, Long> officerOf = new HashMap<>();

    private Long signInOfficer(Long firmId) {
        String email = "pep-register-" + UUID.randomUUID() + "@test.invalid";
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                + " VALUES (:e, 'Owner copy', 'AML_COMPLIANCE_OFFICER', :f) RETURNING id",
                Map.of("e", email, "f", firmId), Long.class);
        jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                + " VALUES (:u, :f, 'AML_COMPLIANCE_OFFICER', true)", Map.of("u", id, "f", firmId));
        officerOf.put(firmId, id);
        signIn(id, firmId);
        return id;
    }

    private void signIn(Long userId, Long firmId) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(userId, "officer@test.invalid", null, Role.AML_COMPLIANCE_OFFICER, firmId, null, true),
                null, List.of()));
    }

    private Long newDeal() {
        return newDeal(firm);
    }

    /** A deal on the firm's first branch, moved into review so its structure can be written. */
    private Long newDeal(Long firmId) {
        Long branchId = jdbc.queryForObject("SELECT id FROM firm_branch WHERE real_estate_firm_id = :f LIMIT 1",
                Map.of("f", firmId), Long.class);
        Long id = deals.create(new CreateDealRequest(
                branchId, TransactionType.SALE, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                new PropertyInput("12 Queen St", null, null, null, null, null, null, null, null, null, null),
                new ClientInput("Jane Marsh", null, null, null), null, null, null)).getId();
        jdbc.update("UPDATE deal SET status = 'REVIEW' WHERE id = :d", Map.of("d", id));
        return id;
    }

    private static CreateNodeRequest node(NodeType type, String name, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("nodeType", type);
        body.put("displayName", name);
        return JSON.convertValue(body, CreateNodeRequest.class);
    }
}
