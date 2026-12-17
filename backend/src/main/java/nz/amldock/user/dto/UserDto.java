package nz.amldock.user.dto;

import nz.amldock.user.Role;
import nz.amldock.user.UserService;

import java.time.Instant;

/**
 * A user as a member of one reporting entity. Role, firm, branch and {@code active} are that
 * membership's, so an officer serving two entities reads differently in each — see
 * {@link UserService.Member}.
 *
 * <p>{@code existingAccount} is set only on a create response: true when the address already had
 * an account and was added to this entity rather than created, so the UI can say so.
 */
public record UserDto(
        Long id,
        /** The 6-digit User ID: what tells two accounts on one address apart (V78). */
        String publicId,
        String email,
        String fullName,
        Role role,
        Long realEstateFirmId,
        Long firmBranchId,
        boolean active,
        Instant createdAt,
        boolean existingAccount,
        /** The seat this row describes; an account in several branches is listed once per branch. */
        Long membershipId
) {
    public static UserDto from(UserService.Member m) {
        return from(m, false);
    }

    public static UserDto from(UserService.Member m, boolean existingAccount) {
        return new UserDto(m.user().getId(), m.user().getPublicId(), m.user().getEmail(), m.user().getFullName(), m.role(),
                m.firmId(), m.branchId(), m.active(), m.user().getCreatedAt(), existingAccount,
                m.membership() == null ? null : m.membership().getId());
    }
}
