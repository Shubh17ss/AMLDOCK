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
import nz.amldock.ownership.dto.UpdateNodeRequest;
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
 * The Beneficial Owners register against the real schema: everyone on a deal now, and everyone since
 * removed whom a verified version still has. The removed ones are marked by triggers (V86).
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class BeneficialOwnersRegisterDbTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Autowired DealService deals;
    @Autowired DealRepository dealRows;
    @Autowired DealVersionService versions;
    @Autowired OwnershipService ownership;
    @Autowired IndividualService individuals;
    @Autowired IndividualQuery query;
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
    void aRemovedOwnerStaysListedFromTheNewestVersionThatHasThem() {
        verifyAndReopen();
        ownership.updateNode(deal, tom.id(), JSON.convertValue(Map.of("displayName", "Thomas Marsh",
                "person", Map.of("fullName", "Thomas Marsh", "countryOfResidence", "AU")), UpdateNodeRequest.class));
        verifyAndReopen();
        // Still on the deal: one row, under the current name.
        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.displayName()).isEqualTo("Thomas Marsh");
            assertThat(r.versionNo()).isNull();
        });

        ownership.deleteNode(deal, tom.id(), true);
        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.displayName()).isEqualTo("Thomas Marsh");
            assertThat(r.countryOfResidence()).isEqualTo("AU");
            assertThat(r.versionNo()).isEqualTo(2);
            assertThat(r.dealId()).isEqualTo(dealRows.findById(deal).orElseThrow().getPublicId());
        });
    }

    @Test
    void anOwnerRemovedBeforeAnyVersionIsNotListed() {
        ownership.deleteNode(deal, tom.id(), true);
        verifyAndReopen();

        assertThat(register(null)).isEmpty();
    }

    @Test
    void anOwnerAddedBackIsOneRowHoweverOftenTheyLeave() {
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);
        Long back = ownership.copyPastOwner(deal, null, register(null).get(0).versionNodeId()).node().id();

        assertThat(register(null)).singleElement().satisfies(r -> {
            assertThat(r.nodeId()).isEqualTo(back);
            assertThat(r.versionNo()).isNull();
        });

        // Gone again without a verification in between: the first version is still the one that has them.
        ownership.deleteNode(deal, back, true);
        assertThat(register(null)).singleElement().satisfies(r -> assertThat(r.versionNo()).isEqualTo(1));

        Long again = ownership.copyPastOwner(deal, null, register(null).get(0).versionNodeId()).node().id();
        verifyAndReopen();
        ownership.deleteNode(deal, again, true);
        assertThat(register(null)).singleElement().satisfies(r -> assertThat(r.versionNo()).isEqualTo(2));
    }

    @Test
    void everyKindOfOwnerIsKept() {
        NodeDto trust = ownership.createNode(deal, null, node(NodeType.TRUST, "Marsh Family Trust", Map.of()));
        verifyAndReopen();
        ownership.deleteNode(deal, trust.id(), true);
        ownership.deleteNode(deal, tom.id(), true);

        assertThat(register(null)).extracting(IndividualRowDto::nodeType)
                .containsExactly(NodeType.TRUST, NodeType.INDIVIDUAL);
    }

    @Test
    void currentAndRemovedOwnersAreSearchedPagedAndExportedAsOneList() throws IOException {
        NodeDto ann = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
        ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Jane Whitcombe", Map.of()));
        verifyAndReopen();
        ownership.deleteNode(deal, ann.id(), true);

        // Newest owner first, the removed one in her place among the current ones.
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
        assertThat(lines.get(2)).startsWith("\"Ann Marsh\"").endsWith("\"v1\",\"Vendor\"");
        assertThat(lines.get(3)).startsWith("\"Tom Marsh\"").endsWith("\"\",\"Vendor\"");
    }

    /** The export reads on from the last owner of each chunk, across both halves. */
    @Test
    void readingOnFromTheLastOwnerMissesNobodyAndRepeatsNobody() {
        List<Long> all = new java.util.ArrayList<>(List.of(tom.id()));
        for (int i = 0; i < 4; i++) {
            all.add(0, ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Owner " + i, Map.of())).id());
        }
        verifyAndReopen();
        ownership.deleteNode(deal, all.get(1), true);
        ownership.deleteNode(deal, all.get(3), true);

        var scope = new nz.amldock.deal.DealScope(null, firm, null);
        List<Long> read = new java.util.ArrayList<>();
        Long last = null;
        while (true) {
            var chunk = query.registerAfter(scope, filter(null), 2, last);
            chunk.forEach(r -> read.add(r.nodeId()));
            if (chunk.size() < 2) break;
            last = chunk.get(1).nodeId();
        }
        assertThat(read).isEqualTo(all);
    }

    /** Two rows for one owner on a deal, as adding a company they are also behind makes. */
    @Test
    void anOwnerStillOnTheDealInAnotherPlaceIsNotRemoved() {
        NodeDto twin = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Tom Marsh", Map.of()));
        jdbc.update("UPDATE ownership_node SET identity_key = (SELECT identity_key FROM ownership_node WHERE id = :a)"
                + " WHERE id = :b", Map.of("a", tom.id(), "b", twin.id()));
        verifyAndReopen();

        ownership.deleteNode(deal, tom.id(), true);
        assertThat(register(null)).extracting(IndividualRowDto::nodeId).containsExactly(twin.id());
        ownership.deleteNode(deal, twin.id(), true);
        assertThat(register(null)).singleElement().satisfies(r -> assertThat(r.versionNo()).isEqualTo(1));
    }

    /* ---------- Overseas Residents, which reads the same marks ---------- */

    @Test
    void aRemovedOverseasOwnerStaysOnTheOverseasRegister() throws IOException {
        livesIn(tom, "AU");
        NodeDto local = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
        livesIn(local, "NZ");
        NodeDto unasked = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Jane Whitcombe", Map.of()));
        NodeDto trust = ownership.createNode(deal, null, node(NodeType.TRUST, "Marsh Family Trust",
                Map.of("jurisdictionCountry", "GB")));
        verifyAndReopen();
        for (NodeDto n : List.of(tom, local, unasked, trust)) ownership.deleteNode(deal, n.id(), true);

        assertThat(overseas()).extracting(IndividualRowDto::displayName)
                .containsExactly("Marsh Family Trust", "Tom Marsh");
        assertThat(overseas()).extracting(IndividualRowDto::countryOfResidence).containsExactly("GB", "AU");
        assertThat(overseas()).extracting(IndividualRowDto::versionNo).containsOnly(1);

        StringBuilder csv = new StringBuilder();
        assertThat(individuals.export(overseasFilter(), csv)).isEqualTo(2);
        assertThat(csv.toString().lines().toList().get(1)).endsWith("\"v1\",\"Vendor\"");

        // What is still to be asked counts the current owners only.
        assertThat(individuals.list(new IndividualQuery.Filter(null, null, false, null,
                IndividualQuery.Residence.UNANSWERED, null), PageRequests.of(0, 25)).items()).isEmpty();
    }

    @Test
    void aRemovedOwnerIsJudgedByWhatTheVersionRecorded() {
        livesIn(tom, "AU");
        verifyAndReopen();
        livesIn(tom, "NZ");
        assertThat(overseas()).isEmpty();   // still on the deal, and no longer overseas

        ownership.deleteNode(deal, tom.id(), true);
        assertThat(overseas()).singleElement().satisfies(r -> assertThat(r.countryOfResidence()).isEqualTo("AU"));
    }

    @Test
    void whoIsOverseasFollowsTheReportingEntitysCountry() {
        livesIn(tom, "AU");
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);

        jdbc.update("UPDATE real_estate_firm SET country = 'AU' WHERE id = :f", Map.of("f", firm));
        assertThat(overseas()).isEmpty();
        jdbc.update("UPDATE real_estate_firm SET country = 'NZ' WHERE id = :f", Map.of("f", firm));
        assertThat(overseas()).hasSize(1);
    }

    @Test
    void aRemovedOwnerIsSeenOnlyByThoseWhoCanReadTheDeal() {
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

    /** Firm-wide reads trust the firm stored on the marked copy, so it has to follow the deal. */
    @Test
    void removedOwnersFollowADealMovedToAnotherFirm() {
        verifyAndReopen();
        ownership.deleteNode(deal, tom.id(), true);
        Long otherFirm = newFirm();
        Long otherBranch = newBranch(otherFirm);

        jdbc.update("UPDATE deal SET firm_branch_id = :b WHERE id = :d", Map.of("b", otherBranch, "d", deal));
        assertThat(register(null)).isEmpty();
        signInOfficer(otherFirm);
        assertThat(register(null)).hasSize(1);

        // The same when the branch itself changes hands.
        jdbc.update("UPDATE firm_branch SET real_estate_firm_id = :f WHERE id = :b", Map.of("f", firm, "b", otherBranch));
        assertThat(register(null)).isEmpty();
        signInOfficer(firm);
        assertThat(register(null)).hasSize(1);
    }

    /** The app always asks for one branch, and a branch is read off the rows' own column (V88). */
    @Test
    void aBranchListsItsOwnRowsAndADealMovedBetweenBranchesTakesThemAlong() {
        NodeDto ann = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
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

    @Test
    void overseasOwnersAreReadByBranchAndJudgedByTheFirmTheBranchIsWith() {
        NodeDto ann = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Ann Marsh", Map.of()));
        livesIn(tom, "AU");
        livesIn(ann, "AU");
        verifyAndReopen();
        ownership.deleteNode(deal, ann.id(), true);
        Long otherBranch = newBranch(firm);
        assertThat(overseasOn(branch)).hasSize(2);
        assertThat(overseasOn(otherBranch)).isEmpty();

        jdbc.update("UPDATE deal SET firm_branch_id = :b WHERE id = :d", Map.of("b", otherBranch, "d", deal));
        assertThat(overseasOn(branch)).isEmpty();
        assertThat(overseasOn(otherBranch)).hasSize(2);

        // To an Australian firm, someone in Australia is not overseas.
        Long australian = newFirm();
        jdbc.update("UPDATE real_estate_firm SET country = 'AU' WHERE id = :f", Map.of("f", australian));
        jdbc.update("UPDATE firm_branch SET real_estate_firm_id = :f WHERE id = :b", Map.of("f", australian, "b", otherBranch));
        signInOfficer(australian);
        List<IndividualRowDto> all = onBranch(otherBranch);
        List<IndividualRowDto> overseas = overseasOn(otherBranch);
        // Back to its own firm before anything can fail: the clean-up goes firm by firm.
        jdbc.update("UPDATE firm_branch SET real_estate_firm_id = :f WHERE id = :b", Map.of("f", firm, "b", otherBranch));
        assertThat(all).hasSize(2);
        assertThat(overseas).isEmpty();
    }

    /* ---------- helpers ---------- */

    private List<IndividualRowDto> onBranch(Long branchId) {
        return individuals.list(new IndividualQuery.Filter(null, branchId, true, null, null, null), PageRequests.of(0, 25)).items();
    }

    private List<IndividualRowDto> overseasOn(Long branchId) {
        return individuals.list(new IndividualQuery.Filter(null, branchId, true, null,
                IndividualQuery.Residence.OVERSEAS, null), PageRequests.of(0, 25)).items();
    }

    private IndividualQuery.Filter filter(String q) {
        return new IndividualQuery.Filter(null, null, true, q, null, null);
    }

    private static IndividualQuery.Filter overseasFilter() {
        return new IndividualQuery.Filter(null, null, true, null, IndividualQuery.Residence.OVERSEAS, null);
    }

    private List<IndividualRowDto> overseas() {
        return individuals.list(overseasFilter(), PageRequests.of(0, 25)).items();
    }

    private void livesIn(NodeDto owner, String country) {
        ownership.updateNode(deal, owner.id(), JSON.convertValue(Map.of("displayName", owner.displayName(),
                "person", Map.of("fullName", owner.displayName(), "countryOfResidence", country)), UpdateNodeRequest.class));
    }

    private List<IndividualRowDto> register(String q) {
        return individuals.list(filter(q), PageRequests.of(0, 25)).items();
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
                Map.of("n", "CDD exceptions owners " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        firms.add(id);
        return id;
    }

    private Long newBranch(Long firmId) {
        return jdbc.queryForObject("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, :n, :p) RETURNING id",
                Map.of("f", firmId, "n", "Branch " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
    }

    private final Map<Long, Long> officerOf = new HashMap<>();

    private Long signInOfficer(Long firmId) {
        String email = "owners-register-" + UUID.randomUUID() + "@test.invalid";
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
