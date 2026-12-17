package nz.amldock.pep;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.deal.DealService;
import nz.amldock.deal.TransactionType;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipService;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.ownership.dto.UpdateNodeRequest;
import nz.amldock.pep.dto.PepViewDto;
import nz.amldock.property.dto.PropertyInput;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PEP screening end to end against the real schema and a stub OpenSanctions: saving an owner queues
 * a run, the dispatcher claims it (FOR UPDATE SKIP LOCKED), the answer is classified and cached
 * (the jsonb upsert), and the same person on another deal is answered from the cache without a
 * second call.
 *
 * <p>The dispatcher's own schedule is pushed an hour out so the test drives {@code pump()} itself.
 */
@SpringBootTest(properties = {
        "JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "amldock.pep.enabled=true",
        "amldock.pep.api-key=test-key",
        "amldock.pep.initial-delay-ms=3600000",
})
@ActiveProfiles("dev")
class PepCheckDbTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final HttpServer STUB;
    private static final AtomicInteger MATCH_CALLS = new AtomicInteger();
    private static final AtomicInteger ENTITY_CALLS = new AtomicInteger();
    /** Names the stub reports as a strong match; everyone else comes back clean. */
    private static final String FLAGGED = "Pepper Exposed";

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        STUB.createContext("/match/default", exchange -> {
            MATCH_CALLS.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String results = body.contains(FLAGGED)
                    ? "[{\"id\":\"Q-PEP-1\",\"caption\":\"Pepper Exposed\",\"schema\":\"Person\",\"score\":0.95,"
                      + "\"match\":true,\"datasets\":[\"peps\"],\"explanations\":{\"name_match\":"
                      + "{\"score\":0.95,\"query\":\"Pepper Exposed\",\"candidate\":\"EXPOSED, Pepper\",\"detail\":\"Names agree\"}},"
                      + "\"properties\":{\"topics\":[\"role.pep\"],\"position\":[\"Minister\"]}}]"
                    : "[]";
            byte[] out = ("{\"responses\":{\"q\":{\"status\":200,\"results\":" + results + "}}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        STUB.createContext("/entities/", exchange -> {
            ENTITY_CALLS.incrementAndGet();
            reply(exchange, "{\"id\":\"Q-PEP-1\",\"caption\":\"Pepper Exposed\",\"schema\":\"Person\","
                    + "\"datasets\":[\"nz_parliament\"],\"properties\":{\"positionOccupancies\":[{\"schema\":\"Occupancy\","
                    + "\"properties\":{\"startDate\":[\"2023-11-27\"],\"post\":[{\"schema\":\"Position\","
                    + "\"properties\":{\"name\":[\"Minister of Finance\"]}}]}}]}}");
        });
        STUB.createContext("/statements", exchange -> reply(exchange,
                "{\"results\":[{\"prop\":\"position\",\"value\":\"Minister of Finance\",\"dataset\":\"nz_parliament\"}]}"));
        STUB.createContext("/catalog", exchange -> reply(exchange,
                "{\"datasets\":[{\"name\":\"nz_parliament\",\"title\":\"NZ Parliament Members\"}]}"));
        STUB.start();
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, out.length);
        exchange.getResponseBody().write(out);
        exchange.close();
    }

    @DynamicPropertySource
    static void stubUrl(DynamicPropertyRegistry registry) {
        registry.add("amldock.pep.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @Autowired DealService deals;
    @Autowired OwnershipService ownership;
    @Autowired PepCheckService pep;
    @Autowired PepCheckDispatcher dispatcher;
    @Autowired PepSettings settings;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockBean FileStorageService storage;
    @MockBean EmailService email;

    final List<Long> firms = new ArrayList<>();
    final List<String> cacheKeys = new ArrayList<>();
    Long firm;
    String suffix;

    @BeforeEach
    void setUp() {
        firm = newFirm();
        newBranch(firm);
        signInOfficer(firm);
        // Unique per run, so a cache row left by an earlier run cannot answer for this one.
        suffix = UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (!cacheKeys.isEmpty()) {
            jdbc.update("DELETE FROM pep_query_cache WHERE query_key IN (:k)", Map.of("k", cacheKeys));
        }
        for (Long f : firms) {
            Map<String, Object> p = Map.of("f", f);
            String dealsOfFirm = "SELECT d.id FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id"
                    + " WHERE b.real_estate_firm_id = :f";
            jdbc.update("DELETE FROM pep_check WHERE deal_id IN (" + dealsOfFirm + ")", p);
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
    void aCompleteIndividualIsScreenedAndAMatchFailsTheCheck() {
        Long deal = newDeal();
        NodeDto n = individual(deal, FLAGGED + " " + suffix, "1975-03-02", "NZ");

        assertThat(pep.view(deal, n.id()).latest().status()).isEqualTo(PepCheckStatus.PENDING);

        dispatcher.pump();

        PepViewDto view = pep.view(deal, n.id());
        assertThat(view.latest().status()).isEqualTo(PepCheckStatus.FAILED);
        assertThat(view.latest().matchCount()).isEqualTo(1);
        assertThat(view.latest().matches().get(0).path("id").asText()).isEqualTo("Q-PEP-1");
        assertThat(view.latest().cacheHit()).isFalse();
        assertThat(view.latest().requestedBy()).isEqualTo("Pep test");

        // The matcher's explanation is kept with the run, for the record, though not shown.
        var nameMatch = view.latest().matches().get(0).path("explanations").path("name_match");
        assertThat(nameMatch.path("candidate").asText()).isEqualTo("EXPOSED, Pepper");

        // The full record: the office held, titled by its source, then served from the cache.
        jdbc.update("DELETE FROM pep_entity_cache WHERE entity_id = 'Q-PEP-1'", Map.of());
        int entityCallsBefore = ENTITY_CALLS.get();
        var dossier = pep.entity(deal, n.id(), "Q-PEP-1");
        assertThat(dossier.positions()).singleElement().satisfies(p -> {
            assertThat(p.title()).isEqualTo("Minister of Finance");
            assertThat(p.current()).isTrue();
        });
        assertThat(dossier.sources()).extracting(d -> d.title()).containsExactly("NZ Parliament Members");
        assertThat(dossier.summary()).contains("Currently Minister of Finance, since 27 Nov 2023.",
                "Source: NZ Parliament Members.");
        pep.entity(deal, n.id(), "Q-PEP-1");
        assertThat(ENTITY_CALLS.get()).isEqualTo(entityCallsBefore + 1);
        jdbc.update("DELETE FROM pep_entity_cache WHERE entity_id = 'Q-PEP-1'", Map.of());

        PepViewDto overridden = pep.override(deal, n.id(), view.latest().id(), "Different person, DOB differs");
        assertThat(overridden.latest().status()).isEqualTo(PepCheckStatus.OVERRIDDEN);
        assertThat(overridden.latest().overrideBy()).isEqualTo("Pep test");
    }

    @Test
    void theSamePersonOnAnotherDealIsAnsweredFromTheCache() {
        String name = "Clean Person " + suffix;
        Long first = newDeal();
        individual(first, name, "1980-01-01", "NZ");
        dispatcher.pump();
        int callsAfterFirst = MATCH_CALLS.get();

        Long second = newDeal();
        NodeDto again = individual(second, name, "1980-01-01", "NZ");
        dispatcher.pump();

        PepViewDto view = pep.view(second, again.id());
        assertThat(view.latest().status()).isEqualTo(PepCheckStatus.PASSED);
        assertThat(view.latest().cacheHit()).isTrue();
        assertThat(MATCH_CALLS.get()).isEqualTo(callsAfterFirst);
    }

    @Test
    void onlyAChangeToTheScreenedDetailsQueuesAnotherRun() {
        Long deal = newDeal();
        NodeDto n = individual(deal, "Someone " + suffix, "1990-05-05", "NZ");
        dispatcher.pump();

        // Occupation is not one of the three, so nothing new is asked.
        ownership.updateNode(deal, n.id(), update(Map.of("person", Map.of("occupation", "Builder"))));
        assertThat(pep.view(deal, n.id()).history()).hasSize(1);

        ownership.updateNode(deal, n.id(), update(Map.of("person", Map.of("countryOfResidence", "AU"))));
        cacheKeys.add(new PepSubject("Someone " + suffix, java.time.LocalDate.parse("1990-05-05"), "AU").cacheKey(settings));
        PepViewDto view = pep.view(deal, n.id());
        assertThat(view.history()).hasSize(2);
        assertThat(view.latest().status()).isEqualTo(PepCheckStatus.PENDING);
        assertThat(view.latest().queryCountry()).isEqualTo("AU");
    }

    @Test
    void anIndividualMissingADetailIsNotScreened() {
        Long deal = newDeal();
        NodeDto n = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "No Country " + suffix,
                Map.of("dateOfBirth", "1970-01-01")));

        PepViewDto view = pep.view(deal, n.id());
        assertThat(view.latest()).isNull();
        assertThat(view.missingFields()).containsExactly("countryOfResidence");
    }

    /* ---------- fixtures ---------- */

    private NodeDto individual(Long deal, String name, String dob, String country) {
        cacheKeys.add(new PepSubject(name, java.time.LocalDate.parse(dob), country).cacheKey(settings));
        return ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, name,
                Map.of("dateOfBirth", dob, "person", Map.of("countryOfResidence", country))));
    }

    private static UpdateNodeRequest update(Map<String, Object> body) {
        return JSON.convertValue(body, UpdateNodeRequest.class);
    }

    private static CreateNodeRequest node(NodeType type, String name, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("nodeType", type);
        body.put("displayName", name);
        return JSON.convertValue(body, CreateNodeRequest.class);
    }

    private Long newFirm() {
        Long id = jdbc.queryForObject("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Pep test " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        firms.add(id);
        return id;
    }

    private void newBranch(Long firmId) {
        jdbc.update("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, 'Ponsonby', :p)",
                Map.of("f", firmId, "p", FirmPublicIds.newId()));
    }

    private void signInOfficer(Long firmId) {
        String emailAddress = "pep-" + UUID.randomUUID() + "@test.invalid";
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                + " VALUES (:e, 'Pep test', 'AML_COMPLIANCE_OFFICER', :f) RETURNING id",
                Map.of("e", emailAddress, "f", firmId), Long.class);
        jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                + " VALUES (:u, :f, 'AML_COMPLIANCE_OFFICER', true)", Map.of("u", id, "f", firmId));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(id, emailAddress, null, Role.AML_COMPLIANCE_OFFICER, firmId, null, true),
                null, List.of()));
    }

    /** A deal moved into review so its structure can be written. */
    private Long newDeal() {
        Long branchId = jdbc.queryForObject("SELECT id FROM firm_branch WHERE real_estate_firm_id = :f LIMIT 1",
                Map.of("f", firm), Long.class);
        Long id = deals.create(new CreateDealRequest(
                branchId, TransactionType.SALE, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                new PropertyInput("12 Queen St", null, null, null, null, null, null, null, null, null, null),
                new ClientInput("Pep Client", null, null, null), null, null, null)).getId();
        jdbc.update("UPDATE deal SET status = 'REVIEW' WHERE id = :d", Map.of("d", id));
        return id;
    }
}
