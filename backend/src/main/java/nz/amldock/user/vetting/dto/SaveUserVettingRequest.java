package nz.amldock.user.vetting.dto;

import jakarta.validation.constraints.Size;

/**
 * The whole checklist and note, as the dialog holds them. {@code version} is the one they were
 * loaded at; a save based on an older one is refused.
 */
public record SaveUserVettingRequest(
        boolean criminalHistoryChecked,
        boolean qualificationVerified,
        boolean conflictOfInterest,
        boolean metInPerson,
        boolean referencesVerified,
        boolean applicationReviewed,
        boolean otherChecked,
        @Size(max = 500) String otherDetails,
        @Size(max = 10_000) String notes,
        long version
) {}
