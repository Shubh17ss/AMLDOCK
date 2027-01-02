package nz.amldock.eiv;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.deal.TransactionType;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.deal.version.DealVersionService;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.eiv.dto.EivCheckDto;
import nz.amldock.eiv.dto.EivViewDto;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.eiv.dto.EmailEivLinkRequest;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipService;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.property.dto.PropertyInput;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A link's whole life against a real database and a stand-in EIV service.
 *
 * <p>The dispatcher's own schedule is pushed an hour out so the test drives {@code pump()} itself.
 */
@SpringBootTest(properties = {
        "JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "amldock.eiv.enabled=true",
        "amldock.eiv.api-key=" + EivCheckDbTest.KEY,
        "amldock.eiv.links-per-day=4",
        "amldock.eiv.initial-delay-ms=3600000",
})
@ActiveProfiles("dev")
class EivCheckDbTest {

    static final String KEY = "test-key-0123456789-0123456789-0123";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpServer STUB;

    /** What the stand-in says about each check. A deleted check is gone from here. */
    private static final Map<String, String> REMOTE = new ConcurrentHashMap<>();
    private static volatile String lastReportRequest;
    private static volatile String lastCreateRequest;
    private static volatile int failWith;

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        STUB.createContext("/v1/checks", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String[] path = exchange.getRequestURI().getPath().split("/");
            String id = path.length > 3 ? path[3] : null;
            if (!KEY.equals(exchange.getRequestHeaders().getFirst("X-Api-Key"))) {
                reply(exchange, 401, "application/json", "{}");
            } else if (failWith != 0) {
                reply(exchange, failWith, "text/html", "<h1>Bad gateway</h1>");
            } else if (id == null) {
                lastCreateRequest = body;
                String created = UUID.randomUUID().toString();
                REMOTE.put(created, "{\"status\":\"CREATED\",\"outcome\":null,\"reasons\":[],\"liveness\":null}");
                reply(exchange, 201, "application/json", "{\"id\":\"" + created + "\",\"capture_url\":\"https://eiv.test/#"
                        + created + "\",\"expires_at\":\"" + Instant.now().plusSeconds(3600) + "\"}");
            } else if (!REMOTE.containsKey(id)) {
                reply(exchange, 404, "application/json", "");
            } else if (path.length > 4) {
                lastReportRequest = body;
                reply(exchange, 200, "application/pdf", "%PDF-1.7 report");
            } else if (exchange.getRequestMethod().equals("DELETE")) {
                REMOTE.remove(id);
                reply(exchange, 204, null, "");
            } else {
                reply(exchange, 200, "application/json", REMOTE.get(id));
            }
        });
        STUB.start();
    }

    private static void reply(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        if (type != null) exchange.getResponseHeaders().add("Content-Type", type);
        exchange.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
        if (out.length > 0) exchange.getResponseBody().write(out);
        exchange.close();
    }

    @DynamicPropertySource
    static void stubUrl(DynamicPropertyRegistry registry) {
        registry.add("amldock.eiv.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    @Autowired DealService deals;
    @Autowired OwnershipService ownership;
    @Autowired EivCheckService eiv;
    @Autowired EivCheckController controller;
    @Autowired EivCheckDispatcher dispatcher;
    @Autowired EivCheckWorker worker;
    @Autowired DealRepository dealRows;
    @Autowired DealVersionService versions;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long firm;
    Long deal;
    Long owner;

    @BeforeEach
    void setUp() {
        REMOTE.clear();
        failWith = 0;
        reset(storage, email);
        mailWorks(true);
        firm = newFirm();
        signIn(firm, Role.AML_COMPLIANCE_OFFICER);
        deal = newDeal();
        owner = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Jane Tāne",
                Map.of("dateOfBirth", "1990-05-01"))).id();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        jdbc.getJdbcTemplate().queryForList("SELECT id FROM real_estate_firm WHERE name LIKE 'Eiv test %'", Long.class)
                .forEach(this::deleteFirm);
    }

    // --- Making a link ---

    @Test
    void aLinkIsStoredAndShownWithoutTellingEivWhoItIsFor() {
        EivCheckDto check = eiv.createLink(deal, owner).latest();
        assertThat(check.status()).isEqualTo(EivCheckStatus.PENDING);
        assertThat(check.linkUrl()).startsWith("https://eiv.test/#");
        assertThat(check.linkExpiresAt()).isAfter(Instant.now().plusSeconds(3500));
        assertThat(check.subjectName()).isEqualTo("Jane Tāne");
        assertThat(check.requestedBy()).isEqualTo("Eiv test");
        assertThat(check.idVerification()).isEqualTo("PENDING");
        assertThat(lastCreateRequest).contains("amldock-" + deal + "-" + owner).doesNotContain("Jane");
        assertThat(audits()).containsExactly("EIV_LINK_CREATED");
    }

    @Test
    void aNewLinkCancelsTheOldOneInBothPlaces() {
        String first = remoteId(eiv.createLink(deal, owner));
        EivViewDto view = eiv.createLink(deal, owner);
        assertThat(view.history()).extracting(EivCheckDto::status)
                .containsExactly(EivCheckStatus.PENDING, EivCheckStatus.CANCELLED);
        assertThat(view.history().get(1).linkUrl()).isNull();
        dispatcher.pump();
        assertThat(REMOTE).doesNotContainKey(first).containsKey(remoteId(view));
        assertThat(audits()).containsExactly("EIV_LINK_CREATED", "EIV_CHECK_CANCELLED", "EIV_LINK_CREATED");
    }

    @Test
    void onlyIndividualsOnAnOpenDealByThoseWhoMayEditIt() {
        Long company = ownership.createNode(deal, null, node(NodeType.PRIVATE_COMPANY, "Holdings", Map.of())).id();
        assertThatThrownBy(() -> eiv.createLink(deal, company)).hasMessageContaining("needs an individual");
        assertThat(eiv.view(deal, company).canCreateLink()).isFalse();

        Long otherDeal = newDeal();
        assertThatThrownBy(() -> eiv.createLink(otherDeal, owner)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> eiv.view(otherDeal, owner)).isInstanceOf(BadRequestException.class);

        eiv.createLink(deal, owner);
        setStatus("VERIFIED");
        assertThatThrownBy(() -> eiv.createLink(deal, owner)).hasMessageContaining("cannot be edited");
        assertThat(eiv.view(deal, owner).latest().linkUrl()).isNull();
        setStatus("REVIEW");

        // Another firm sees nothing.
        signIn(newFirm(), Role.AML_COMPLIANCE_OFFICER);
        assertThatThrownBy(() -> eiv.view(deal, owner)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> eiv.createLink(deal, owner)).isInstanceOf(ForbiddenException.class);

        // Someone who reads every firm sees the check, but never the link.
        signIn(null, Role.ROOT);
        assertThat(eiv.view(deal, owner).latest().linkUrl()).isNull();
        assertThat(eiv.view(deal, owner).canCreateLink()).isFalse();
        assertThatThrownBy(() -> controller.createLink(deal, owner)).isInstanceOf(AccessDeniedException.class);
        assertThat(REMOTE).hasSize(1);
    }

    @Test
    void linksAreLimitedPerDay() {
        for (int i = 0; i < 4; i++) eiv.createLink(deal, owner);
        assertThatThrownBy(() -> eiv.createLink(deal, owner)).isInstanceOf(ApiException.class)
                .hasMessageContaining("4 identity check links today");
    }

    @Test
    void anOutageLeavesTheEarlierLinkWorking() {
        String link = eiv.createLink(deal, owner).latest().linkUrl();
        failWith = 502;
        assertThatThrownBy(() -> eiv.createLink(deal, owner)).hasMessageContaining("Could not create the link");
        assertThat(eiv.view(deal, owner).latest().linkUrl()).isEqualTo(link);
    }

    // --- Emailing the link ---

    @Test
    void aLinkIsEmailedOnceAndTheAddressSavedOnThePerson() {
        jdbc.update("UPDATE ownership_node SET property_percentage = 40, verification_status = 'VERIFIED',"
                + " verified_at = now() WHERE id = :n", Map.of("n", owner));
        EivCheckDto made = eiv.createLink(deal, owner).latest();
        assertThat(made.emailedAt()).isNull();

        EivCheckDto sent = eiv.emailLink(deal, owner, made.id(), "jane@test.invalid").latest();
        assertThat(sent.emailedTo()).isEqualTo("jane@test.invalid");
        assertThat(sent.emailedAt()).isNotNull();
        assertThat(sent.linkUrl()).isEqualTo(made.linkUrl());

        ArgumentCaptor<EmailMessage> message = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email).send(message.capture());
        assertThat(message.getValue().to()).isEqualTo("jane@test.invalid");
        assertThat(message.getValue().textBody()).contains("Jane Tāne", "Eiv test", "12 Queen St", made.linkUrl());

        assertThat(personEmail()).isEqualTo("jane@test.invalid");
        // As an edit on the Details form would: the verification never saw this address.
        assertThat(ownerRow()).containsEntry("verification_status", "NOT_STARTED");
        assertThat((java.math.BigDecimal) ownerRow().get("property_percentage")).isEqualByComparingTo("40");
        assertThat(audits()).containsExactly("EIV_LINK_CREATED", "EIV_LINK_EMAILED");
        assertThat(jdbc.queryForList("SELECT summary FROM audit_log WHERE entity_type = 'OwnershipNode' AND entity_id = :n",
                Map.of("n", owner), String.class)).noneMatch(line -> line.contains("eiv.test"));

        assertThatThrownBy(() -> eiv.emailLink(deal, owner, made.id(), "other@test.invalid"))
                .hasMessageContaining("already been emailed to jane@test.invalid");
        verify(email, times(1)).send(any());

        // A new link can go out again, and an address already on record leaves the verification alone.
        jdbc.update("UPDATE ownership_node SET verification_status = 'VERIFIED' WHERE id = :n", Map.of("n", owner));
        EivCheckDto next = eiv.createLink(deal, owner).latest();
        assertThat(next.emailedAt()).isNull();
        eiv.emailLink(deal, owner, next.id(), "jane@test.invalid");
        verify(email, times(2)).send(any());
        assertThat(ownerRow()).containsEntry("verification_status", "VERIFIED");
    }

    @Test
    void twoPeopleSendingAtOnceSendOneEmail() {
        Long id = eiv.createLink(deal, owner).latest().id();
        var signedIn = SecurityContextHolder.getContext().getAuthentication();
        AtomicInteger refused = new AtomicInteger();
        Runnable send = () -> {
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(signedIn);
            SecurityContextHolder.setContext(context);
            try {
                eiv.emailLink(deal, owner, id, "jane@test.invalid");
            } catch (ApiException e) {
                refused.incrementAndGet();
            }
        };
        Thread one = Thread.ofPlatform().start(send);
        Thread two = Thread.ofPlatform().start(send);
        join(one);
        join(two);
        assertThat(refused).hasValue(1);
        verify(email, times(1)).send(any());
    }

    @Test
    void anEmailThatCouldNotBeSentCanBeTriedAgain() {
        Long id = eiv.createLink(deal, owner).latest().id();
        mailWorks(false);
        assertThatThrownBy(() -> eiv.emailLink(deal, owner, id, "jane@test.invalid"))
                .hasMessageContaining("Could not send the email");
        assertThat(eiv.view(deal, owner).latest().emailedAt()).isNull();
        when(email.send(any())).thenThrow(new IllegalStateException("queue full"));
        assertThatThrownBy(() -> eiv.emailLink(deal, owner, id, "jane@test.invalid"))
                .hasMessageContaining("Could not send the email");
        assertThat(audits()).containsExactly("EIV_LINK_CREATED");

        reset(email);
        mailWorks(true);
        assertThat(eiv.emailLink(deal, owner, id, "jane@test.invalid").latest().emailedAt()).isNotNull();
    }

    @Test
    void onlyAWorkingLinkIsEmailedByThoseWhoMayMakeOne() {
        Long replaced = eiv.createLink(deal, owner).latest().id();
        Long id = eiv.createLink(deal, owner).latest().id();
        assertThatThrownBy(() -> eiv.emailLink(deal, owner, replaced, "a@test.invalid"))
                .hasMessageContaining("no longer works");

        Long other = ownership.createNode(deal, null, node(NodeType.INDIVIDUAL, "Someone Else", Map.of())).id();
        assertThatThrownBy(() -> eiv.emailLink(deal, other, id, "a@test.invalid")).isInstanceOf(NotFoundException.class);

        setStatus("VERIFIED");
        assertThatThrownBy(() -> eiv.emailLink(deal, owner, id, "a@test.invalid")).hasMessageContaining("cannot be edited");
        setStatus("REVIEW");

        jdbc.update("UPDATE eiv_check SET link_expires_at = now() - interval '1 minute' WHERE id = :c", Map.of("c", id));
        assertThatThrownBy(() -> eiv.emailLink(deal, owner, id, "a@test.invalid")).hasMessageContaining("no longer works");
        jdbc.update("UPDATE eiv_check SET link_expires_at = now() + interval '1 hour' WHERE id = :c", Map.of("c", id));

        signIn(newFirm(), Role.AML_COMPLIANCE_OFFICER);
        assertThatThrownBy(() -> eiv.emailLink(deal, owner, id, "a@test.invalid")).isInstanceOf(ForbiddenException.class);
        signIn(null, Role.ROOT);
        assertThatThrownBy(() -> controller.emailLink(deal, owner, id, new EmailEivLinkRequest("a@test.invalid")))
                .isInstanceOf(AccessDeniedException.class);

        verify(email, never()).send(any());
        assertThat(personEmail()).isNull();
    }

    // --- The result ---

    @Test
    void aFinishedCheckIsFiledOnTheOwnerAndErasedFromEiv() {
        String remote = remoteId(eiv.createLink(deal, owner));
        dispatcher.pump();
        assertThat(eiv.view(deal, owner).latest().status()).isEqualTo(EivCheckStatus.PENDING);

        jdbc.update("UPDATE ownership_node SET verification_status = 'VERIFIED', verified_at = now() WHERE id = :n",
                Map.of("n", owner));
        REMOTE.put(remote, completed("MATCH", "[]"));
        due();
        dispatcher.pump();

        EivCheckDto check = eiv.view(deal, owner).latest();
        assertThat(check.status()).isEqualTo(EivCheckStatus.COMPLETED);
        assertThat(check.outcome()).isEqualTo("MATCH");
        assertThat(check.linkUrl()).isNull();
        assertThat(check.detectedIdType()).isEqualTo("NZ_PASSPORT");
        assertThat(check.livenessScore()).isEqualTo(98.5);
        assertThat(check.faceMatchScore()).isEqualTo(99.1);
        assertThat(check.faceMatchBand()).isEqualTo("STRONG");
        assertThat(check.idVerification()).isEqualTo("PENDING");

        verify(storage).put(eq("deals/" + deal + "/nodes/" + owner + "/eiv-" + remote + ".pdf"),
                eq("application/pdf"), any());
        Map<String, Object> doc = jdbc.queryForMap("SELECT * FROM document WHERE id = :d", Map.of("d", check.documentId()));
        assertThat(doc).containsEntry("document_type", "ELECTRONIC_ID_VERIFICATION_RESULT")
                .containsEntry("ownership_node_id", owner).containsEntry("deal_id", deal)
                .containsEntry("status", "ACTIVE").containsEntry("size_bytes", 15L);
        assertThat(lastReportRequest).contains("Jane Tāne", "1990-05-01", "12 Queen St", "Eiv test");

        // New evidence: an earlier "verified" never saw it.
        assertThat(jdbc.queryForObject("SELECT verification_status FROM ownership_node WHERE id = :n",
                Map.of("n", owner), String.class)).isEqualTo("NOT_STARTED");

        dispatcher.pump();
        assertThat(REMOTE).doesNotContainKey(remote);
        dispatcher.pump();
        assertThat(jdbc.queryForObject("SELECT remote_open FROM eiv_check WHERE id = :c", Map.of("c", check.id()),
                Boolean.class)).isFalse();
        assertThat(audits()).contains("EIV_CHECK_COMPLETED");

        // Signed off, the version keeps the report like any other document.
        var row = dealRows.findById(deal).orElseThrow();
        row.setStatus(nz.amldock.deal.DealStatus.VERIFIED);
        versions.snapshotIfVerified(row, (UserPrincipal) SecurityContextHolder.getContext().getAuthentication()
                .getPrincipal(), "Verified", nz.amldock.deal.DealStatus.REVIEW);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deal_version_document WHERE source_document_id = :d",
                Map.of("d", check.documentId()), Long.class)).isEqualTo(1);
    }

    @Test
    void aRetryFilesTheReportOnce() {
        String remote = remoteId(eiv.createLink(deal, owner));
        REMOTE.put(remote, completed("REVIEW", "[\"OVERSEAS_ID\"]"));
        doThrow(new IllegalStateException("S3 is down")).when(storage).put(anyString(), anyString(), any());
        dispatcher.pump();
        assertThat(eiv.view(deal, owner).latest().status()).isEqualTo(EivCheckStatus.PENDING);
        assertThat(reports()).isZero();

        reset(storage);
        due();
        // Two workers holding the same check, as after a lease ran out.
        Long id = eiv.view(deal, owner).latest().id();
        Thread other = Thread.ofVirtual().start(() -> worker.run(id));
        worker.run(id);
        join(other);
        assertThat(reports()).isEqualTo(1);
        verify(storage, never()).delete(anyString());
        assertThat(eiv.view(deal, owner).latest().reasons()).containsExactly("OVERSEAS_ID");
    }

    @Test
    void anUnusedLinkExpires() {
        String remote = remoteId(eiv.createLink(deal, owner));
        REMOTE.put(remote, "{\"status\":\"EXPIRED\",\"outcome\":null,\"reasons\":[]}");
        dispatcher.pump();
        EivCheckDto check = eiv.view(deal, owner).latest();
        assertThat(check.status()).isEqualTo(EivCheckStatus.EXPIRED);
        assertThat(check.documentId()).isNull();
        assertThat(check.linkUrl()).isNull();
        assertThat(audits()).contains("EIV_CHECK_EXPIRED");
    }

    /** A link lasts a day, so one nobody has opened yet mustn't be asked about every few seconds. */
    @Test
    void anOlderLinkIsAskedAboutLessOften() {
        eiv.createLink(deal, owner);
        dispatcher.pump();
        assertThat(secondsToNextPoll()).isBetween(1.0, 10.0);

        jdbc.update("UPDATE eiv_check SET created_at = now() - interval '61 minutes' WHERE deal_id = :d",
                Map.of("d", deal));
        due();
        dispatcher.pump();
        assertThat(secondsToNextPoll()).isBetween(45.0, 60.0);
    }

    @Test
    void someoneWhoAskedForAnotherWayHasNoReport() {
        String remote = remoteId(eiv.createLink(deal, owner));
        REMOTE.put(remote, completed("ALTERNATIVE_REQUESTED", "[]"));
        dispatcher.pump();
        assertThat(eiv.view(deal, owner).latest().outcome()).isEqualTo("ALTERNATIVE_REQUESTED");
        assertThat(reports()).isZero();
        verify(storage, never()).put(anyString(), anyString(), any());
    }

    @Test
    void signingTheDealOffStopsTheLinkAndFilesNothing() {
        String remote = remoteId(eiv.createLink(deal, owner));
        REMOTE.put(remote, completed("MATCH", "[]"));
        setStatus("VERIFIED");
        dispatcher.pump();
        assertThat(eiv.view(deal, owner).latest().status()).isEqualTo(EivCheckStatus.CANCELLED);
        assertThat(reports()).isZero();
        dispatcher.pump();
        assertThat(REMOTE).isEmpty();
    }

    @Test
    void anOutageIsRetriedThenGivenUpOnAfterADay() {
        remoteId(eiv.createLink(deal, owner));
        failWith = 502;
        dispatcher.pump();
        dispatcher.pump();   // Backed off, so nothing is due.
        assertThat(jdbc.queryForObject("SELECT failed_polls FROM eiv_check WHERE ownership_node_id = :n",
                Map.of("n", owner), Integer.class)).isEqualTo(1);
        assertThat(eiv.view(deal, owner).latest().status()).isEqualTo(EivCheckStatus.PENDING);

        jdbc.update("UPDATE eiv_check SET link_expires_at = now() - interval '26 hours' WHERE ownership_node_id = :n",
                Map.of("n", owner));
        due();
        dispatcher.pump();
        assertThat(eiv.view(deal, owner).latest().status()).isEqualTo(EivCheckStatus.EXPIRED);
    }

    @Test
    void removingTheOwnerMidwayIsHarmless() {
        String remote = remoteId(eiv.createLink(deal, owner));
        REMOTE.put(remote, completed("MATCH", "[]"));
        Long id = eiv.view(deal, owner).latest().id();
        ownership.deleteNode(deal, owner, true);
        worker.run(id);
        dispatcher.pump();
        verify(storage, times(0)).put(anyString(), anyString(), any());
    }

    // --- Helpers ---

    private static String completed(String outcome, String reasons) {
        return """
                {"status":"COMPLETED","outcome":"%s","reasons":%s,"detected_document_type":"NZ_PASSPORT",
                 "liveness":{"score":98.5},"face_match":{"score":99.1,"band":"STRONG"},
                 "consent_version":"abc","consented_at":"2026-12-31T01:00:00Z","completed_at":"2026-12-31T01:05:00Z",
                 "a_field_added_later":1}""".formatted(outcome, reasons);
    }

    private static String remoteId(EivViewDto view) {
        String link = view.latest().linkUrl();
        return link.substring(link.indexOf('#') + 1);
    }

    private void mailWorks(boolean works) {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(works));
    }

    private Map<String, Object> ownerRow() {
        return jdbc.queryForMap("SELECT * FROM ownership_node WHERE id = :n", Map.of("n", owner));
    }

    private String personEmail() {
        return jdbc.queryForObject("SELECT b.email FROM beneficial_owner b JOIN ownership_node n"
                + " ON n.beneficial_owner_id = b.id WHERE n.id = :n", Map.of("n", owner), String.class);
    }

    private double secondsToNextPoll() {
        return jdbc.queryForObject("SELECT extract(epoch FROM next_poll_at - now()) FROM eiv_check WHERE deal_id = :d",
                Map.of("d", deal), Double.class);
    }

    private void due() {
        jdbc.update("UPDATE eiv_check SET next_poll_at = now() WHERE deal_id = :d", Map.of("d", deal));
    }

    private void setStatus(String status) {
        jdbc.update("UPDATE deal SET status = :s WHERE id = :d", Map.of("s", status, "d", deal));
    }

    private long reports() {
        return jdbc.queryForObject("SELECT count(*) FROM document WHERE deal_id = :d", Map.of("d", deal), Long.class);
    }

    private List<String> audits() {
        return jdbc.queryForList("SELECT action FROM audit_log WHERE entity_type = 'OwnershipNode' AND entity_id = :n"
                + " AND action LIKE 'EIV%' ORDER BY id", Map.of("n", owner), String.class);
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static CreateNodeRequest node(NodeType type, String name, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("nodeType", type);
        body.put("displayName", name);
        return JSON.convertValue(body, CreateNodeRequest.class);
    }

    private Long newFirm() {
        Long id = jdbc.queryForObject("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Eiv test " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        jdbc.update("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, 'Ponsonby', :p)",
                Map.of("f", id, "p", FirmPublicIds.newId()));
        return id;
    }

    private void signIn(Long firmId, Role role) {
        String address = "eiv-" + UUID.randomUUID() + "@test.invalid";
        Map<String, Object> p = new HashMap<>(Map.of("e", address, "r", role.name()));
        p.put("f", firmId);
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                + " VALUES (:e, 'Eiv test', :r, :f) RETURNING id", p, Long.class);
        if (firmId != null) {
            jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                    + " VALUES (:u, :f, :r, true)", Map.of("u", id, "f", firmId, "r", role.name()));
        }
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(id, address, null, role, firmId, null, true), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
    }

    private Long newDeal() {
        Long branch = jdbc.queryForObject("SELECT id FROM firm_branch WHERE real_estate_firm_id = :f",
                Map.of("f", firm), Long.class);
        Long id = deals.create(new CreateDealRequest(
                branch, TransactionType.SALE, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                new PropertyInput("12 Queen St", null, null, null, null, null, null, null, null, null, null),
                new ClientInput("Eiv Client", null, null, null), null, null, null)).getId();
        jdbc.update("UPDATE deal SET status = 'REVIEW' WHERE id = :d", Map.of("d", id));
        return id;
    }

    private void deleteFirm(Long f) {
        Map<String, Object> p = Map.of("f", f);
        String ofFirm = "SELECT d.id FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id WHERE b.real_estate_firm_id = :f";
        List<Long> props = jdbc.queryForList("SELECT property_id FROM deal WHERE id IN (" + ofFirm + ")", p, Long.class);
        List<Long> clients = jdbc.queryForList("SELECT client_id FROM deal WHERE id IN (" + ofFirm + ")", p, Long.class);
        jdbc.update("DELETE FROM eiv_check WHERE deal_id IN (" + ofFirm + ")", p);
        jdbc.update("DELETE FROM document WHERE deal_id IN (" + ofFirm + ")", p);
        jdbc.update("DELETE FROM ownership_node WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM ownership_structure WHERE deal_id IN (" + ofFirm + ")", p);
        jdbc.update("DELETE FROM deal WHERE id IN (" + ofFirm + ")", p);
        if (!props.isEmpty()) jdbc.update("DELETE FROM property WHERE id IN (:ids)", Map.of("ids", props));
        if (!clients.isEmpty()) jdbc.update("DELETE FROM client WHERE id IN (:ids)", Map.of("ids", clients));
        jdbc.update("DELETE FROM beneficial_owner WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM app_user WHERE email LIKE 'eiv-%@test.invalid'", p);
        jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id = :f", p);
        jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", p);
    }
}
