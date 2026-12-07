package nz.amldock.announcement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nz.amldock.common.audit.BaseEntity;

import java.time.Instant;

/** A notice from the platform admin to every active user. See V77__announcement.sql. */
@Entity
@Table(name = "announcement")
public class Announcement extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 150)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_by_name")
    private String createdByName;

    @Column(name = "banner_until")
    private Instant bannerUntil;

    @Column(name = "banner_ended_at")
    private Instant bannerEndedAt;

    @Column(name = "recipient_count", nullable = false)
    private int recipientCount;

    /** Whether the banner is still showing at {@code now}: not ended, and not past its end date. */
    public boolean bannerLive(Instant now) {
        return bannerEndedAt == null && (bannerUntil == null || bannerUntil.isAfter(now));
    }

    public Long getId() { return id; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public String getMessage() { return message; }
    public void setMessage(String v) { this.message = v; }
    public Long getCreatedByUserId() { return createdByUserId; }
    public void setCreatedByUserId(Long v) { this.createdByUserId = v; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String v) { this.createdByName = v; }
    public Instant getBannerUntil() { return bannerUntil; }
    public void setBannerUntil(Instant v) { this.bannerUntil = v; }
    public Instant getBannerEndedAt() { return bannerEndedAt; }
    public void setBannerEndedAt(Instant v) { this.bannerEndedAt = v; }
    public int getRecipientCount() { return recipientCount; }
    public void setRecipientCount(int v) { this.recipientCount = v; }
}
