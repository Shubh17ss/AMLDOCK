package nz.amldock.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-network throttle on the public sign-in endpoints (security scan F5).
 *
 * <p>{@code /otp/request} now answers the same way for every email, so this is what stops one
 * client from mass-probing addresses, flooding inboxes or guessing codes across many accounts. The
 * answer is the same 429 whatever email was sent, so it is no oracle itself.
 *
 * <p>A fixed one-minute window per {@link RequesterKey}: one IPv4 address, or one IPv6 /64, because
 * an IPv6 client can use a new address for every request (audit finding 23). A /48 gets
 * {@value #SITE_FACTOR} times as much in all, so holding many /64s does not help for long either.
 * There is no limit across everybody: filling one would lock every firm out of signing in.
 *
 * <p>The address is {@code getRemoteAddr()}, which {@code TrustedProxyConfig} has already resolved
 * to the real client behind a trusted proxy. In memory and per instance: a
 * throttle, not an exact quota. Paths are the decoded servlet path, matched exactly.
 *
 * <p>The public contact form ({@link #CONTACT_PATH}) is throttled here too, in a bucket of its own
 * with a lower limit, so neither eats into the other's budget.
 *
 * <p>So is everything under {@link #GUEST_PREFIX}, the customer upload page. Reads count there too,
 * since each one looks up whatever link it is given.
 */
@Component
public class LoginRateLimitFilter extends OncePerRequestFilter {

    static final Set<String> LIMITED_PATHS = Set.of(
            "/api/auth/otp/request", "/api/auth/otp/verify",
            "/api/auth/admin/login", "/api/auth/admin/verify",
            "/api/auth/mobile/otp/verify");
    static final String CONTACT_PATH = "/api/contact";
    static final String GUEST_PREFIX = "/api/public/";

    private static final long WINDOW_MILLIS = 60_000;
    private static final int SITE_FACTOR = 5;

    private final int limitPerMinute;
    private final int contactLimitPerMinute;
    private final int guestLimitPerMinute;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    private record Window(long startedAt, AtomicInteger count) {}

    @Autowired
    public LoginRateLimitFilter(@Value("${LOGIN_RATE_LIMIT_PER_MINUTE:20}") int limitPerMinute,
                                @Value("${CONTACT_RATE_LIMIT_PER_MINUTE:5}") int contactLimitPerMinute,
                                @Value("${amldock.upload-links.rate-limit-per-minute:${UPLOAD_LINK_RATE_LIMIT_PER_MINUTE:60}}")
                                int guestLimitPerMinute) {
        this.limitPerMinute = limitPerMinute;
        this.contactLimitPerMinute = contactLimitPerMinute;
        this.guestLimitPerMinute = guestLimitPerMinute;
    }

    LoginRateLimitFilter(int limitPerMinute) {
        this(limitPerMinute, 5, 60);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getServletPath();
        String refusal = null;
        if (path.startsWith(GUEST_PREFIX)) {
            // OPTIONS is the browser's own preflight, and reaches nothing.
            if (!"OPTIONS".equals(request.getMethod())
                    && !acquire("guest:", request.getRemoteAddr(), System.currentTimeMillis(), guestLimitPerMinute)) {
                refusal = "Too many requests — wait a minute and try again";
            }
        } else if ("POST".equals(request.getMethod())) {
            if (LIMITED_PATHS.contains(path)
                    && !tryAcquire(request.getRemoteAddr(), System.currentTimeMillis())) {
                refusal = "Too many sign-in attempts — wait a minute and try again";
            } else if (CONTACT_PATH.equals(path)
                    && !tryAcquireContact(request.getRemoteAddr(), System.currentTimeMillis())) {
                refusal = "Too many messages — wait a minute and try again";
            }
        }
        if (refusal != null) {
            response.setStatus(429);
            response.setHeader("Retry-After", "60");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            // Fixed text only, so nothing here needs escaping. Same shape as ApiError.
            response.getWriter().write("{\"timestamp\":\"" + Instant.now()
                    + "\",\"status\":429,\"error\":\"Too Many Requests\","
                    + "\"message\":\"" + refusal + "\","
                    + "\"fieldErrors\":[]}");
            return;
        }
        chain.doFilter(request, response);
    }

    boolean tryAcquire(String ip, long now) {
        return acquire("", ip, now, limitPerMinute);
    }

    boolean tryAcquireContact(String ip, long now) {
        return acquire("contact:", ip, now, contactLimitPerMinute);
    }

    private boolean acquire(String bucket, String ip, long now, int limit) {
        if (!count(bucket + RequesterKey.of(ip), now, limit)) return false;
        String site = RequesterKey.site(ip);
        return site == null || count(bucket + site, now, limit * SITE_FACTOR);
    }

    private boolean count(String key, long now, int limit) {
        Window w = windows.compute(key, (k, cur) ->
                cur == null || now - cur.startedAt() >= WINDOW_MILLIS
                        ? new Window(now, new AtomicInteger())
                        : cur);
        return w.count().incrementAndGet() <= limit;
    }

    /** Drops finished windows so the map holds only clients seen in the last minute. */
    @Scheduled(fixedDelay = WINDOW_MILLIS)
    void sweep() {
        long now = System.currentTimeMillis();
        windows.values().removeIf(w -> now - w.startedAt() >= WINDOW_MILLIS);
    }
}
