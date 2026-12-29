package nz.amldock.common.ratelimit;

import nz.amldock.common.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * How many messages one person may send the AMLDOCK team in an hour. Each one emails every ROOT
 * user, on the same SES quota that delivers sign-in codes. Issue reports and change requests are
 * counted separately, each from its own saved rows.
 */
@Component
public class SupportRequestLimit {

    private static final Logger log = LoggerFactory.getLogger(SupportRequestLimit.class);
    private static final Duration WINDOW = Duration.ofHours(1);

    private final int maxPerHour;

    // The env variable is read directly too: application.yml is local to each machine, and a
    // copy without the entry must still honour it.
    public SupportRequestLimit(
            @Value("${amldock.support.max-requests-per-hour:${SUPPORT_REQUESTS_PER_HOUR:5}}") int maxPerHour) {
        this.maxPerHour = maxPerHour;
    }

    /** Requests created after this count towards the limit. */
    public Instant windowStart() {
        return Instant.now().minus(WINDOW);
    }

    /**
     * Refuses one more request once {@code recent} have been sent since {@link #windowStart()}.
     * The caller holds the user's row lock while it counts, so parallel requests cannot all pass.
     */
    public void check(Long userId, long recent) {
        if (recent < maxPerHour) return;
        log.warn("Refused a support request from user {}: {} sent in the last hour", userId, recent);
        throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                "You've sent " + recent + " in the last hour. Try again later.");
    }
}
