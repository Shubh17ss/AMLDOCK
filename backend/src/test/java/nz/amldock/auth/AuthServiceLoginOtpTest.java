package nz.amldock.auth;

import nz.amldock.audit.AuditService;
import nz.amldock.auth.otp.OtpPurpose;
import nz.amldock.auth.otp.OtpService;
import nz.amldock.common.exception.ApiException;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * F5: {@code POST /api/auth/otp/request} answers the same for every address, so it can't be used
 * to list which emails have accounts or which of them are disabled. Every answer carries a
 * challenge of the same shape, including where no code went out.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceLoginOtpTest {

    static final String IP = "203.0.113.9";

    @Mock AuthenticationManager authManager;
    @Mock UserRepository users;
    @Mock JwtService jwt;
    @Mock RefreshTokenRepository refreshRepo;
    @Mock AuditService audit;
    @Mock OtpService otp;

    AuthService service;
    final nz.amldock.user.MembershipFixture membershipRows = new nz.amldock.user.MembershipFixture();

    private nz.amldock.user.MembershipService memberships() {
        return new nz.amldock.user.MembershipService(membershipRows.repo, users,
                org.mockito.Mockito.mock(nz.amldock.firm.RealEstateFirmRepository.class));
    }

    @BeforeEach
    void setUp() {
        service = new AuthService(authManager, users, jwt, refreshRepo, audit, otp,
                org.mockito.Mockito.mock(nz.amldock.firm.RealEstateFirmRepository.class), org.mockito.Mockito.mock(nz.amldock.firm.FirmBranchRepository.class),
                memberships(), 7, 3, false, "Lax");
    }

    private User user(Role role, boolean active) {
        User u = new User();
        ReflectionTestUtils.setField(u, "id", 5L);
        u.setEmail("someone@firm.nz");
        u.setRole(role);
        u.setActive(active);
        when(users.findActiveByEmail("someone@firm.nz")).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void unknownEmailSucceedsQuietly() {
        when(users.findActiveByEmail("nobody@firm.nz")).thenReturn(Optional.empty());

        assertThat(service.requestLoginOtp("nobody@firm.nz", IP).challenge()).hasSize(43);
        verifyNoInteractions(otp, audit);
    }

    @Test
    void disabledAccountSucceedsQuietly() {
        user(Role.AGENT, false);

        assertThat(service.requestLoginOtp("someone@firm.nz", IP).challenge()).hasSize(43);
        verifyNoInteractions(otp, audit);
    }

    @Test
    void rootAddressSucceedsQuietly() {
        user(Role.ROOT, true);

        assertThat(service.requestLoginOtp("someone@firm.nz", IP).challenge()).hasSize(43);
        verifyNoInteractions(otp, audit);
    }

    @Test
    void activeAccountGetsACode() {
        User u = user(Role.AGENT, true);

        String real = OtpService.newChallenge();
        when(otp.issueSignIn(u, OtpPurpose.LOGIN, IP)).thenReturn(real);

        assertThat(service.requestLoginOtp("someone@firm.nz", IP).challenge()).isEqualTo(real).hasSize(43);
    }

    @Test
    void perUserThrottleIsNotRevealed() {
        User u = user(Role.AGENT, true);
        doThrow(new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many codes"))
                .when(otp).issueSignIn(u, OtpPurpose.LOGIN, IP);

        assertThat(service.requestLoginOtp("someone@firm.nz", IP).challenge()).hasSize(43);
        verifyNoInteractions(audit);
    }

    @Test
    void otherFailuresStillSurface() {
        User u = user(Role.AGENT, true);
        doThrow(new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "boom"))
                .when(otp).issueSignIn(any(), any(), any());

        assertThatThrownBy(() -> service.requestLoginOtp("someone@firm.nz", IP))
                .isInstanceOf(ApiException.class);
    }
}
