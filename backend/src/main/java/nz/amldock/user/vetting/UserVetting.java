package nz.amldock.user.vetting;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import nz.amldock.common.audit.BaseEntity;

import java.time.Instant;

/**
 * How one reporting entity vetted one person: a checklist, a note, and the documents that hang off
 * it ({@link UserVettingDocument}). One per person per entity, whatever seats they hold there — see
 * V94__user_vetting.sql. Created only by {@link UserVettingRepository#createIfAbsent}.
 */
@Entity
@Table(name = "user_vetting")
public class UserVetting extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "app_user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "real_estate_firm_id", nullable = false, updatable = false)
    private Long realEstateFirmId;

    @Column(name = "criminal_history_checked", nullable = false)
    private boolean criminalHistoryChecked;

    @Column(name = "qualification_verified", nullable = false)
    private boolean qualificationVerified;

    @Column(name = "conflict_of_interest", nullable = false)
    private boolean conflictOfInterest;

    @Column(name = "met_in_person", nullable = false)
    private boolean metInPerson;

    @Column(name = "references_verified", nullable = false)
    private boolean referencesVerified;

    @Column(name = "application_reviewed", nullable = false)
    private boolean applicationReviewed;

    @Column(name = "other_checked", nullable = false)
    private boolean otherChecked;

    /** What "Others" was; set exactly when it is ticked (chk_user_vetting_other). */
    @Column(name = "other_details", length = 500)
    private String otherDetails;

    @Column(columnDefinition = "text")
    private String notes;

    @Column(name = "notes_updated_at")
    private Instant notesUpdatedAt;

    @Column(name = "notes_updated_by_user_id")
    private Long notesUpdatedByUserId;

    @Version
    @Column(nullable = false)
    private long version;

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Long getRealEstateFirmId() { return realEstateFirmId; }
    public boolean isCriminalHistoryChecked() { return criminalHistoryChecked; }
    public void setCriminalHistoryChecked(boolean v) { this.criminalHistoryChecked = v; }
    public boolean isQualificationVerified() { return qualificationVerified; }
    public void setQualificationVerified(boolean v) { this.qualificationVerified = v; }
    public boolean isConflictOfInterest() { return conflictOfInterest; }
    public void setConflictOfInterest(boolean v) { this.conflictOfInterest = v; }
    public boolean isMetInPerson() { return metInPerson; }
    public void setMetInPerson(boolean v) { this.metInPerson = v; }
    public boolean isReferencesVerified() { return referencesVerified; }
    public void setReferencesVerified(boolean v) { this.referencesVerified = v; }
    public boolean isApplicationReviewed() { return applicationReviewed; }
    public void setApplicationReviewed(boolean v) { this.applicationReviewed = v; }
    public boolean isOtherChecked() { return otherChecked; }
    public String getOtherDetails() { return otherDetails; }
    /** Ticks "Others" with what it was, or unticks it when null. */
    public void setOther(String details) {
        this.otherChecked = details != null;
        this.otherDetails = details;
    }
    public String getNotes() { return notes; }
    public void setNotes(String v) { this.notes = v; }
    public Instant getNotesUpdatedAt() { return notesUpdatedAt; }
    public void setNotesUpdatedAt(Instant v) { this.notesUpdatedAt = v; }
    public Long getNotesUpdatedByUserId() { return notesUpdatedByUserId; }
    public void setNotesUpdatedByUserId(Long v) { this.notesUpdatedByUserId = v; }
    public long getVersion() { return version; }
}
