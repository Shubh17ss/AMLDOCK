package nz.amldock.pep;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.MappedSuperclass;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;

/**
 * What one screening run asked, what it answered and what a reviewer made of it. Shared by the live
 * run ({@link PepCheck}) and the copy a verified version keeps
 * ({@link nz.amldock.deal.version.DealVersionPepCheck}). See {@link nz.amldock.deal.DealFields}.
 */
@MappedSuperclass
public abstract class PepCheckFields {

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
