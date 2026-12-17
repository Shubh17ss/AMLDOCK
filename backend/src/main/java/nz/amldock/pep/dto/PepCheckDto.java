package nz.amldock.pep.dto;

import com.fasterxml.jackson.databind.JsonNode;
import nz.amldock.pep.PepCheckStatus;
import nz.amldock.pep.PepTrigger;

import java.time.Instant;
import java.time.LocalDate;

/**
 * One screening run as the PEP tab shows it.
 *
 * <p>{@code error} is never the upstream message. What went wrong talking to OpenSanctions is in
 * the server log; a reviewer is told only that it was an internal error and that they can run the
 * check again.
 */
public record PepCheckDto(
        Long id,
        PepCheckStatus status,
        PepTrigger trigger,
        String requestedBy,
        Instant createdAt,
        Instant completedAt,
        boolean cacheHit,
        String queryName,
        LocalDate queryDob,
        String queryCountry,
        Integer matchCount,
        JsonNode matches,
        String error,
        String overrideBy,
        String overrideNote,
        Instant overrideAt) {
}
