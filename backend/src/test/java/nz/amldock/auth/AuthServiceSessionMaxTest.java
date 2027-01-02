package nz.amldock.auth;

import io.jsonwebtoken.Claims;
import nz.amldock.audit.AuditService;
import nz.amldock.auth.dto.MobileAuthResponse;
import nz.amldock.auth.otp.OtpService;
import nz.amldock.common.exception.ApiException;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.FirmMembership;
import nz.amldock.user.MembershipFixture;
import nz.amldock.user.MembershipService;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A session ends three days after signing in, whatever is done in it meanwhile. Uses the real
 * JwtService, so what is asserted is what the client would be holding.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceSessionMaxTest {

    static final Duration MAX = Duration.ofDays(3);

    @Mock AuthenticationManager authManager;
    @Mock UserRepository users;
    @Mock RefreshTokenRepository refreshRepo;
    @Mock AuditService audit;
    @Mock OtpService otp;
    @Mock RealEstateFirmRepository firms;
    @Mock FirmBranchRepository branches;

    final JwtService jwt = new JwtService("test-only-secret-test-only-secret-0123456789", 15);
    MembershipFixture rows;
    AuthService service;
    User officer;
    FirmMembership inA;
    FirmMembership inB;

    @BeforeEach
    void setUp() {
        rows = new MembershipFixture();
        service = service(3);
        officer = new User();
        ReflectionTestUtils.setField(officer, "id", 5L);
        officer.setEmail("officer@x.nz");
        officer.setRole(Role.AML_COMPLIANCE_OFFICER);
        officer.setRealEstateFirmId(1L);
        officer.setActive(true);
        lenient().when(users.findById(5L)).thenReturn(Optional.of(officer));
        inA = rows.add(5L, Role.AML_COMPLIANCE_OFFICER, 1L, null, true);
        inB = rows.add(5L, Role.SENIOR_MANAGER, 2L, null, true);
    }

    private AuthService service(long sessionMaxDays) {
        return new AuthService(authManager, users, jwt, refreshRepo, audit, otp, firms, branches,
                new MembershipService(rows.repo, users, firms), 7, sessionMaxDays, false, "Lax");
    }

    /** Whole seconds, as the access token's claim keeps them. */
    private static Instant ago(Duration d) {
        return Instant.now().minus(d).truncatedTo(ChronoUnit.SECONDS);
    }

    private void holdsRefreshToken(Instant signedInAt) {
        RefreshToken rt = new RefreshToken();
        rt.setUserId(5L);
        rt.setMembershipId(inA.getId());
        rt.setSignedInAt(signedInAt);
        rt.setExpiresAt(Instant.now().plus(Duration.ofDays(4)));
        when(refreshRepo.findByTokenHash(anyString())).thenReturn(Optional.of(rt));
    }

    private UserPrincipal principal(Instant signedInAt) {
        return new UserPrincipal(5L, "officer@x.nz", null, Role.AML_COMPLIANCE_OFFICER, 1L, null, true, signedInAt);
    }

    private RefreshToken issued() {
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshRepo).save(saved.capture());
        return saved.getValue();
    }

    /** Both tokens belong to the session that began then, and neither outlives it. */
    private void assertSameSession(Instant signedInAt, String accessToken) {
        assertThat(issued().getSignedInAt()).isEqualTo(signedInAt);
        assertThat(issued().getExpiresAt()).isCloseTo(signedInAt.plus(MAX), within(1, ChronoUnit.SECONDS));
        Claims claims = jwt.parse(accessToken);
        assertThat(claims.get(JwtService.SIGNED_IN_CLAIM, Long.class)).isEqualTo(signedInAt.getEpochSecond());
    }

    @Test
    void signingInStartsANewPeriod() {
        when(users.findActiveByEmail("officer@x.nz")).thenReturn(Optional.of(officer));

        service.verifyLoginOtpMobile("officer@x.nz", "123456", "chal");

        assertThat(issued().getSignedInAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.SECONDS));
        assertThat(issued().getExpiresAt()).isCloseTo(Instant.now().plus(MAX), within(5, ChronoUnit.SECONDS));
    }

    @Test
    void renewingDoesNotExtendIt() {
        Instant signedIn = ago(Duration.ofDays(2));
        holdsRefreshToken(signedIn);

        MobileAuthResponse res = service.refreshMobile("raw");

        assertSameSession(signedIn, res.accessToken());
        assertThat(res.expiresIn()).isEqualTo(900);
    }

    @Test
    void theLastAccessTokenIsCutShort() {
        Instant signedIn = ago(MAX.minusMinutes(5));
        holdsRefreshToken(signedIn);

        MobileAuthResponse res = service.refreshMobile("raw");

        assertThat(res.expiresIn()).isBetween(290L, 300L);
        assertThat(jwt.parse(res.accessToken()).getExpiration().toInstant())
                .isBeforeOrEqualTo(signedIn.plus(MAX));
    }

    /** The token's own expiry is still ahead, as when SESSION_MAX_DAYS has been lowered since. */
    @Test
    void pastTheMaximumItCannotBeRenewed() {
        holdsRefreshToken(ago(MAX.plusMinutes(1)));

        assertThatThrownBy(() -> service.refreshMobile("raw"))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
        verify(refreshRepo, never()).save(any());
    }

    /** With no refresh token sent, so the start can only have come from the access token. */
    @Test
    void switchingEntityDoesNotExtendIt() {
        Instant signedIn = ago(Duration.ofDays(2));

        MobileAuthResponse res = service.switchEntityMobile(principal(signedIn), inB.getId(), null);

        assertSameSession(signedIn, res.accessToken());
    }

    @Test
    void changingYourDetailsDoesNotExtendIt() {
        Instant signedIn = ago(Duration.ofDays(2));
        var response = new MockHttpServletResponse();

        service.reissueSession(officer, principal(signedIn), response);

        assertSameSession(signedIn, response.getCookie(JwtAuthenticationFilter.ACCESS_COOKIE).getValue());
        assertThat(response.getCookie(AuthService.REFRESH_COOKIE).getMaxAge())
                .isBetween(86_390, 86_400);
    }

    @Test
    void theMaximumIsConfigurable_butNotAway() {
        holdsRefreshToken(ago(Duration.ofDays(4)));
        assertThat(service(5).refreshMobile("raw").accessToken()).isNotBlank();

        assertThatThrownBy(() -> service(0)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SESSION_MAX_DAYS");
    }
}
