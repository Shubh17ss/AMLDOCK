package nz.amldock.deal;

import tools.jackson.databind.ObjectMapper;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.common.web.PageRequests;
import nz.amldock.deal.access.DealUserService;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.deal.dto.DealListItemDto;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.individual.IndividualQuery;
import nz.amldock.individual.IndividualService;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipService;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.property.dto.PropertyInput;
import nz.amldock.user.FirmMembership;
import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.MembershipService;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Audit finding 31, against the real schema: an agent moved to another branch of the same firm finds
 * none of the old branch's deals in any list, neither the ones they created nor the ones they were
 * added to. Needs the dev Postgres; seeds its own entity and removes it afterwards.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class DealBranchMoveDbTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired DealService deals;
    @Autowired DealListService dealList;
    @Autowired DealUserService dealUsers;
    @Autowired OwnershipService ownership;
    @Autowired IndividualService individuals;
    @Autowired MembershipService memberships;
    @Autowired FirmMembershipRepository seats;
    @Autowired UserRepository users;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long firm;
    Long oldBranch;
    Long newBranch;
    Long agent;
    Long colleague;

    @BeforeEach
    void setUp() {
        firm = insert("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Branch move " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
        oldBranch = branch("Ponsonby");
        newBranch = branch("Remuera");
        agent = agentIn(oldBranch, "Mover");
        colleague = agentIn(oldBranch, "Stayer");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        Map<String, Object> p = Map.of("f", firm);
        String dealsOfFirm = "SELECT d.id FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id"
                + " WHERE b.real_estate_firm_id = :f";
        List<Long> props = jdbc.queryForList("SELECT property_id FROM deal WHERE id IN (" + dealsOfFirm + ")", p, Long.class);
        List<Long> clients = jdbc.queryForList("SELECT client_id FROM deal WHERE id IN (" + dealsOfFirm + ")", p, Long.class);
        jdbc.update("DELETE FROM ownership_node WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM ownership_structure WHERE deal_id IN (" + dealsOfFirm + ")", p);
        jdbc.update("DELETE FROM deal WHERE id IN (" + dealsOfFirm + ")", p);
        if (!props.isEmpty()) jdbc.update("DELETE FROM property WHERE id IN (:ids)", Map.of("ids", props));
        if (!clients.isEmpty()) jdbc.update("DELETE FROM client WHERE id IN (:ids)", Map.of("ids", clients));
        jdbc.update("DELETE FROM beneficial_owner WHERE real_estate_firm_id = :f", p);
        // A new seat is assigned the platform's training.
        jdbc.update("DELETE FROM training_course_assignee WHERE user_id IN"
                + " (SELECT id FROM app_user WHERE real_estate_firm_id = :f)", p);
        jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM app_user WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", p);
    }

    @Test
    void aMovedAgentsListsLeaveTheOldBranchBehind() {
        signIn(agent, oldBranch);
        String own = dealWithOwner("Own Owner");
        signIn(colleague, oldBranch);
        String shared = dealWithOwner("Shared Owner");
        dealUsers.add(idOf(shared), Set.of(agent));

        signIn(agent, oldBranch);
        assertSees(Set.of(own, shared), Set.of("Own Owner", "Shared Owner"));

        moveTo(newBranch);
        signIn(agent, newBranch);
        assertSees(Set.of(), Set.of());
        // Naming the old branch does not bring it back.
        assertThat(listed(oldBranch)).isEmpty();

        String fresh = dealWithOwner("New Owner");
        assertSees(Set.of(fresh), Set.of("New Owner"));

        moveTo(oldBranch);
        signIn(agent, oldBranch);
        assertSees(Set.of(own, shared), Set.of("Own Owner", "Shared Owner"));
    }

    /* ---------- helpers ---------- */

    private void assertSees(Set<String> dealIds, Set<String> owners) {
        assertThat(listed(null)).containsExactlyInAnyOrderElementsOf(dealIds);
        assertThat(dealList.summary(null, null).total()).isEqualTo(dealIds.size());
        var filter = new IndividualQuery.Filter(null, null, true, null, null, null, null, false, null);
        assertThat(individuals.list(filter, PageRequests.of(0, 50)).items())
                .extracting(r -> r.displayName()).containsExactlyInAnyOrderElementsOf(owners);
    }

    private List<String> listed(Long branchId) {
        return dealList.list(null, firm, branchId, null, null, DealListQuery.Sort.CREATED_AT, PageRequests.of(0, 100))
                .items().stream().map(DealListItemDto::id).toList();
    }

    private String dealWithOwner(String owner) {
        Deal deal = deals.create(new CreateDealRequest(
                null, TransactionType.SALE, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                new PropertyInput("12 Queen St", null, null, null, null, null, null, null, null, null, null),
                new ClientInput("Jane Marsh", null, null, null), null, null, null));
        ownership.createNode(deal.getId(), null, JSON.convertValue(
                Map.of("nodeType", NodeType.INDIVIDUAL, "displayName", owner), CreateNodeRequest.class));
        return deal.getPublicId();
    }

    private Long idOf(String publicId) {
        return jdbc.queryForObject("SELECT id FROM deal WHERE public_id = :p", Map.of("p", publicId), Long.class);
    }

    private void moveTo(Long branchId) {
        FirmMembership seat = seats.findByUserIdOrderByIdAsc(agent).get(0);
        memberships.change(users.findById(agent).orElseThrow(), seat, Role.AGENT, branchId, true);
    }

    private void signIn(Long userId, Long branchId) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(userId, "agent@test.invalid", null, Role.AGENT, firm, branchId, true), null, List.of()));
    }

    private Long branch(String name) {
        return insert("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, :n, :p) RETURNING id",
                Map.of("f", firm, "n", name, "p", FirmPublicIds.newId()));
    }

    private Long agentIn(Long branchId, String name) {
        Long id = insert("INSERT INTO app_user (email, full_name, role, real_estate_firm_id, firm_branch_id)"
                + " VALUES (:e, :n, 'AGENT', :f, :b) RETURNING id",
                Map.of("e", "branch-move-" + UUID.randomUUID() + "@test.invalid", "n", name, "f", firm, "b", branchId));
        jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, firm_branch_id, role, is_active)"
                + " VALUES (:u, :f, :b, 'AGENT', true)", Map.of("u", id, "f", firm, "b", branchId));
        return id;
    }

    private Long insert(String sql, Map<String, ?> params) {
        return jdbc.queryForObject(sql, params, Long.class);
    }
}
