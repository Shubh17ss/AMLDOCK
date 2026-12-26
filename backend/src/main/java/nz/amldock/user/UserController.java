package nz.amldock.user;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.auth.AuthService;
import nz.amldock.auth.dto.AuthResponse;
import nz.amldock.email.EmailChangeNotice;
import nz.amldock.user.dto.BulkCreateUsersRequest;
import nz.amldock.user.dto.ChangePasswordRequest;
import nz.amldock.user.dto.CreateUserRequest;
import nz.amldock.user.dto.EmailMatchDto;
import nz.amldock.user.dto.EmailMatchRequest;
import nz.amldock.user.dto.EmailChangeRequest;
import nz.amldock.user.dto.EmailChangeVerifyRequest;
import nz.amldock.user.dto.ResetPasswordRequest;
import nz.amldock.user.dto.UpdateProfileRequest;
import nz.amldock.user.dto.UpdateUserRequest;
import nz.amldock.user.dto.UserDto;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/users")
public class UserController {

    /**
     * User management is ROOT's and level 1's: compliance officers, support officers and senior
     * managers, each within their own reporting entity (UserService holds that line). Mirrored by
     * USER_MANAGER_ROLES in frontend/src/auth/roles.js.
     */
    private static final String USER_MANAGER_ROLES =
            "hasAnyRole('ROOT','AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER')";

    private final UserService users;
    private final UserProfileService profile;
    private final AuthService auth;
    private final AuditService audit;
    private final UserOnboarding onboarding;
    private final EmailChangeNotice emailChangeNotice;

    public UserController(UserService users, UserProfileService profile, AuthService auth,
                          AuditService audit, UserOnboarding onboarding,
                          EmailChangeNotice emailChangeNotice) {
        this.users = users;
        this.profile = profile;
        this.auth = auth;
        this.audit = audit;
        this.onboarding = onboarding;
        this.emailChangeNotice = emailChangeNotice;
    }

    @GetMapping
    @PreAuthorize(USER_MANAGER_ROLES)
    public List<UserDto> list(@AuthenticationPrincipal UserPrincipal principal,
                              @RequestParam(required = false) Long firmId,
                              @RequestParam(required = false) Long branchId) {
        return users.findVisible(principal, firmId, branchId).stream().map(UserDto::from).toList();
    }

