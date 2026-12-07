package nz.amldock.announcement;

/** One recipient's email, as the outbox sees it. Same lifecycle as a deal notification. */
public enum AnnouncementDeliveryStatus {
    PENDING,
    IN_PROGRESS,
    SENT,
    FAILED
}
