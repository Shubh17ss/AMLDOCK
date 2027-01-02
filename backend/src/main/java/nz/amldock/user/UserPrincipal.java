package nz.amldock.user;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/** {@code signedInAt} is when the session began; null when the principal did not come from a token. */
public record UserPrincipal(
        Long id,
        String email,
        String passwordHash,
        Role role,
        Long realEstateFirmId,
        Long firmBranchId,
        boolean active,
        Instant signedInAt
) implements UserDetails {

    /** A principal outside any session. */
    public UserPrincipal(Long id, String email, String passwordHash, Role role,
                         Long realEstateFirmId, Long firmBranchId, boolean active) {
        this(id, email, passwordHash, role, realEstateFirmId, firmBranchId, active, null);
    }

    public static UserPrincipal from(User u) {
        return new UserPrincipal(u.getId(), u.getEmail(), u.getPasswordHash(), u.getRole(),
                u.getRealEstateFirmId(), u.getFirmBranchId(), u.isActive());
    }

    /**
     * The branch a register request acts on. The branch specialists (AUDIT, FINANCE) are held to
     * their session's branch whatever was asked for; everyone else's request stands, to be checked
     * against their firm as before.
     */
    public Long pinBranch(Long requestedBranchId) {
        return role.isBranchSpecialist() ? firmBranchId : requestedBranchId;
    }

    /**
     * Whether a record tagged with {@code recordBranchId} is within reach. Firm-wide records (no
     * branch) are; a branch specialist reaches no other branch's.
     */
    public boolean reachesBranch(Long recordBranchId) {
        return !role.isBranchSpecialist() || recordBranchId == null || recordBranchId.equals(firmBranchId);
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() { return passwordHash; }

    @Override
    public String getUsername() { return email; }

    @Override
    public boolean isAccountNonExpired() { return active; }

    @Override
    public boolean isAccountNonLocked() { return active; }

    @Override
    public boolean isCredentialsNonExpired() { return active; }

    @Override
    public boolean isEnabled() { return active; }
}
