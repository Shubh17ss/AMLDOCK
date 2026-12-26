package nz.amldock.individual;

import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.NodeVerificationStatus;
import nz.amldock.ownership.PersonRole;
import nz.amldock.ownership.StructureSide;
import nz.amldock.pep.PepCheckStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;

/**
 * One owner on one deal, as the CDD registers list them.
 *
 * <p>A person on two deals is two rows, deliberately. The registers answer "who has this branch
 * done diligence on, and against which file", and the file is half the answer — collapsing the
 * duplicates would hide that the same person turned up twice, which is the more interesting fact.
 *
 * <p>{@code nodeId} rather than a person id is the identity here, for the same reason: the row is
 * a node, and a node whose person record has been removed out from under it is still a row the
 * register must show.
 */
public record IndividualRowDto(
        Long nodeId,
        /**
         * What kind of owner this row is. The registers list every type, and without this a trust
         * and the person behind it are two rows that look alike and read very differently.
         */
        NodeType nodeType,
        /** Which party to the deal this owner stands for: the vendor, or the purchaser recorded at close. */
        StructureSide side,
        /** The deal's public id. */
        String dealId,
        String dealReference,
        String propertyAddress,
        String displayName,
        LocalDate dateOfBirth,
        /**
         * ISO 3166-1 alpha-2: where a person lives, or where an entity is incorporated or
         * registered — the country that decides whether the owner is overseas. Null when nobody
         * has been asked.
         */
        String countryOfResidence,
        Set<PersonRole> personRoles,
        NodeVerificationStatus verificationStatus,
        /**
         * When the owner was verified, by either route. Null until somebody verifies them, and
         * the column the CDD Exceptions register dates each exception by.
         *
         * <p>Who granted it is deliberately not here. The registers are lists, and a byline is a
         * fact about one decision - it lives on the owner's Verification tab.
         */
        Instant verifiedAt,
        /**
         * The note recorded with the verification decision. Required for an exception, so the CDD
         * Exceptions register shows why each one was granted. Null when none was written.
         */
        String verificationNotes,
        /**
         * The owner's latest completed PEP check. Filled only for the PEPs register
         * ({@code pepFlagged}); null on every other list, which never asks for it.
         */
        PepSummary pep,
        /**
         * Set when the row is read from a past verified version rather than the live deal: in the
         * owner picker, someone no longer on the deal under this name (the id to read and copy them
         * by); in the Beneficial Owners and Overseas Residents registers, the same; in the exceptions
         * and PEPs registers, a decision the owner no longer shows live.
         * {@code nodeId} is then the live node they were frozen from, which may be gone.
         */
        Long versionNodeId,
        /** The verified version {@code versionNodeId} belongs to. Null with it. */
        Integer versionNo
) {

    /** An owner as they stand on the live deal. */
    public IndividualRowDto(Long nodeId, NodeType nodeType, StructureSide side, String dealId,
                            String dealReference, String propertyAddress, String displayName,
                            LocalDate dateOfBirth, String countryOfResidence, Set<PersonRole> personRoles,
                            NodeVerificationStatus verificationStatus, Instant verifiedAt,
                            String verificationNotes, PepSummary pep) {
        this(nodeId, nodeType, side, dealId, dealReference, propertyAddress, displayName, dateOfBirth,
                countryOfResidence, personRoles, verificationStatus, verifiedAt, verificationNotes, pep, null, null);
    }

    /** The registers that do not show a PEP result. */
    public IndividualRowDto(Long nodeId, NodeType nodeType, StructureSide side, String dealId,
                            String dealReference, String propertyAddress, String displayName,
                            LocalDate dateOfBirth, String countryOfResidence, Set<PersonRole> personRoles,
                            NodeVerificationStatus verificationStatus, Instant verifiedAt,
                            String verificationNotes) {
        this(nodeId, nodeType, side, dealId, dealReference, propertyAddress, displayName, dateOfBirth,
                countryOfResidence, personRoles, verificationStatus, verifiedAt, verificationNotes, null);
    }

    /**
     * One PEP check as the register lists it: FAILED, or OVERRIDDEN to passed with the reviewer's
     * note. The matches themselves stay on the owner's PEP tab, one click away through the deal.
     */
    public record PepSummary(
            Long checkId,
            PepCheckStatus status,
            Instant completedAt,
            Integer matchCount,
            String overrideBy,
            String overrideNote,
            Instant overrideAt) {}
}
