package nz.amldock.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import nz.amldock.auth.dto.AuthResponse;
import nz.amldock.auth.dto.LoginRequest;
import nz.amldock.auth.dto.MobileAuthResponse;
import nz.amldock.auth.dto.MobileLogoutRequest;
import nz.amldock.auth.dto.MobileRefreshRequest;
import nz.amldock.auth.dto.OtpChallengeResponse;
import nz.amldock.auth.dto.OtpRequestRequest;
import nz.amldock.auth.dto.OtpVerifyRequest;
import nz.amldock.auth.dto.SwitchEntityRequest;
import nz.amldock.user.UserPrincipal;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    /* ---------- email + OTP login (all roles except ROOT) ---------- */

    @PostMapping("/otp/request")
    public OtpChallengeResponse requestOtp(@Valid @RequestBody OtpRequestRequest req, HttpServletRequest request) {
        // The same answer whether or not the email has an account (see AuthService.requestLoginOtp).
        return auth.requestLoginOtp(req.email(), request.getRemoteAddr());
    }

    @PostMapping("/otp/verify")
    public AuthResponse verifyOtp(@Valid @RequestBody OtpVerifyRequest req, HttpServletResponse response) {
        return auth.verifyLoginOtp(req.email(), req.code(), req.challenge(), response);
    }

    /* ---------- ROOT password + OTP login (dedicated route) ---------- */

    @PostMapping("/admin/login")
    public OtpChallengeResponse adminLogin(@Valid @RequestBody LoginRequest req, HttpServletRequest request) {
        return auth.adminLogin(req.email(), req.password(), request.getRemoteAddr());
    }

    @PostMapping("/admin/verify")
    public AuthResponse adminVerify(@Valid @RequestBody OtpVerifyRequest req, HttpServletResponse response) {
        return auth.adminVerify(req.email(), req.code(), req.challenge(), response);
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(HttpServletRequest request, HttpServletResponse response) {
        String raw = readCookie(request, AuthService.REFRESH_COOKIE);
        return auth.refresh(raw, response);
    }

    @PostMapping("/logout")
    public void logout(@AuthenticationPrincipal UserPrincipal principal,
                       HttpServletRequest request, HttpServletResponse response) {
        String raw = readCookie(request, AuthService.REFRESH_COOKIE);
        Long userId = principal == null ? null : principal.id();
        auth.logout(raw, userId, response);
    }

    /**
     * Moves this session into another reporting entity the caller belongs to. Re-issues the
     * cookies, so everything after it is authorised as a member of that entity.
     */
    @PostMapping("/switch-entity")
    public AuthResponse switchEntity(@AuthenticationPrincipal UserPrincipal principal,
                                     @Valid @RequestBody SwitchEntityRequest req,
                                     HttpServletRequest request, HttpServletResponse response) {
        return auth.switchEntity(principal, req.membershipId(),
                readCookie(request, AuthService.REFRESH_COOKIE), response);
    }

    /* ---------- native mobile app: tokens in the body, no cookies ---------- */

    @PostMapping("/mobile/switch-entity")
    public MobileAuthResponse switchEntityMobile(@AuthenticationPrincipal UserPrincipal principal,
                                                 @Valid @RequestBody SwitchEntityRequest req) {
        return auth.switchEntityMobile(principal, req.membershipId(), req.refreshToken());
    }

    @PostMapping("/mobile/otp/verify")
    public MobileAuthResponse verifyOtpMobile(@Valid @RequestBody OtpVerifyRequest req) {
        return auth.verifyLoginOtpMobile(req.email(), req.code(), req.challenge());
    }

    @PostMapping("/mobile/refresh")
    public MobileAuthResponse refreshMobile(@Valid @RequestBody MobileRefreshRequest req) {
        return auth.refreshMobile(req.refreshToken());
    }

    @PostMapping("/mobile/logout")
    public ResponseEntity<Void> logoutMobile(@AuthenticationPrincipal UserPrincipal principal,
                                             @Valid @RequestBody(required = false) MobileLogoutRequest req) {
        Long userId = principal == null ? null : principal.id();
        auth.logoutMobile(req == null ? null : req.refreshToken(), userId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public AuthResponse me(@AuthenticationPrincipal UserPrincipal principal) {
        return auth.me(principal);
    }

    private String readCookie(HttpServletRequest req, String name) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) {
            if (name.equals(c.getName())) return c.getValue();
        }
        return null;
    }
}
