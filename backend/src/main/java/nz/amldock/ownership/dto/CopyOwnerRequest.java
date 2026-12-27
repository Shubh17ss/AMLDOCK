package nz.amldock.ownership.dto;

import jakarta.validation.constraints.AssertTrue;

/**
 * An owner to copy onto this deal, with everyone beneath it: either one standing on a deal now
 * ({@code sourceNodeId}) or one as an older verified version of a deal recorded them
 * ({@code sourceVersionNodeId}, the picker's {@code versionNodeId}). Exactly one of the two.
 *
 * <p>Only the id travels: the server reads every value off the source itself, so a copy is exactly
 * what is on file and nothing a client could edit on the way.
 */
public record CopyOwnerRequest(Long sourceNodeId, Long sourceVersionNodeId) {

    @AssertTrue(message = "Give either sourceNodeId or sourceVersionNodeId")
    public boolean isExactlyOneSource() {
        return (sourceNodeId == null) != (sourceVersionNodeId == null);
    }
}