    /**
     * {@code firmId} picks the entity ROOT sees the user in; ignored for everyone else.
     * {@code membershipId} picks the seat when the user holds several in that entity.
     */
    @GetMapping("/{id}")
    @PreAuthorize(USER_MANAGER_ROLES)
    public UserDto get(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id,
                       @RequestParam(required = false) Long firmId,
                       @RequestParam(required = false) Long membershipId) {
        return UserDto.from(users.findVisibleById(principal, id, firmId, membershipId));
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public UserDto create(@AuthenticationPrincipal UserPrincipal principal,
                          @Valid @RequestBody CreateUserRequest req) {
        UserService.Created created = users.create(principal, req);
        onboard(created);
        return UserDto.from(created.member(), created.existingAccount());
    }

    /**
     * The switched-off accounts already on an address, that onboarding it could bring back (V78).
     * The client asks this before a create and, if any come back, lets the creator choose between
     * reactivating one and onboarding someone new. POST so the address stays out of URLs and logs.
     */
    @PostMapping("/email-matches")
    @PreAuthorize("isAuthenticated()")
    public List<EmailMatchDto> emailMatches(@AuthenticationPrincipal UserPrincipal principal,
                                            @Valid @RequestBody EmailMatchRequest req) {
        return users.emailMatches(principal, req.email(), req.realEstateFirmId());
    }

    /**
     * At most {@link UserService#MAX_BULK_ROWS} rows per call; who may import is checked first.
     * All-or-nothing: the service throws before anything commits if any row is invalid. Only once
     * every user is in does each get the same audit row and onboarding email as a manual add —
     * sent here, after the service's transaction, so a rolled-back import emails nobody.
     */
    @PostMapping("/bulk")
    @PreAuthorize("isAuthenticated()")
    public List<UserDto> createBulk(@AuthenticationPrincipal UserPrincipal principal,
                                    @RequestBody BulkCreateUsersRequest req) {
        List<UserService.Created> created = users.createBulk(principal, req);
        created.forEach(this::onboard);
        return created.stream().map(c -> UserDto.from(c.member(), c.existingAccount())).toList();
    }

    /** Audit and email one newly added member. UserOnboarding swallows send failures. */
    private void onboard(UserService.Created created) {
        UserService.Member m = created.member();
        User u = m.user();
        if (created.existingAccount()) {
            audit.record(AuditAction.USER_ADDED_TO_ENTITY, "User", u.getId(),
                    "Added existing user " + MembershipService.label(u) + " to reporting entity " + m.firmId()
                            + " as " + m.role());
            onboarding.sendAddedToEntity(u, m.firmId(), m.branchId(), m.role());
        } else {
            audit.record(AuditAction.USER_CREATED, "User", u.getId(),
                    "Created user " + MembershipService.label(u) + " with role " + m.role());
            onboarding.sendWelcome(u, m.firmId(), m.branchId());
        }
    }

    /** {@code firmId} picks the entity ROOT edits the user in; see UserService.update. */
    @PatchMapping("/{id}")
    @PreAuthorize(USER_MANAGER_ROLES)
    public UserDto update(@AuthenticationPrincipal UserPrincipal principal,
                          @PathVariable Long id, @RequestParam(required = false) Long firmId,
                          @RequestParam(required = false) Long membershipId,
                          @RequestBody UpdateUserRequest req,
                          HttpServletResponse response) {
        // Read before the update, because the service mutates the managed entities in place —
        // after the call these would report the new values and every comparison below would be false.
        UserService.Member existing = users.findVisibleById(principal, id,
                req.realEstateFirmId() != null ? req.realEstateFirmId() : firmId, membershipId);
        Role before = existing.role();
        Long branchBefore = existing.branchId();
        // The seats the account holds here, so a role change that folds some away (going up to
        // firm level takes every branch seat with it) can say so in the trail.
        Set<Long> seatsBefore = seatIds(id, existing.firmId());
        boolean wasActive = existing.active();
        String previousEmail = existing.user().getEmail();
        int tokenVersionBefore = existing.user().getTokenVersion();

        UserService.Member m = users.update(principal, id, firmId, membershipId, req);
        User u = m.user();
        // The edit ended the user's sessions (role or branch changed). If that user is the caller,
        // which only ROOT editing themselves can reach, give this browser a fresh session rather
        // than signing them out.
        if (u.getTokenVersion() != tokenVersionBefore && id.equals(principal.id())) {
            auth.reissueSession(u, principal, response);
        }
        audit.record(AuditAction.USER_UPDATED, "User", u.getId(),
                "Updated user " + MembershipService.label(u));
        if (m.role() != before || !Objects.equals(m.branchId(), branchBefore)) {
            Set<Long> seatsAfter = seatIds(id, m.firmId());
            long folded = seatsBefore.stream().filter(sid -> !seatsAfter.contains(sid)).count();
            audit.record(AuditAction.ROLE_CHANGED, "User", u.getId(),
                    "Role changed from " + seatLabel(before, branchBefore) + " to "
                            + seatLabel(m.role(), m.branchId())
                            + (folded == 0 ? "" : "; " + folded + " other seat" + (folded == 1 ? "" : "s")
                                    + " in this reporting entity removed"));
        }
        if (m.active() != wasActive) {
            String where = m.firmId() == null ? "" : " in reporting entity " + m.firmId();
            audit.record(m.active() ? AuditAction.USER_ACTIVATED : AuditAction.USER_DEACTIVATED,
                    "User", u.getId(),
                    (m.active() ? "Activated " : "Deactivated ") + MembershipService.label(u) + where);
        }
        // An administrative email change skips the verification a self-service one goes through,
        // so it is named differently in the trail — the two are not the same act and should not
        // read as though they were. See UserProfileService for the verified path.
        if (!u.getEmail().equalsIgnoreCase(previousEmail)) {
            audit.record(AuditAction.USER_EMAIL_SET_BY_ADMIN, "User", u.getId(),
                    "Email changed from " + previousEmail + " to " + u.getEmail() + " without verification");
            emailChangeNotice.notifyPreviousAddress(previousEmail, u.getFullName(), u.getEmail());
        }
        return UserDto.from(m);
    }

    private Set<Long> seatIds(Long userId, Long firmId) {
        if (firmId == null) return Set.of();
        return users.seatsIn(userId, firmId).stream().map(FirmMembership::getId).collect(Collectors.toSet());
    }

    private static String seatLabel(Role role, Long branchId) {
        return role + (branchId == null ? " (whole reporting entity)" : " (branch " + branchId + ")");
    }

    /** Off-boarding, like suspending: ROOT and level 1 only. */
    @DeleteMapping("/{id}")
    @PreAuthorize(USER_MANAGER_ROLES)
    public ResponseEntity<Void> delete(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       @RequestParam(required = false) Long firmId,
                                       @RequestParam(required = false) Long membershipId) {
        User u = users.findById(id);
        users.delete(principal, id, firmId, membershipId);
        audit.record(AuditAction.USER_DELETED, "User", id, "Deleted user " + MembershipService.label(u));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/reset-password")
    @PreAuthorize("hasRole('ROOT')")
    public ResponseEntity<Void> resetPassword(@AuthenticationPrincipal UserPrincipal principal,
                                              @PathVariable Long id,
                                              @Valid @RequestBody ResetPasswordRequest req,
                                              HttpServletResponse response) {
        // Revokes every refresh token the target holds (see UserService.resetPassword).
        users.resetPassword(id, req.newPassword());
        audit.record(AuditAction.USER_PASSWORD_RESET, "User", id, "Password reset by admin");
        if (id.equals(principal.id())) {
            // Resetting your own account: keep this browser signed in on a fresh session.
            auth.reissueSession(users.findById(id), principal, response);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/me/change-password")
    public ResponseEntity<Void> changeMyPassword(@AuthenticationPrincipal UserPrincipal principal,
                                                 @Valid @RequestBody ChangePasswordRequest req,
                                                 HttpServletResponse response) {
        // Revokes every refresh token this user holds, including any stolen one...
        users.changeOwnPassword(principal.id(), req.currentPassword(), req.newPassword());
        audit.record(AuditAction.USER_PASSWORD_CHANGED, "User", principal.id(), "Password changed");
        // ...then issues this browser a fresh session. Must come after the revoke, or it would be
        // revoked with the rest.
        auth.reissueSession(users.findById(principal.id()), principal, response);
        return ResponseEntity.noContent().build();
    }

    /* ---------- your own account ---------- */
    // No @PreAuthorize on any of these: the subject is always the caller, so there is no scope to
    // check and a role list here could only be wrong. Every authenticated role reaches them —
    // agents and admins included, who until now could not edit their own name at all because
    // PATCH /{id} is manager-only. AUDIT is the exception, stopped before it arrives by
    // AuditReadOnlyFilter, which refuses that role every non-GET in the product.

    /**
     * Changes your own name.
     *
     * <p>Returns the refreshed session rather than a {@code UserDto}, because the name is carried in
     * the access token's claims and shown from {@code /auth/me} — handing back the same shape the
     * client already holds its identity in saves it a second round trip to find out what it just did.
     */
    @PatchMapping("/me")
    public AuthResponse updateMyProfile(@AuthenticationPrincipal UserPrincipal principal,
                                        @Valid @RequestBody UpdateProfileRequest req,
                                        HttpServletResponse response) {
        User u = profile.updateOwnName(principal.id(), req.fullName());
        return auth.reissueSession(u, principal, response);
    }

    /**
     * Asks to move to a new email address. Sends a code there and changes nothing yet.
     *
     * <p>204 whether or not the address is reachable — we have no way to know at this point, and
     * saying more would turn this into an oracle for which addresses exist elsewhere.
     */
    @PostMapping("/me/email-change")
    public ResponseEntity<Void> requestEmailChange(@AuthenticationPrincipal UserPrincipal principal,
                                                   @Valid @RequestBody EmailChangeRequest req) {
        profile.requestEmailChange(principal.id(), req.newEmail());
        return ResponseEntity.noContent().build();
    }

    /**
     * Confirms the code from the new address and completes the move.
     *
     * <p>The session is re-issued because the account's identity has just changed underneath the
     * token the caller is holding — see {@code AuthService.reissueSession}.
     */
    @PostMapping("/me/email-change/verify")
    public AuthResponse verifyEmailChange(@AuthenticationPrincipal UserPrincipal principal,
                                          @Valid @RequestBody EmailChangeVerifyRequest req,
                                          HttpServletResponse response) {
        User u = profile.verifyEmailChange(principal.id(), req.code());
        return auth.reissueSession(u, principal, response);
    }
}
