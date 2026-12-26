package nz.amldock.ownership.dto;

import nz.amldock.ownership.NodeVerificationStatus;

import java.time.Instant;

/**
 * One verification granted to a person or entity, on one deal.
 *
 * @param nodeId      the owner on that deal; no longer a live one when {@code versionNo} is set
 * @param versionNo   the verified version this comes from, when the owner is no longer on that deal;
 *                    null when it is the deal's current record
 * @param currentDeal true for the deal the trail was asked from
 * @param canOpen     whether the viewer may open that deal; the client still links to it and
 *                    shows its not-found view when not
 */
public record VerificationTrailEntryDto(
        Long nodeId,
        /** The deal's public id — what the client opens it by. */
        String dealId,
        String dealReference,
        String propertyAddress,
        Long branchId,
        String branchName,
        NodeVerificationStatus verificationStatus,
        Instant verifiedAt,
        String verifiedByName,
        boolean currentDeal,
        boolean canOpen,
        Integer versionNo
) {}
