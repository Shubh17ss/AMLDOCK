package nz.amldock.ownership.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.NodeVerificationStatus;
import nz.amldock.ownership.NomineeStatus;
import nz.amldock.ownership.TrustHoldingComplexity;
import nz.amldock.ownership.TrustType;
import nz.amldock.ownership.PersonRole;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

public record CreateNodeRequest(
        @NotNull NodeType nodeType,
        @NotBlank String displayName,

        LocalDate dateOfBirth,
        String idDocumentType,
        String idDocumentNumber,
        String idDocumentCountry,

        String businessNumber,
        String companyNumber,
        LocalDate incorporationDate,
        String registeredOffice,

        String trustName,
        Long trustDeedDocumentId,
        String settlorName,

        /* ---- entity fields, shared where the question is the same (V35, V37) ---- */
        /** Country of incorporation, or jurisdiction for a type that is not incorporated. */
        String jurisdictionCountry,
        Boolean companyHasConstitution,
        /** Nominee director/shareholder, or nominee limited partner. YES raises risk to HIGH. */
        NomineeStatus nomineeStatus,
        /** TRUE raises the deal to HIGH risk. */
        Boolean companyComplexOwnership,
        Boolean companyPersonalAssets,
        Boolean companyNewDeveloper,

        /* ---- trust (V36) ---- */
        TrustType trustType,
        Boolean trustDiscretionary,
        /** EXTENSIVE_DIVERSE_PORTFOLIO raises the deal to HIGH risk. */
        TrustHoldingComplexity trustHoldingComplexity,

        /** Where an entity says its money comes from. Not the person-level field. */
        String sourceOfFunds,
        /**
         * Share of the property, 0.00 – 100.00. Only meaningful for a node at the top of the
         * chain; cleared by the server the moment the node gains an owner above it.
         */
        @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal propertyPercentage,

        String extraJson,

        /** Every capacity this individual holds on this deal. Null is read as none. */
        Set<PersonRole> personRoles,
        String reference,
        /** Free-text notes on the node. The create dialog has always shown this field; until
         *  V34 the request had nowhere to put it and it was silently discarded. */
        String notes,

        /**
         * Where verification stands the moment the node is created. Null leaves the column at its
         * default, which is what every caller but one wants.
         *
         * <p>The owner picker used to send it when copying an individual already cleared on another
         * deal. It now copies them through {@code /nodes/copy}, which also carries who verified them
         * and when; a status given here has neither. No new
         * privilege — {@code UpdateNodeRequest} has always carried this field, and the roles allowed
         * to create a node are exactly the roles allowed to patch it.
         */
        NodeVerificationStatus verificationStatus,

        /**
         * Copy the documents of this existing individual onto the new node.
         *
         * <p>For a caller that sends the details itself; the owner picker uses {@code /nodes/copy},
         * which brings the documents too. The caller must be able to read that deal; the service checks, because the URL this
         * arrives on only speaks for the deal being added to.
         *
         * <p>Each document is copied to a new object under a new key. Sharing the source key would
         * mean either deal deleting the other one's evidence.
         */
        Long copyDocumentsFromNodeId,

        /**
         * Details for the person behind an INDIVIDUAL. The person record itself is created by
         * the service — an individual always has one — so this only fills it in.
         */
        @Valid PersonPatch person
) {}
