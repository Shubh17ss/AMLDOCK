package nz.amldock.document.uploadlink.dto;

import nz.amldock.document.uploadlink.UploadLinkStatus;

import java.time.Instant;

/**
 * A deal's upload link as its staff see it.
 *
 * @param url only while the link works, and only for someone who may add documents to the deal
 */
public record UploadLinkDto(
        Long id,
        UploadLinkStatus status,
        String url,
        Instant expiresAt,
        int maxFiles,
        int received,
        String createdBy,
        Instant createdAt,
        String emailedTo,
        Instant emailedAt) {}
