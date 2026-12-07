package nz.amldock.announcement.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * A notice to every active user.
 *
 * @param bannerUntil when the in-app banner stops showing; null keeps it up until ROOT ends it
 */
public record CreateAnnouncementRequest(
        @NotBlank(message = "Enter a title") @Size(max = 150) String title,
        @NotBlank(message = "Enter a message") @Size(max = 5000) String message,
        Instant bannerUntil
) {}
