package nz.amldock.pep;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;

/** One screening run for one owner: a queue entry until it settles, a history row after. See V79. */
@Entity
@Table(name = "pep_check")
public class PepCheck {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "deal_id", nullable = false)
    private Long dealId;

    @Column(name = "ownership_node_id", nullable = false)
    private Long ownershipNodeId;

    @Column(name = "beneficial_owner_id")
    private Long beneficialOwnerId;

    @Column(name = "query_name", nullable = false, length = 512)
    private String queryName;

    @Column(name = "query_dob", nullable = false)
    private LocalDate queryDob;

    @Column(name = "query_country", nullable = false, length = 8)
    private String queryCountry;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PepCheckStatus status = PepCheckStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 16)
    private PepTrigger trigger;

    @Column(name = "requested_by_user_id")
    private Long requestedByUserId;

    @Column(name = "cache_hit", nullable = false)
    private boolean cacheHit = false;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String matches;

    @Column(name = "match_count")
    private Integer matchCount;

    @Column(columnDefinition = "text")
    private String error;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount = 0;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "override_by_user_id")
    private Long overrideByUserId;

    @Column(name = "override_note", columnDefinition = "text")
    private String overrideNote;

    @Column(name = "override_at")
    private Instant overrideAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
        if (status == PepCheckStatus.PENDING && nextAttemptAt == null) nextAttemptAt = createdAt;
    }

    /** Whether this run asked about the same person as {@code subject}. */
    public boolean asked(PepSubject subject) {
        return subject != null && subject.sameAs(new PepSubject(queryName, queryDob, queryCountry));
    }

    public Long getId() { return id; }
    public Long getDealId() { return dealId; }
    public void setDealId(Long dealId) { this.dealId = dealId; }
    public Long getOwnershipNodeId() { return ownershipNodeId; }
    public void setOwnershipNodeId(Long ownershipNodeId) { this.ownershipNodeId = ownershipNodeId; }
    public Long getBeneficialOwnerId() { return beneficialOwnerId; }
    public void setBeneficialOwnerId(Long beneficialOwnerId) { this.beneficialOwnerId = beneficialOwnerId; }
    public String getQueryName() { return queryName; }
    public void setQueryName(String queryName) { this.queryName = queryName; }
    public LocalDate getQueryDob() { return queryDob; }
    public void setQueryDob(LocalDate queryDob) { this.queryDob = queryDob; }
    public String getQueryCountry() { return queryCountry; }
    public void setQueryCountry(String queryCountry) { this.queryCountry = queryCountry; }
    public PepCheckStatus getStatus() { return status; }
    public void setStatus(PepCheckStatus status) { this.status = status; }
    public PepTrigger getTrigger() { return trigger; }
    public void setTrigger(PepTrigger trigger) { this.trigger = trigger; }
    public Long getRequestedByUserId() { return requestedByUserId; }
    public void setRequestedByUserId(Long requestedByUserId) { this.requestedByUserId = requestedByUserId; }
    public boolean isCacheHit() { return cacheHit; }
    public void setCacheHit(boolean cacheHit) { this.cacheHit = cacheHit; }
    public String getMatches() { return matches; }
    public void setMatches(String matches) { this.matches = matches; }
    public Integer getMatchCount() { return matchCount; }
    public void setMatchCount(Integer matchCount) { this.matchCount = matchCount; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public int getAttemptCount() { return attemptCount; }
    public void setAttemptCount(int attemptCount) { this.attemptCount = attemptCount; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }
    public Instant getClaimedAt() { return claimedAt; }
    public void setClaimedAt(Instant claimedAt) { this.claimedAt = claimedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
    public Long getOverrideByUserId() { return overrideByUserId; }
    public void setOverrideByUserId(Long overrideByUserId) { this.overrideByUserId = overrideByUserId; }
    public String getOverrideNote() { return overrideNote; }
    public void setOverrideNote(String overrideNote) { this.overrideNote = overrideNote; }
    public Instant getOverrideAt() { return overrideAt; }
    public void setOverrideAt(Instant overrideAt) { this.overrideAt = overrideAt; }
}
