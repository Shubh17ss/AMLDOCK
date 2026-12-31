package nz.amldock.eiv;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The EIV service's API. Holds no transaction and touches no table.
 *
 * <p>A person's name goes over only to be printed on their report. The service doesn't keep it.
 */
@Component
public class EivClient {

    /** @param url what the person opens. Anyone holding it can do the check, so never log it. */
    public record Link(UUID id, String url, Instant expiresAt) {
        @Override
        public String toString() {
            return "Link[" + id + "]";
        }
    }

    public record Result(String status, String outcome, List<String> reasons, String detectedIdType,
                         Double livenessScore, Double faceMatchScore, String faceMatchBand,
                         String consentVersion, Instant consentedAt, Instant completedAt) {}

    private final RestClient http;

    public EivClient(EivSettings settings) {
        // HTTP/1.1 because the JDK client's default first request asks a plain-http server to upgrade.
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder()
                .baseUrl(settings.baseUrl())
                .requestFactory(factory)
                .defaultHeader("X-Api-Key", settings.apiKey())
                .build();
    }

    /** @param reference our own ids, for matching up logs. The service refuses anything like a name */
    public Link create(String reference) {
        return call(() -> {
            JsonNode created = http.post().uri("/v1/checks").contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("external_ref", reference)).retrieve().body(JsonNode.class);
            return new Link(UUID.fromString(created.path("id").asString()), created.path("capture_url").asString(),
                    Instant.parse(created.path("expires_at").asString()));
        });
    }

    /** Empty if the service no longer has the check. */
    public Optional<Result> result(UUID id) {
        return call(() -> {
            try {
                JsonNode r = http.get().uri("/v1/checks/{id}", id).retrieve().body(JsonNode.class);
                return Optional.of(new Result(text(r, "/status"), text(r, "/outcome"),
                        r.path("reasons").valueStream().map(JsonNode::asString).toList(),
                        text(r, "/detected_document_type"),
                        number(r, "/liveness/score"), number(r, "/face_match/score"), text(r, "/face_match/band"),
                        text(r, "/consent_version"), time(r, "/consented_at"), time(r, "/completed_at")));
            } catch (HttpClientErrorException.NotFound e) {
                return Optional.empty();
            }
        });
    }

    /** The finished check as a PDF, with its photos. */
    public byte[] report(UUID id, String name, LocalDate dateOfBirth, String property, String requestedBy) {
        Map<String, Object> details = new HashMap<>();
        details.put("subject_name", name);
        details.put("subject_date_of_birth", dateOfBirth == null ? null : dateOfBirth.toString());
        details.put("property", property);
        details.put("requested_by", requestedBy);
        return call(() -> {
            byte[] pdf = http.post().uri("/v1/checks/{id}/report", id).contentType(MediaType.APPLICATION_JSON)
                    .body(details).retrieve().body(byte[].class);
            if (pdf == null || pdf.length < 5 || pdf[0] != '%' || pdf[1] != 'P' || pdf[2] != 'D' || pdf[3] != 'F') {
                throw new IllegalStateException("not a PDF");
            }
            return pdf;
        });
    }

    /** Erases the check and its photos there. Fine if it has already gone. */
    public void delete(UUID id) {
        call(() -> {
            try {
                return http.delete().uri("/v1/checks/{id}", id).retrieve().toBodilessEntity();
            } catch (HttpClientErrorException.NotFound e) {
                return null;
            }
        });
    }

    private static <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            // Not the body or the cause's message: a refused request could be quoted back in it.
            throw new EivException("The EIV service answered HTTP " + e.getStatusCode().value(), null);
        } catch (RestClientException e) {
            throw new EivException("Could not reach the EIV service", e);
        } catch (RuntimeException e) {
            // A body that isn't what we expect, such as a gateway's error page. Could hold the link.
            throw new EivException("Unusable answer from the EIV service: " + e.getClass().getSimpleName(), null);
        }
    }

    private static String text(JsonNode result, String path) {
        JsonNode value = result.at(path);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    private static Double number(JsonNode result, String path) {
        JsonNode value = result.at(path);
        return value.isNumber() ? value.asDouble() : null;
    }

    private static Instant time(JsonNode result, String path) {
        String value = text(result, path);
        return value == null ? null : Instant.parse(value);
    }
}
