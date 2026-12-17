package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What OpenSanctions' dataset codes mean, in words: {@code nz_parliament} to its title and
 * publisher.
 *
 * <p>From the free {@code /catalog}, which changes rarely, so it is held in memory and fetched
 * again at most once a day. It is close to 2 MB and must never be fetched per request. A failed fetch keeps whatever was held before (empty on a cold start) and is not
 * retried for a short while, so an outage upstream costs a reviewer codes instead of titles, never
 * an error.
 */
@Component
public class PepReferenceData {

    private static final Logger log = LoggerFactory.getLogger(PepReferenceData.class);

    static final Duration REFRESH = Duration.ofHours(24);
    static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(15);

    /** One dataset as a reviewer should see it. */
    public record DatasetInfo(String name, String title, String summary, String publisher, String url) {}

    private final OpenSanctionsClient client;
    private final PepSettings settings;
    private final Clock clock;

    private volatile Map<String, DatasetInfo> datasets = Map.of();
    private volatile Instant datasetsNextFetch = Instant.MIN;

    @Autowired
    public PepReferenceData(OpenSanctionsClient client, PepSettings settings) {
        this(client, settings, Clock.systemUTC());
    }

    PepReferenceData(OpenSanctionsClient client, PepSettings settings, Clock clock) {
        this.client = client;
        this.settings = settings;
        this.clock = clock;
    }

    /** The dataset, or a stand-in carrying just its code when the catalog does not know it. */
    public DatasetInfo dataset(String name) {
        DatasetInfo info = datasets().get(name);
        return info != null ? info : new DatasetInfo(name, null, null, null, null);
    }

    /** Dataset titles by code. Loads or refreshes the catalog if it is due. */
    public Map<String, DatasetInfo> datasets() {
        if (settings.enabled() && !clock.instant().isBefore(datasetsNextFetch)) refreshDatasets();
        return datasets;
    }

    private synchronized void refreshDatasets() {
        if (clock.instant().isBefore(datasetsNextFetch)) return;   // another thread just did it
        try {
            Map<String, DatasetInfo> out = new HashMap<>();
            for (JsonNode d : client.catalog().path("datasets")) {
                String name = d.path("name").asText(null);
                if (name == null) continue;
                JsonNode pub = d.path("publisher");
                out.put(name, new DatasetInfo(name,
                        text(d, "title"), text(d, "summary"),
                        pub.isObject() ? firstText(pub, "name_en", "name") : null,
                        text(d, "url")));
            }
            datasets = Map.copyOf(out);
            datasetsNextFetch = clock.instant().plus(REFRESH);
        } catch (Exception e) {
            log.warn("Could not load the OpenSanctions catalog; dataset codes will show untranslated: {}", e.getMessage());
            datasetsNextFetch = clock.instant().plus(RETRY_AFTER_FAILURE);
        }
    }

    /** Titles for a list of dataset codes, de-duplicated, codes kept where no title is known. */
    public List<String> titlesOf(Iterable<String> names) {
        List<String> out = new ArrayList<>();
        for (String n : names) {
            DatasetInfo d = dataset(n);
            String label = d.title() != null ? d.title() : n;
            if (!out.contains(label)) out.add(label);
        }
        return out;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isValueNode() && !v.asText().isBlank() ? v.asText() : null;
    }

    private static String firstText(JsonNode n, String... fields) {
        for (String f : fields) {
            String v = text(n, f);
            if (v != null) return v;
        }
        return null;
    }
}
