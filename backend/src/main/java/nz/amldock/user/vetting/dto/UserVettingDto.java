package nz.amldock.user.vetting.dto;

import nz.amldock.user.vetting.UserVetting;

import java.time.Instant;
import java.util.List;

/** A person's vetting in one reporting entity. Someone never vetted reads as {@link #empty()}. */
public record UserVettingDto(
        boolean criminalHistoryChecked,
        boolean qualificationVerified,
        boolean conflictOfInterest,
        boolean metInPerson,
        boolean referencesVerified,
        boolean applicationReviewed,
        boolean otherChecked,
        String otherDetails,
        String notes,
        Instant notesUpdatedAt,
        String notesUpdatedByName,
        /** Sent back with a save. 0 for a record not yet written, which is also what a new row holds. */
        long version,
        List<UserVettingDocumentDto> documents
) {
    public static UserVettingDto empty() {
        return new UserVettingDto(false, false, false, false, false, false, false,
                null, null, null, null, 0, List.of());
    }

    public static UserVettingDto from(UserVetting v, String notesUpdatedByName,
                                      List<UserVettingDocumentDto> documents) {
        return new UserVettingDto(v.isCriminalHistoryChecked(), v.isQualificationVerified(),
                v.isConflictOfInterest(), v.isMetInPerson(), v.isReferencesVerified(),
                v.isApplicationReviewed(), v.isOtherChecked(), v.getOtherDetails(), v.getNotes(),
                v.getNotesUpdatedAt(), notesUpdatedByName, v.getVersion(), documents);
    }
}
