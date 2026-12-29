package nz.amldock.user;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The write half of a self-service email change, once {@link UserProfileService} has seen both codes.
 *
 * <p>A bean of its own so that its transaction opens only after the codes are checked: Spring's
 * {@code @Transactional} is proxy-based, and a method called from inside {@link UserProfileService}
 * would not get one.
 */
@Component
class VerifiedEmailChange {

    private final UserRepository users;
    private final UserService userService;
    private final AuditService audit;

    VerifiedEmailChange(UserRepository users, UserService userService, AuditService audit) {
        this.users = users;
        this.userService = userService;
        this.audit = audit;
    }

    /**
     * Moves the account and ends every session it holds. The address is the whole credential, so
     * whoever signed in with the old one must not stay in (audit findings 17 and 19).
     */
    @Transactional
    User apply(Long userId, String newEmail) {
        User u = users.findByIdForUpdate(userId)
                .orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
        // Checked again, not just at request time: somebody else can claim the address inside the
        // code's ten minutes. Without this the collision surfaces as a unique-index violation, a 500.
        assertAvailable(newEmail, userId);

        String previousEmail = u.getEmail();
        u.setEmail(newEmail);
        userService.endSessions(u);
        audit.record(AuditAction.USER_EMAIL_CHANGED, "User", userId,
                "Email changed from " + previousEmail + " to " + newEmail + " (verified)");
        return u;
    }

    void assertAvailable(String email, Long selfId) {
        if (users.existsActiveByEmailAndIdNot(email, selfId)) {
            throw new BadRequestException("That email address is already in use");
        }
    }
}
