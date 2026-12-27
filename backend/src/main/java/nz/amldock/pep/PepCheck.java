package nz.amldock.pep;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * One screening run for one owner: a queue entry until it settles, a history row after. See V79.
 * What it asked and answered is {@link PepCheckFields}; the rest here is the queue.
 */
@Entity
@Table(name = "pep_check")
public class PepCheck extends PepCheckFields {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "deal_id", nullable = false)
    private Long dealId;

    @Column(name = "ownership_node_id", nullable = false)
    private Long ownershipNodeId;

    @Column(columnDefinition = "text")
    private String error;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount = 0;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @PrePersist
    void onCreate() {
        if (getCreatedAt() == null) setCreatedAt(Instant.now());
        if (getStatus() == PepCheckStatus.PENDING && nextAttemptAt == null) nextAttemptAt = getCreatedAt();
    }

    /** Whether this run asked about the same person as {@code subject}. */
    public boolean asked(PepSubject subject) {
        return subject != null && subject.sameAs(new PepSubject(getQueryName(), getQueryDob(), getQueryCountry()));
    }

    public Long getId() { return id; }
    public Long getDealId() { return dealId; }
    public void setDealId(Long dealId) { this.dealId = dealId; }
    public Long getOwnershipNodeId() { return ownershipNodeId; }
    public void setOwnershipNodeId(Long ownershipNodeId) { this.ownershipNodeId = ownershipNodeId; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public int getAttemptCount() { return attemptCount; }
    public void setAttemptCount(int attemptCount) { this.attemptCount = attemptCount; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }
    public Instant getClaimedAt() { return claimedAt; }
    public void setClaimedAt(Instant claimedAt) { this.claimedAt = claimedAt; }
}
