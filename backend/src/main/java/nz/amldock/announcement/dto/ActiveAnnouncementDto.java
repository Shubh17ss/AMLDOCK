package nz.amldock.announcement.dto;

import java.time.Instant;

/** A live banner as every signed-in user sees it: only what the banner shows. */
public record ActiveAnnouncementDto(Long id, String title, String message, Instant createdAt) {}
