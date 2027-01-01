package nz.amldock.document.uploadlink.dto;

import nz.amldock.document.uploadlink.UploadLinkStatus;

import java.time.Instant;
import java.util.List;

/**
 * What a customer's upload page shows. Deliberately says nothing about the deal: a link can be
 * forwarded. The names are left out too once the link no longer works.
 */
public record GuestLinkDto(
        UploadLinkStatus status,
        String firmName,
        String requestedBy,
        Instant expiresAt,
        int maxFiles,
        int received,
        long maxBytes,
        List<String> extensions) {}
