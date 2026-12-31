package nz.amldock.eiv;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Everything adjustable about remote identity checks, from {@code amldock.eiv.*}. */
@Component
public class EivSettings {

    private final boolean enabled;
    private final String baseUrl;
    private final String apiKey;
    private final Duration pollEvery;

    // The env variables are read directly too: application.yml is local to each machine, and a
    // copy without the entries must still honour them.
    public EivSettings(@Value("${amldock.eiv.enabled:${EIV_ENABLED:false}}") boolean enabled,
                       @Value("${amldock.eiv.base-url:${EIV_BASE_URL:https://eiv.amldock.com}}") String baseUrl,
                       @Value("${amldock.eiv.api-key:${EIV_API_KEY:}}") String apiKey,
                       @Value("${amldock.eiv.poll-every:PT10S}") Duration pollEvery) {
        // Unlike PEP, off rather than broken: a link that can't be made helps nobody.
        if (enabled && apiKey.isBlank()) {
            throw new IllegalStateException("EIV_ENABLED is true but EIV_API_KEY is not set");
        }
        this.enabled = enabled;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.pollEvery = pollEvery;
    }

    public boolean enabled() { return enabled; }
    public String baseUrl() { return baseUrl; }
    public String apiKey() { return apiKey; }
    /** How often an open link is asked about. */
    public Duration pollEvery() { return pollEvery; }
}
