package nz.amldock.auth;

import nz.amldock.common.exception.ApiException;
import nz.amldock.email.EmailService;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPublicIds;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The administrator's sign-in against real Postgres (audit findings 22 and 59). Needs the dev
 * Postgres, like the other {@code @SpringBootTest} classes; seeds its accounts and deletes them.
 *
 * <p>Three connections, and a short wait for one: an attempt that held a connection while waiting
 * for another would time out here instead of being refused.
 */
@SpringBootTest(properties = {
        "JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.connection-timeout=3000"})
@ActiveProfiles("dev")
class AdminLoginDbTest {

    static final String IP = "203.0.113.9";

    @Autowired AuthService auth;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean PasswordEncoder encoder;
    @MockitoBean EmailService email;

    final String tag = UUID.randomUUID().toString();
    final List<Long> seeded = new ArrayList<>();
    String password;

    @BeforeEach
    void setUp() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));
        password = UUID.randomUUID().toString();
    }

    @AfterEach
    void tearDown() {
        users.deleteAllById(seeded);
        jdbc.update("DELETE FROM audit_log WHERE summary LIKE ?", "%" + tag + "%");
    }

    @Test
    void manyWrongPasswordsAtOnceAreEachRefusedAndRecorded() throws Exception {
        String root = account("root", true, true);
        ExecutorService threads = Executors.newFixedThreadPool(30);
        List<String> outcomes = new ArrayList<>();
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> running = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                running.add(threads.submit(() -> {
                    start.await();
                    try {
                        auth.adminLogin(root, "wrong", IP);
                        return "OK";
                    } catch (ApiException ex) {
                        return ex.getMessage();
                    } catch (RuntimeException ex) {
                        return ex.getClass().getSimpleName();
                    }
                }));
            }
            start.countDown();
            for (Future<String> f : running) outcomes.add(f.get(60, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }

        assertThat(outcomes).as("each an ordinary refusal, none a pool timeout").containsOnly("Invalid credentials");
        assertThat(failuresFor(root)).isEqualTo(30);
    }

    @Test
    void theRightPasswordStillSendsACode() {
        String root = account("root", true, true);

        assertThat(auth.adminLogin(root, password, IP).challenge()).isNotBlank();

        verify(email).send(any());
    }

    /** Same words, same work: neither says whether the address has, or had, an account. */
    @Test
    void anAddressGivesNothingAwayAboutItsAccount() {
        for (String address : List.of("nobody-" + tag + "@test.invalid",
                account("former", false, true), account("no-password", true, false), account("root", true, true))) {
            clearInvocations(encoder);

            assertThatThrownBy(() -> auth.adminLogin(address, "wrong", IP)).as(address)
                    .isInstanceOf(ApiException.class).hasMessage("Invalid credentials")
                    .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));

            verify(encoder).matches(eq("wrong"), isNotNull());
            assertThat(failuresFor(address)).as(address).isEqualTo(1);
        }
    }

    @Test
    void aDeactivatedAccountIsRefusedEvenWithItsPassword() {
        String former = account("former", false, true);

        assertThatThrownBy(() -> auth.adminLogin(former, password, IP)).hasMessage("Invalid credentials");
    }

    private int failuresFor(String address) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE summary = ?", Integer.class,
                "Failed admin login attempt for email " + address);
    }

    private String account(String name, boolean active, boolean withPassword) {
        User u = new User();
        u.setPublicId(UserPublicIds.newId());
        u.setEmail(name + "-" + tag + "@test.invalid");
        u.setFullName("Admin login test");
        u.setRole(Role.ROOT);
        u.setActive(active);
        if (withPassword) u.setPasswordHash(encoder.encode(password));
        seeded.add(users.saveAndFlush(u).getId());
        return u.getEmail();
    }
}
