package nz.amldock.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nz.amldock.common.audit.BaseEntity;

@Entity
@Table(name = "app_user")
public class User extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * How the holder signs in — not the account's identity. Several accounts may share one, but at
     * most one of them active (uq_app_user_active_email_lower, V78).
     */
    @Column(nullable = false)
    private String email;

    /** The 6-digit User ID: shown and searched by, never reused. See {@link UserPublicIds}. */
    @Column(name = "public_id", nullable = false, updatable = false, length = 6)
    private String publicId;

    /** Only ROOT has a password (password + OTP login). All other roles are passwordless (email + OTP). */
    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private Role role;

    @Column(name = "real_estate_firm_id")
    private Long realEstateFirmId;

    @Column(name = "firm_branch_id")
    private Long firmBranchId;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    /**
     * Carried in every access token as {@code tv}. Bumping it ends every access token already
     * issued to this user (JwtAuthenticationFilter rejects a mismatch). See UserService.endSessions.
     */
    @Column(name = "token_version", nullable = false)
    private int tokenVersion;

    public Long getId() { return id; }
    public String getPublicId() { return publicId; }
    public void setPublicId(String publicId) { this.publicId = publicId; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }
    public Long getRealEstateFirmId() { return realEstateFirmId; }
    public void setRealEstateFirmId(Long realEstateFirmId) { this.realEstateFirmId = realEstateFirmId; }
    public Long getFirmBranchId() { return firmBranchId; }
    public void setFirmBranchId(Long firmBranchId) { this.firmBranchId = firmBranchId; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public int getTokenVersion() { return tokenVersion; }
    public void bumpTokenVersion() { this.tokenVersion++; }
}
