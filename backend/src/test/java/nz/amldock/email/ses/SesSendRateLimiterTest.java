package nz.amldock.email.ses;

import nz.amldock.email.ses.SesSendRateLimiter.Lane;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** The token bucket, on a clock the test moves, so nothing really sleeps. */
class SesSendRateLimiterTest {

    private static final long SECOND = 1_000_000_000L;

    /** Time that only passes when the limiter sleeps or the test says so. */
    static final class FakeClock implements SesSendRateLimiter.Clock {
        long now;
        @Override public long nanoTime() { return now; }
        @Override public void sleepNanos(long nanos) { now += nanos; }
        double seconds() { return now / (double) SECOND; }
    }

    private final FakeClock clock = new FakeClock();

    private SesSendRateLimiter limiter(double rate, int reserve, long urgentMaxWaitMs) {
        return new SesSendRateLimiter(new SesRateProperties(rate, 1, reserve, urgentMaxWaitMs, 50_000), clock);
    }

    @Test
    void aBurstIsSpreadOutAndNeverRunsAheadOfTheRate() throws InterruptedException {
        SesSendRateLimiter l = limiter(14, 3, 3000);
        int sent = 0;
        for (int chunk : new int[] {11, 11, 11, 11, 6}) {
            l.acquire(chunk, Lane.STANDARD);
            sent += chunk;
            // Never more than one bucket up front plus what has refilled since — and the reserve
            // is always left for sign-in codes.
            assertThat(sent).isLessThanOrEqualTo((int) Math.floor(14 + 14 * clock.seconds() - 3 + 1e-9));
        }
        // 50 sent from a full bucket of 14, keeping 3 back: (50 - 14 + 3) / 14 seconds.
        assertThat(clock.seconds()).isCloseTo(39.0 / 14, within(0.01));
    }

    @Test
    void aSignInCodeIsServedFromTheReserveWhileOrdinaryMailWaits() throws InterruptedException {
        SesSendRateLimiter l = limiter(14, 3, 3000);
        l.acquire(11, Lane.STANDARD);               // leaves exactly the reserve
        assertThat(l.available()).isCloseTo(3.0, within(1e-9));

        long before = clock.now;
        assertThat(l.acquire(1, Lane.URGENT)).isTrue();
        assertThat(clock.now).isEqualTo(before);   // no wait at all

        l.acquire(1, Lane.STANDARD);                // has to wait for the reserve to refill
        assertThat(clock.now).isGreaterThan(before);
    }

    @Test
    void anUrgentSendWaitsNoLongerThanItsMaximumThenGoesAnyway() throws InterruptedException {
        SesSendRateLimiter l = limiter(14, 3, 100);
        l.acquire(14, Lane.URGENT);                 // bucket empty

        assertThat(l.acquire(14, Lane.URGENT)).isFalse();
        assertThat(clock.seconds()).isCloseTo(0.1, within(0.001));
        // The send went ahead in debt, so whoever comes next waits it out.
        assertThat(l.available()).isNegative();
    }

    @Test
    void aCallBiggerThanTheBucketGoesOnceItIsFullRatherThanWaitingForever() throws InterruptedException {
        SesSendRateLimiter l = limiter(14, 3, 3000);
        l.acquire(20, Lane.STANDARD);
        assertThat(clock.now).isZero();
        assertThat(l.available()).isCloseTo(-6.0, within(1e-9));
        l.acquire(1, Lane.STANDARD);
        assertThat(clock.seconds()).isCloseTo(10.0 / 14, within(0.01));
    }

    @Test
    void anIdleBucketNeverHoldsMoreThanOneSecondOfSending() {
        SesSendRateLimiter l = limiter(14, 3, 3000);
        clock.now += 60 * SECOND;
        assertThat(l.available()).isEqualTo(14.0);
    }
}
