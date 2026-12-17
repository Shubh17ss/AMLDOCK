package nz.amldock.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import nz.amldock.user.Role;

/**
 * Users are passwordless — they sign in with email + OTP, so no password is set at creation.
 * (ROOT is seeded separately with a password and is not created through this endpoint.)
 */
public record CreateUserRequest(
        @NotBlank @Email String email,
        @NotBlank String fullName,
        @NotNull Role role,
        /** Required for firm- and branch-level roles. */
        Long realEstateFirmId,
        /** Required for branch-level roles; must be null for firm-level roles. */
        Long firmBranchId,
        /**
         * When only switched-off accounts hold {@code email}: the one (numeric id) this is, coming
         * back. One of the accounts {@code POST /users/email-matches} listed. See V78.
         */
        Long reactivateUserId,
        /** When only switched-off accounts hold {@code email}: this is someone new, give them a new account. */
        Boolean asNewUser
) {
    /** A create that names no earlier account: refused with a 409 if the creator can see one. */
    public CreateUserRequest(String email, String fullName, Role role, Long realEstateFirmId, Long firmBranchId) {
        this(email, fullName, role, realEstateFirmId, firmBranchId, null, null);
    }

    public boolean wantsNewUser() {
        return Boolean.TRUE.equals(asNewUser);
    }
}
