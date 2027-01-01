package nz.amldock.eiv.dto;

import nz.amldock.eiv.EivCheckStatus;

import java.time.Instant;
import java.util.List;

/**
 * @param linkUrl        only while it works, and only for someone who may send links on this deal
 * @param outcome        MATCH, REVIEW, NO_MATCH or ALTERNATIVE_REQUESTED, once completed
 * @param idVerification always PENDING: nothing checks the ID with its issuer yet
 * @param documentId     the report, unless it has been deleted since
 * @param emailedTo      where AMLDOCK emailed the link, or null if it has not
 */
public record EivCheckDto(
        Long id,
        EivCheckStatus status,
        String subjectName,
        String requestedBy,
        Instant createdAt,
        String linkUrl,
        Instant linkExpiresAt,
        Instant completedAt,
        String outcome,
        List<String> reasons,
        String detectedIdType,
        Double livenessScore,
        Double faceMatchScore,
        String faceMatchBand,
        Instant consentedAt,
        String idVerification,
        Long documentId,
        String emailedTo,
        Instant emailedAt) {}
