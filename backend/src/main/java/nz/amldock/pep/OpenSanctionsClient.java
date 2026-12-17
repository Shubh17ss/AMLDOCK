package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.util.Locale;

/**
 * The OpenSanctions API, as far as screening needs it: {@code POST /match/{dataset}} to screen a
 * person, {@code GET /entities/{id}} to read the full record behind a match.
 *
 * <p>Holds no transaction and touches no table; the callers decide what to cache. Every call is
 * billed, which is why nothing here retries on its own: retry policy belongs to the queue, which
 * can space attempts out and give up.
 */
@Component
public class OpenSanctionsClient {

    /** The key a single query is filed under in the /match request and response. */
    static final String QUERY_KEY = "q";

    private final RestClient http;
    private final ObjectMapper json;
    private final PepSettings settings;

    public OpenSanctionsClient(PepSettings settings, ObjectMapper json) {
        this.settings = settings;
        this.json = json;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(settings.connectTimeout()).build());
        factory.setReadTimeout(settings.readTimeout());
        this.http = RestClient.builder()
                .baseUrl(settings.baseUrl())
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + settings.apiKey())
                .build();
    }

    /**
     * Screens one person and returns the response for their query: the object holding
     * {@code results}, each with {@code score} and {@code match}.
     */
    public JsonNode match(PepSubject subject) {
        ObjectNode properties = json.createObjectNode();
        properties.putArray("name").add(subject.name());
        properties.putArray("birthDate").add(subject.dob().toString());
        // FollowTheMoney country codes are lower-case ISO alpha-2.
        properties.putArray("country").add(subject.country().toLowerCase(Locale.ROOT));
        ObjectNode query = json.createObjectNode();
        query.put("schema", "Person");
        query.set("properties", properties);
        ObjectNode body = json.createObjectNode();
        body.putObject("queries").set(QUERY_KEY, query);

        JsonNode response = call(() -> http.post()
                .uri(u -> u.path("/match/{dataset}")
                        .queryParam("algorithm", settings.algorithm())
                        .queryParam("threshold", settings.threshold())
                        .queryParam("limit", settings.limit())
                        .build(settings.dataset()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));

        JsonNode answer = response == null ? null : response.path("responses").path(QUERY_KEY);
        if (answer == null || answer.isMissingNode() || !answer.path("results").isArray()) {
            throw new OpenSanctionsException("OpenSanctions /match returned no results for the query", true, null);
        }
        return answer;
    }

    /** The full record behind a match, with its related entities (positions held, and so on) nested in. */
    public JsonNode entity(String entityId) {
        JsonNode entity = call(() -> http.get()
                .uri(u -> u.path("/entities/{id}").queryParam("nested", true).build(entityId))
                .retrieve()
                .body(JsonNode.class));
        if (entity == null || !entity.hasNonNull("id")) {
            throw new OpenSanctionsException("OpenSanctions returned an empty entity for " + entityId, false, null);
        }
        return entity;
    }

    /**
     * Every value on a record, each with the dataset that asserts it and when it was first and last
     * seen. Free on the hosted API. Returns the statement objects, whatever envelope they came in.
     */
    public JsonNode statements(String canonicalId) {
        JsonNode response = call(() -> http.get()
                .uri(u -> u.path("/statements")
                        .queryParam("canonical_id", canonicalId)
                        .queryParam("limit", 1000)
                        .build())
                .retrieve()
                .body(JsonNode.class));
        if (response == null) return json.createArrayNode();
        return response.isArray() ? response : response.path("results");
    }

    /** The service manifest: every indexed dataset with its title, summary and publisher. Free. */
    public JsonNode catalog() {
        JsonNode response = call(() -> http.get().uri("/catalog").retrieve().body(JsonNode.class));
        return response == null ? json.createObjectNode() : response;
    }

    private interface Call {
        JsonNode run();
    }

    private static JsonNode call(Call call) {
        try {
            return call.run();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            boolean retryable = status == 429 || status >= 500;
            throw new OpenSanctionsException("OpenSanctions answered HTTP " + status, retryable, e);
        } catch (ResourceAccessException e) {
            // Connection refused, DNS, timeouts.
            throw new OpenSanctionsException("Could not reach OpenSanctions: " + e.getMessage(), true, e);
        } catch (RestClientException e) {
            // A body we could not read. Worth one more try; a truncated response is usually transient.
            throw new OpenSanctionsException("Unreadable OpenSanctions response: " + e.getMessage(), true, e);
        }
    }
}
