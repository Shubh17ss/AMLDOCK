package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static nz.amldock.pep.PepFixtures.DOB;
import static nz.amldock.pep.PepFixtures.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Against a local stub server, so the real HTTP stack, headers and status mapping are exercised. */
class OpenSanctionsClientTest {

    HttpServer server;
    final AtomicReference<String> lastPath = new AtomicReference<>();
    final AtomicReference<String> lastQuery = new AtomicReference<>();
    final AtomicReference<String> lastAuth = new AtomicReference<>();
    final AtomicReference<String> lastBody = new AtomicReference<>();
    volatile int status = 200;
    volatile String reply = "{}";

    final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastQuery.set(exchange.getRequestURI().getQuery());
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    OpenSanctionsClient client() {
        return new OpenSanctionsClient(settings(true, "http://127.0.0.1:" + server.getAddress().getPort()), json);
    }

    @Test
    void matchSendsOnePersonQueryWithTheApiKeyAndParameters() throws Exception {
        reply = "{\"responses\":{\"q\":{\"results\":[{\"id\":\"Q1\",\"match\":true}]}}}";

        JsonNode answer = client().match(new PepSubject("Anna Smith", DOB, "NZ"));

        assertThat(answer.path("results").get(0).path("id").asText()).isEqualTo("Q1");
        assertThat(lastPath.get()).isEqualTo("/match/default");
        assertThat(lastQuery.get()).contains("algorithm=logic-v2").contains("threshold=0.7").contains("limit=5");
        assertThat(lastAuth.get()).isEqualTo("ApiKey test-key");
        JsonNode q = json.readTree(lastBody.get()).path("queries").path("q");
        assertThat(q.path("schema").asText()).isEqualTo("Person");
        assertThat(q.path("properties").path("name").get(0).asText()).isEqualTo("Anna Smith");
        assertThat(q.path("properties").path("birthDate").get(0).asText()).isEqualTo("1980-07-26");
        assertThat(q.path("properties").path("country").get(0).asText()).isEqualTo("nz");
    }

    @Test
    void serverErrorsAndRateLimitsAreRetryable() {
        status = 503;
        assertThatThrownBy(() -> client().match(new PepSubject("Anna Smith", DOB, "NZ")))
                .isInstanceOfSatisfying(OpenSanctionsException.class, e -> assertThat(e.retryable()).isTrue());
        status = 429;
        assertThatThrownBy(() -> client().match(new PepSubject("Anna Smith", DOB, "NZ")))
                .isInstanceOfSatisfying(OpenSanctionsException.class, e -> assertThat(e.retryable()).isTrue());
    }

    @Test
    void aRejectedKeyIsNotRetryable() {
        status = 401;
        assertThatThrownBy(() -> client().match(new PepSubject("Anna Smith", DOB, "NZ")))
                .isInstanceOfSatisfying(OpenSanctionsException.class, e -> assertThat(e.retryable()).isFalse());
    }

    @Test
    void entityAsksForTheNestedRecord() {
        reply = "{\"id\":\"Q1\",\"caption\":\"Anna Smith\"}";

        assertThat(client().entity("Q1").path("caption").asText()).isEqualTo("Anna Smith");
        assertThat(lastPath.get()).isEqualTo("/entities/Q1");
        assertThat(lastQuery.get()).contains("nested=true");
    }

    @Test
    void statementsAreAskedForByCanonicalIdAndUnwrapped() {
        reply = "{\"results\":[{\"prop\":\"position\",\"value\":\"Minister\",\"dataset\":\"x\"}],\"total\":1}";

        JsonNode statements = client().statements("Q1");

        assertThat(statements).hasSize(1);
        assertThat(lastPath.get()).isEqualTo("/statements");
        assertThat(lastQuery.get()).contains("canonical_id=Q1").contains("limit=1000");
    }

    @Test
    void theCatalogIsReadFromItsOwnPath() {
        reply = "{\"datasets\":[]}";
        client().catalog();
        assertThat(lastPath.get()).isEqualTo("/catalog");
    }
}
