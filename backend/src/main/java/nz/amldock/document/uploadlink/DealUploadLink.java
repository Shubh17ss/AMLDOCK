package nz.amldock.document.uploadlink;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nz.amldock.common.audit.BaseEntity;

import java.time.Instant;

/** One link a customer can upload documents to a deal with. See V96 for what is stored and why. */
@Entity
@Table(name = "deal_upload_link")
public class DealUploadLink extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "deal_id", nullable = false, updatable = false)
    private Long dealId;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Long createdByUserId;

    @Column(name = "token_nonce", nullable = false, updatable = false, length = 64)
    private String tokenNonce;

    @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "max_files", nullable = false, updatable = false)
    private int maxFiles;

    @Column(name = "received_count", nullable = false)
    private int receivedCount;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "emailed_to", length = 320)
    private String emailedTo;

    @Column(name = "emailed_at")
    private Instant emailedAt;

    protected DealUploadLink() {}

    DealUploadLink(Long dealId, Long createdByUserId, String tokenNonce, String tokenHash,
                   Instant expiresAt, int maxFiles) {
        this.dealId = dealId;
        this.createdByUserId = createdByUserId;
        this.tokenNonce = tokenNonce;
        this.tokenHash = tokenHash;
        this.expiresAt = expiresAt;
        this.maxFiles = maxFiles;
    }

    /** The link's own state. Whether its deal still takes documents is a separate question. */
    UploadLinkStatus status(Instant now) {
        if (receivedCount >= maxFiles) return UploadLinkStatus.FULL;
        if (isStopped()) return UploadLinkStatus.STOPPED;
        return now.isBefore(expiresAt) ? UploadLinkStatus.WORKING : UploadLinkStatus.EXPIRED;
    }

    /** Ended while it could still be used. One replaced after it expired is only expired. */
    boolean isStopped() {
        return endedAt != null && endedAt.isBefore(expiresAt);
    }

    void end(Instant now) {
        if (endedAt == null) endedAt = now;
    }

    void attempted() { attemptCount++; }

    void received() { receivedCount++; }

    void emailed(String to, Instant now) {
        emailedTo = to;
        emailedAt = now;
    }

    void notEmailed() {
        emailedTo = null;
        emailedAt = null;
    }

    public Long getId() { return id; }
    public Long getDealId() { return dealId; }
    public Long getCreatedByUserId() { return createdByUserId; }
    public String getTokenNonce() { return tokenNonce; }
    public String getTokenHash() { return tokenHash; }
    public Instant getExpiresAt() { return expiresAt; }
    public int getMaxFiles() { return maxFiles; }
    public int getReceivedCount() { return receivedCount; }
    public int getAttemptCount() { return attemptCount; }
    public Instant getEndedAt() { return endedAt; }
    public String getEmailedTo() { return emailedTo; }
    public Instant getEmailedAt() { return emailedAt; }
}
