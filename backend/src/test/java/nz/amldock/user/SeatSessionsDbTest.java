package nz.amldock.user;

import nz.amldock.auth.AuthService;
import nz.amldock.auth.JwtAuthenticationFilter;
import nz.amldock.auth.dto.MobileAuthResponse;
import nz.amldock.common.exception.ApiException;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.user.dto.UpdateUserRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Audit finding 18, with real tokens and the real filter: someone serving firms A and B, and an
 * officer of A doing everything they can to that person's seat in A. The session in B must not
 * notice. Needs the dev Postgres, like the other {@code @SpringBootTest} classes.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class SeatSessionsDbTest {

    @Autowired AuthService auth;
    @Autowired UserService users;
    @Autowired MembershipService memberships;
    @Autowired JwtAuthenticationFilter filter;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean EmailService email;

    Long firmA, firmB, shared, officerA;
    UserPrincipal actorA;
    MobileAuthResponse inA, inB;

    @BeforeEach
    void seed() {
        firmA = firm("A");
        firmB = firm("B");
        shared = user("AML_COMPLIANCE_OFFICER", firmB);
        seat(shared, firmA);
        seat(shared, firmB);
        officerA = user("AML_COMPLIANCE_OFFICER", firmA);
        seat(officerA, firmA);
        actorA = new UserPrincipal(officerA, "a@test.invalid", null, Role.AML_COMPLIANCE_OFFICER, firmA, null, true);
        inA = signIn(firmA);
        inB = signIn(firmB);
        assertThat(works(inA)).isTrue();
        assertThat(works(inB)).isTrue();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        Map<String, Object> p = Map.of("u", List.of(shared, officerA), "f", List.of(firmA, firmB));
        jdbc.update("DELETE FROM audit_log WHERE actor_user_id IN (:u)", p);
        jdbc.update("DELETE FROM training_course_assignee WHERE user_id IN (:u)", p);
        jdbc.update("DELETE FROM training_session_attendee WHERE user_id IN (:u)", p);
        jdbc.update("DELETE FROM app_user WHERE id IN (:u)", p);
        jdbc.update("DELETE FROM real_estate_firm WHERE id IN (:f)", p);
    }

    @Test
    void nothingFirmADoesToItsSeatReachesTheSessionInFirmB() {
        users.update(actorA, shared, null, new UpdateUserRequest(null, null, null, null, null, false));
        assertEndedInAOnly();

        users.update(actorA, shared, null, new UpdateUserRequest(null, null, null, null, null, true));
        assertThat(works(inA)).as("switching the seat back on revives nothing").isFalse();
        assertThat(works(inB)).isTrue();

        inA = signIn(firmA);
        users.update(actorA, shared, null, new UpdateUserRequest(null, null, Role.SENIOR_MANAGER, null, null, null));
        assertEndedInAOnly();

        inA = signIn(firmA);
        users.delete(actorA, shared, null);
        assertEndedInAOnly();
    }

    @Test
    void endingTheAccountsSessionsStillEndsThemAll() {
        // Every caller is transactional; the version bump is saved with the caller's own change.
        new TransactionTemplate(transactions).executeWithoutResult(
                tx -> users.endSessions(users.findById(shared)));

        assertThat(works(inA)).isFalse();
        assertThat(works(inB)).isFalse();
        assertThatThrownBy(() -> auth.refreshMobile(inA.refreshToken())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> auth.refreshMobile(inB.refreshToken())).isInstanceOf(ApiException.class);
    }

    /** The maximum session length, against the stored column: renewing carries the sign-in time over. */
    @Test
    void aSessionEndsThreeDaysAfterSigningInHoweverOftenItIsRenewed() {
        signedInDaysAgo(2);
        inA = auth.refreshMobile(inA.refreshToken());
        assertThat(works(inA)).as("two days in").isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_token WHERE user_id = :u "
                        + "AND revoked_at IS NULL AND signed_in_at < NOW() - INTERVAL '47 hours' "
                        + "AND expires_at < NOW() + INTERVAL '25 hours'",
                Map.of("u", shared), Integer.class)).as("the renewed token").isEqualTo(1);

        signedInDaysAgo(4);
        assertThatThrownBy(() -> auth.refreshMobile(inA.refreshToken()))
                .isInstanceOf(ApiException.class).hasMessageContaining("sign in again");
    }

    private void signedInDaysAgo(int days) {
        jdbc.update("UPDATE refresh_token SET signed_in_at = NOW() - make_interval(days => :d) WHERE user_id = :u",
                Map.of("d", days, "u", shared));
    }

    private void assertEndedInAOnly() {
        assertThat(works(inA)).as("the session in A").isFalse();
        assertThatThrownBy(() -> auth.refreshMobile(inA.refreshToken())).isInstanceOf(ApiException.class);

        assertThat(works(inB)).as("the session in B").isTrue();
        inB = auth.refreshMobile(inB.refreshToken());
        assertThat(works(inB)).as("and after renewing it").isTrue();
        assertThat(inB.user().realEstateFirmId()).isEqualTo(firmB);
    }

    /* ---------- helpers ---------- */

    /** A session in this firm, as the entity switcher starts one. */
    private MobileAuthResponse signIn(Long firm) {
        FirmMembership m = memberships.in(shared, firm).get(0);
        return auth.switchEntityMobile(
                new UserPrincipal(shared, "s@test.invalid", null, m.getRole(), firm, null, true), m.getId(), null);
    }

    /** Whether the security filter lets this access token in. */
    private boolean works(MobileAuthResponse session) {
        SecurityContextHolder.clearContext();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/deals");
        req.addHeader("Authorization", "Bearer " + session.accessToken());
        try {
            filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
            return SecurityContextHolder.getContext().getAuthentication() != null;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private Long firm(String tag) {
        return jdbc.queryForObject(
                "INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Seat sessions " + tag + " " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
    }

    private Long user(String role, Long firm) {
        Map<String, Object> p = new HashMap<>();
        p.put("e", "seat-sessions-" + UUID.randomUUID() + "@test.invalid");
        p.put("r", role);
        p.put("f", firm);
        return jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                + " VALUES (:e, 'Seat Tester', :r, :f) RETURNING id", p, Long.class);
    }

    private void seat(Long user, Long firm) {
        jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                + " VALUES (:u, :f, 'AML_COMPLIANCE_OFFICER', true)", Map.of("u", user, "f", firm));
    }
}
