package nz.amldock.auth.otp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nz.amldock.common.audit.BaseEntity;

import java.time.Instant;

@Entity
@Table(name = "otp_code")
public class OtpCode extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "code_hash", nullable = false)
    private String codeHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OtpPurpose purpose;

    @Column(nullable = false)
    private int attempts = 0;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    /**
     * The address this code was sent to, when that is not the user's current one.
     *
     * <p>Null for LOGIN and ADMIN_LOGIN, which always mail {@code user.getEmail()} — the destination
     * is implied and storing it would only be a second copy to keep honest.
     *
     * <p>Not null for {@link OtpPurpose#EMAIL_CHANGE}, and load-bearing there: it binds the code to
     * the address it was issued for. Without it a code mailed to one address would authorise a move
     * to any other, which is the whole attack the verification is meant to stop.
     */
    @Column(name = "target_email", length = 255)
    private String targetEmail;

    /**
     * SHA-256 of the challenge handed to whoever asked for this sign-in code. Only a guess that
     * carries the challenge can find the code, so nobody else's guesses count against it. Null for
     * {@link OtpPurpose#EMAIL_CHANGE}, whose caller is already signed in.
     */
    @Column(name = "challenge_hash", length = 64)
    private String challengeHash;

    /** The network a sign-in code was asked for from. Null for {@link OtpPurpose#EMAIL_CHANGE}. */
    @Column(name = "requester", length = 64)
    private String requester;

    public boolean isConsumed() { return consumedAt != null; }
    public boolean isExpired() { return Instant.now().isAfter(expiresAt); }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getCodeHash() { return codeHash; }
    public void setCodeHash(String codeHash) { this.codeHash = codeHash; }
    public OtpPurpose getPurpose() { return purpose; }
    public void setPurpose(OtpPurpose purpose) { this.purpose = purpose; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
    public String getTargetEmail() { return targetEmail; }
    public void setTargetEmail(String targetEmail) { this.targetEmail = targetEmail; }
    public String getChallengeHash() { return challengeHash; }
    public void setChallengeHash(String challengeHash) { this.challengeHash = challengeHash; }
    public String getRequester() { return requester; }
    public void setRequester(String requester) { this.requester = requester; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public Instant getConsumedAt() { return consumedAt; }
    public void setConsumedAt(Instant consumedAt) { this.consumedAt = consumedAt; }
}
