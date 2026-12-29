package nz.amldock.pep;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Every tunable of PEP screening, read once. All of it comes from {@code amldock.pep.*} in
 * application.yml, so the matching parameters, the cache window and the throughput can change per
 * environment without a build.
 */
@Component
public class PepSettings {

    private static final Logger log = LoggerFactory.getLogger(PepSettings.class);

    private final boolean enabled;
    private final String baseUrl;
    private final String apiKey;
    private final String dataset;
    private final String algorithm;
    private final double threshold;
    private final int limit;
    private final Duration cacheTtl;
    private final Duration cacheRetention;
    private final int maxAttempts;
    private final Duration lease;
    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final int maxChecksPerOwner;

    public PepSettings(@Value("${amldock.pep.enabled:false}") boolean enabled,
                       @Value("${amldock.pep.base-url:https://api.opensanctions.org}") String baseUrl,
                       @Value("${amldock.pep.api-key:}") String apiKey,
                       @Value("${amldock.pep.dataset:default}") String dataset,
                       @Value("${amldock.pep.algorithm:logic-v2}") String algorithm,
                       @Value("${amldock.pep.threshold:0.7}") double threshold,
                       @Value("${amldock.pep.limit:5}") int limit,
                       @Value("${amldock.pep.cache-ttl:PT24H}") Duration cacheTtl,
                       @Value("${amldock.pep.cache-retention:P7D}") Duration cacheRetention,
                       @Value("${amldock.pep.max-attempts:3}") int maxAttempts,
                       @Value("${amldock.pep.lease:PT5M}") Duration lease,
                       @Value("${amldock.pep.connect-timeout:PT3S}") Duration connectTimeout,
                       @Value("${amldock.pep.read-timeout:PT10S}") Duration readTimeout,
                       // The env variable is named here too: application.yml is gitignored, so a
                       // copy without the entry must still honour it.
                       @Value("${amldock.pep.max-checks-per-owner:${PEP_MAX_CHECKS_PER_OWNER:15}}")
                       int maxChecksPerOwner) {
        this.enabled = enabled;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.dataset = dataset;
        this.algorithm = algorithm;
        this.threshold = threshold;
        this.limit = limit;
        this.cacheTtl = cacheTtl;
        this.cacheRetention = cacheRetention;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.lease = lease;
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
        this.maxChecksPerOwner = maxChecksPerOwner;
        if (enabled && (apiKey == null || apiKey.isBlank())) {
            // Not fatal: every run will settle as ERROR and say so in the PEP tab, which is a
            // louder signal to whoever is looking than a backend that refuses to start.
            log.warn("PEP screening is enabled but amldock.pep.api-key is empty; every check will fail");
        }
    }

    public boolean enabled() { return enabled; }
    public String baseUrl() { return baseUrl; }
    public String apiKey() { return apiKey; }
    public String dataset() { return dataset; }
    public String algorithm() { return algorithm; }
    public double threshold() { return threshold; }
    public int limit() { return limit; }
    public Duration cacheTtl() { return cacheTtl; }
    public Duration cacheRetention() { return cacheRetention; }
    public int maxAttempts() { return maxAttempts; }
    public Duration lease() { return lease; }
    public Duration connectTimeout() { return connectTimeout; }
    public Duration readTimeout() { return readTimeout; }
    /** How many checks one owner on one deal may have, automatic and manual together. */
    public int maxChecksPerOwner() { return maxChecksPerOwner; }
}
