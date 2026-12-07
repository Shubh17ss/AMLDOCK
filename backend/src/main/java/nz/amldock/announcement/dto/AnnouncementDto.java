package nz.amldock.announcement.dto;

import java.time.Instant;

/**
 * One announcement as the console's history shows it.
 *
 * @param bannerStatus LIVE, ENDED (by ROOT) or EXPIRED (past its end date)
 */
public record AnnouncementDto(
        Long id,
        String title,
        String message,
        String createdByName,
        Instant createdAt,
        Instant bannerUntil,
        Instant bannerEndedAt,
        String bannerStatus,
        int recipientCount,
        long sent,
        long pending,
        long failed
) {}
