package nz.amldock.email.ses;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps this instance under its share of the SES sending rate. One per instance, and every SES
 * call takes permits from it first: the bulk deal notifications and announcements, and every single
 * message — sign-in codes, welcome emails, training assignments. They all count against the same
 * account rate, so they all have to pass through the same gate, whichever thread they run on.
 *
 * <p>SES does not queue: a call over the rate is refused (throttled), not delayed. This is the
 * queue it does not have — callers wait here, on mail and scheduler threads, never on a request
 * thread, until a send would fit.
 *
 * <p>A token bucket: it holds up to one second's worth of tokens ({@link SesRateProperties#perInstanceRate()}),
 * refills at that rate, and a call spends one token per recipient. Two lanes share it:
 * <ul>
 *   <li>{@link Lane#URGENT} — sign-in codes. May spend any token. Waits at most
 *       {@link SesRateProperties#urgentMaxWaitMs()}, then goes anyway: a code that arrives late is
 *       worth more than one never sent, and SES's own throttling (retried by the caller) is the
 *       backstop.</li>
 *   <li>{@link Lane#STANDARD} — everything else. Spends tokens only while
 *       {@link SesRateProperties#urgentReserve()} would be left, and waits as long as it takes. So
 *       however large a training assignment or a notification backlog, a code can always go out
 *       within the second.</li>
 * </ul>
 *
 * <p>A call wanting more than the bucket can hold is let through once the bucket is as full as it
 * gets, and leaves it in debt: the next callers wait the debt out. That keeps an oversized call from
 * waiting forever while still pacing the average.
 */
public class SesSendRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(SesSendRateLimiter.class);
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    public enum Lane { URGENT, STANDARD }

    /** Time, made replaceable so tests can run the bucket without real sleeps. */
    interface Clock {
        long nanoTime();
        void sleepNanos(long nanos) throws InterruptedException;
    }

    private static final Clock SYSTEM = new Clock() {
        @Override public long nanoTime() { return System.nanoTime(); }
        @Override public void sleepNanos(long nanos) throws InterruptedException {
            Thread.sleep(nanos / 1_000_000L, (int) (nanos % 1_000_000L));
        }
    };

    private final SesRateProperties props;
    private final Clock clock;
    private final double ratePerSecond;
    private final double capacity;

    private double tokens;
    private long lastRefill;

    public SesSendRateLimiter(SesRateProperties props) {
        this(props, SYSTEM);
    }

    SesSendRateLimiter(SesRateProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
        this.ratePerSecond = props.perInstanceRate();
        this.capacity = ratePerSecond;
        this.tokens = capacity;
        this.lastRefill = clock.nanoTime();
    }

    /**
     * Waits until {@code permits} messages may be sent in {@code lane}, then spends them.
     *
     * @return true when the permits were had in time; false only for an urgent send that waited its
     *         maximum and is going anyway
     * @throws InterruptedException if the waiting thread is interrupted; nothing has been spent
     */
    public boolean acquire(int permits, Lane lane) throws InterruptedException {
        if (permits <= 0) return true;
        long deadline = lane == Lane.URGENT
                ? clock.nanoTime() + props.urgentMaxWaitMs() * 1_000_000L
                : Long.MAX_VALUE;
        while (true) {
            long waitNanos;
            synchronized (this) {
                refill();
                double needed = Math.min(lane == Lane.URGENT ? permits : permits + props.urgentReserve(), capacity);
                if (tokens >= needed) {
                    tokens -= permits;
                    return true;
                }
                long now = clock.nanoTime();
                if (lane == Lane.URGENT && now >= deadline) {
                    tokens -= permits;
                    log.warn("Urgent email waited {} ms for the SES rate and is being sent anyway",
                            props.urgentMaxWaitMs());
                    return false;
                }
                waitNanos = (long) Math.ceil((needed - tokens) / ratePerSecond * NANOS_PER_SECOND);
                if (lane == Lane.URGENT) waitNanos = Math.min(waitNanos, deadline - now);
            }
            clock.sleepNanos(Math.max(1, waitNanos));
        }
    }

    /** Tokens available right now; for tests and diagnostics. */
    synchronized double available() {
        refill();
        return tokens;
    }

    private void refill() {
        long now = clock.nanoTime();
        long elapsed = now - lastRefill;
        if (elapsed <= 0) return;
        tokens = Math.min(capacity, tokens + elapsed * ratePerSecond / NANOS_PER_SECOND);
        lastRefill = now;
    }
}
