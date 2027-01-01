package nz.amldock.eiv;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** One remote identity check link for one owner, and what came of it. See V93 and V95. */
@Entity
@Table(name = "eiv_check")
public class EivCheck {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "deal_id", nullable = false)
    private Long dealId;

    @Column(name = "ownership_node_id", nullable = false)
    private Long ownershipNodeId;

    @Column(name = "subject_name", nullable = false, length = 512)
    private String subjectName;

    @Column(name = "subject_dob")
    private LocalDate subjectDob;

    @Column(name = "requested_by_user_id", nullable = false)
    private Long requestedByUserId;

    @Column(name = "remote_id", nullable = false)
    private UUID remoteId;

    @Column(name = "link_url", length = 1024)
    private String linkUrl;

    @Column(name = "link_expires_at", nullable = false)
    private Instant linkExpiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private EivCheckStatus status = EivCheckStatus.PENDING;

    @Column(length = 32)
    private String outcome;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private List<String> reasons;

    @Column(name = "detected_id_type", length = 32)
    private String detectedIdType;

    @Column(name = "liveness_score")
    private Double livenessScore;

    @Column(name = "face_match_score")
    private Double faceMatchScore;

    @Column(name = "face_match_band", length = 16)
    private String faceMatchBand;

    @Column(name = "consent_version", length = 64)
    private String consentVersion;

    @Column(name = "consented_at")
    private Instant consentedAt;

    @Column(name = "id_verification", nullable = false, length = 16)
    private String idVerification = "PENDING";

    @Column(name = "document_id")
    private Long documentId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "emailed_to", length = 320)
    private String emailedTo;

    @Column(name = "emailed_at")
    private Instant emailedAt;

    @Column(name = "remote_open", nullable = false)
    private boolean remoteOpen = true;

    @Column(name = "next_poll_at", nullable = false)
    private Instant nextPollAt;

    @Column(name = "failed_polls", nullable = false)
    private int failedPolls;

    protected EivCheck() {}

    EivCheck(Long dealId, Long ownershipNodeId, String subjectName, LocalDate subjectDob, Long requestedByUserId,
             EivClient.Link link, Instant now) {
        this.dealId = dealId;
        this.ownershipNodeId = ownershipNodeId;
        this.subjectName = subjectName;
        this.subjectDob = subjectDob;
        this.requestedByUserId = requestedByUserId;
        this.remoteId = link.id();
        this.linkUrl = link.url();
        this.linkExpiresAt = link.expiresAt();
        this.createdAt = now;
        this.nextPollAt = now;
    }

    void record(EivClient.Result result) {
        outcome = result.outcome();
        reasons = result.reasons();
        detectedIdType = result.detectedIdType();
        livenessScore = result.livenessScore();
        faceMatchScore = result.faceMatchScore();
        faceMatchBand = result.faceMatchBand();
        consentVersion = result.consentVersion();
        consentedAt = result.consentedAt();
        completedAt = result.completedAt();
    }

    /** Ends the check here. The link goes, and the EIV service is next asked to erase its copy. */
    void settle(EivCheckStatus settled, Instant now) {
        status = settled;
        linkUrl = null;
        nextPollAt = now;
        failedPolls = 0;
    }

    void emailed(String to, Instant at) {
        emailedTo = to;
        emailedAt = at;
    }

    /** The message never went, so the link may be emailed again. */
    void notEmailed() {
        emailedTo = null;
        emailedAt = null;
    }

    void erasedRemotely() { remoteOpen = false; }
    void setDocumentId(Long documentId) { this.documentId = documentId; }
    void setNextPollAt(Instant at) { this.nextPollAt = at; }
    void setFailedPolls(int failedPolls) { this.failedPolls = failedPolls; }

    public Long getId() { return id; }
    public Long getDealId() { return dealId; }
    public Long getOwnershipNodeId() { return ownershipNodeId; }
    public String getSubjectName() { return subjectName; }
    public LocalDate getSubjectDob() { return subjectDob; }
    public Long getRequestedByUserId() { return requestedByUserId; }
    public UUID getRemoteId() { return remoteId; }
    public String getLinkUrl() { return linkUrl; }
    public Instant getLinkExpiresAt() { return linkExpiresAt; }
    public EivCheckStatus getStatus() { return status; }
    public String getOutcome() { return outcome; }
    public List<String> getReasons() { return reasons; }
    public String getDetectedIdType() { return detectedIdType; }
    public Double getLivenessScore() { return livenessScore; }
    public Double getFaceMatchScore() { return faceMatchScore; }
    public String getFaceMatchBand() { return faceMatchBand; }
    public String getConsentVersion() { return consentVersion; }
    public Instant getConsentedAt() { return consentedAt; }
    public String getIdVerification() { return idVerification; }
    public Long getDocumentId() { return documentId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getCompletedAt() { return completedAt; }
    public String getEmailedTo() { return emailedTo; }
    public Instant getEmailedAt() { return emailedAt; }
    public boolean isRemoteOpen() { return remoteOpen; }
    public Instant getNextPollAt() { return nextPollAt; }
    public int getFailedPolls() { return failedPolls; }
}
