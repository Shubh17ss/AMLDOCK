package nz.amldock.common.ratelimit;

import nz.amldock.common.exception.ApiException;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.issue.PlatformIssueService;
import nz.amldock.query.EntityQueryService;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The hourly limit on issue reports and change requests, against real rows and row locks. */
@SpringBootTest(properties = {"JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "amldock.support.max-requests-per-hour=5"})
@ActiveProfiles("dev")
class SupportRequestLimitDbTest {

    @Autowired NamedParameterJdbcTemplate jdbc;
    @Autowired PlatformIssueService issues;
    @Autowired EntityQueryService queries;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;

    Long firm;
    Long officer;
    Long colleague;

    @BeforeEach
    void setUp() {
        firm = id("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Limit firm " + UUID.randomUUID(), "p", FirmPublicIds.newId()));
        officer = user();
        colleague = user();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        var ids = Map.of("u", List.of(officer, colleague), "f", firm);
        jdbc.update("DELETE FROM platform_issue WHERE raised_by_user_id IN (:u)", ids);
        jdbc.update("DELETE FROM entity_query WHERE raised_by_user_id IN (:u)", ids);
        jdbc.update("DELETE FROM audit_log WHERE actor_user_id IN (:u)", ids);
        jdbc.update("DELETE FROM app_user WHERE id IN (:u)", ids);
        jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", ids);
    }

    @Test
    void parallelReportsFromOnePersonCannotPassTheLimitTogether() throws Exception {
        int refused = 0;
        try (var pool = Executors.newFixedThreadPool(20)) {
            var start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int n = 0; n < 20; n++) {
                results.add(pool.submit(() -> {
                    actAs(officer);
                    start.await();
                    try {
                        issues.raise("Export hangs", "/dashboard");
                        return true;
                    } catch (ApiException e) {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                        return false;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            start.countDown();
            for (Future<Boolean> r : results) if (!r.get()) refused++;
        }

        assertThat(refused).isEqualTo(15);
        assertThat(count("platform_issue", officer)).isEqualTo(5);
    }

    @Test
    void theLimitIsPerPersonAndPerForm() {
        actAs(officer);
        for (int n = 0; n < 5; n++) issues.raise("Export hangs", "/dashboard");
        assertThatThrownBy(() -> issues.raise("Export hangs", "/dashboard")).isInstanceOf(ApiException.class);

        for (int n = 0; n < 5; n++) queries.raise("Change our NZBN");
        assertThatThrownBy(() -> queries.raise("Change our NZBN")).isInstanceOf(ApiException.class);
        assertThat(count("entity_query", officer)).isEqualTo(5);

        actAs(colleague);
        issues.raise("Export hangs", "/dashboard");
        assertThat(count("platform_issue", colleague)).isEqualTo(1);
    }

    @Test
    void reportsOlderThanAnHourNoLongerCount() {
        actAs(officer);
        for (int n = 0; n < 5; n++) issues.raise("Export hangs", "/dashboard");
        jdbc.update("UPDATE platform_issue SET created_at = NOW() - INTERVAL '61 minutes' WHERE raised_by_user_id = :u",
                Map.of("u", officer));

        issues.raise("Export hangs", "/dashboard");

        assertThat(count("platform_issue", officer)).isEqualTo(6);
    }

    private void actAs(Long userId) {
        var p = new UserPrincipal(userId, "officer@test.invalid", null, Role.AML_COMPLIANCE_OFFICER, firm, null, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    private Long user() {
        return id("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                        + " VALUES (:e, 'Olive Officer', 'AML_COMPLIANCE_OFFICER', :f) RETURNING id",
                Map.of("e", "limit-" + UUID.randomUUID() + "@test.invalid", "f", firm));
    }

    private long count(String table, Long userId) {
        return id("SELECT count(*) FROM " + table + " WHERE raised_by_user_id = :u", Map.of("u", userId));
    }

    private Long id(String sql, Map<String, ?> params) {
        return jdbc.queryForObject(sql, params, Long.class);
    }
}
