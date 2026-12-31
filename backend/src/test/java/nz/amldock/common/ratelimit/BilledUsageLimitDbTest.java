package nz.amldock.common.ratelimit;

import nz.amldock.user.UserPublicIds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The daily limits on paid calls, against the real counter (audit findings 65 and 69). */
@SpringBootTest(properties = {"JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "amldock.ocr.scans-per-day=10"})
@ActiveProfiles("dev")
class BilledUsageLimitDbTest {

    @Autowired BilledUsageLimit limit;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    Long person;
    Long colleague;

    @BeforeEach
    void setUp() {
        person = user();
        colleague = user();
    }

    @AfterEach
    void tearDown() {
        // The counts go with the account.
        jdbc.update("DELETE FROM app_user WHERE id IN (?, ?)", person, colleague);
    }

    @Test
    void parallelRequestsCannotPassTheLimitTogether() throws Exception {
        int allowed = 0;
        try (var pool = Executors.newFixedThreadPool(30)) {
            var start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return limit.tryUse(person, BilledCall.ID_SCAN);
                }));
            }
            start.countDown();
            for (Future<Boolean> r : results) if (r.get()) allowed++;
        }

        assertThat(allowed).isEqualTo(10);
        assertThat(limit.tryUse(colleague, BilledCall.ID_SCAN)).as("someone else").isTrue();
        assertThat(limit.tryUse(person, BilledCall.PEP_CHECK)).as("another kind").isTrue();
    }

    @Test
    void aSaveThatFailsTakesNothing() {
        assertThatThrownBy(() -> tx.executeWithoutResult(t -> {
            limit.tryUse(person, BilledCall.ID_SCAN);
            throw new IllegalStateException("the save failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM billed_usage WHERE app_user_id = ?", Integer.class, person))
                .isZero();
    }

    /** Midnight in New Zealand, which is 11:00 UTC in summer. */
    @Test
    void theCountStartsAgainAtMidnightInNewZealand() {
        assertThat(at("2026-12-29T10:59:00Z", 1).tryUse(person, BilledCall.PEP_LOOKUP)).isTrue();
        assertThat(at("2026-12-29T10:59:30Z", 1).tryUse(person, BilledCall.PEP_LOOKUP)).isFalse();
        assertThat(at("2026-12-29T11:00:00Z", 1).tryUse(person, BilledCall.PEP_LOOKUP)).isTrue();
    }

    @Test
    void aLimitOfZeroAllowsNone() {
        assertThat(at("2026-12-29T00:00:00Z", 0).tryUse(person, BilledCall.PEP_LOOKUP)).isFalse();
    }

    private BilledUsageLimit at(String now, int max) {
        return new BilledUsageLimit(jdbc, max, max, max, max, Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
    }

    private Long user() {
        return jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, public_id, is_active)"
                        + " VALUES (?, 'Billed usage test', 'ROOT', ?, false) RETURNING id", Long.class,
                "billed-" + UUID.randomUUID() + "@test.invalid", UserPublicIds.newId());
    }
}
