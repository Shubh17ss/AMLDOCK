package nz.amldock.deal.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import nz.amldock.deal.ReasonForPurchase;
import nz.amldock.deal.SourceOfFunds;
import nz.amldock.deal.TransactionType;

import java.math.BigDecimal;

/**
 * All fields nullable: DealService.update writes only what is present, so a partial PATCH
 * leaves everything else alone.
 *
 * <p>Consequence worth knowing: null cannot clear a field. String fields go through
 * DealService.blankToNull, so an explicit {@code ""} is how the form clears one. That is why
 * foreignExposureCountry uses a literal {@code "NONE"} sentinel rather than null.
 *
 * <p>No branch: a deal's branch is decided once, at creation, where it is checked against the
 * creator's scope. Accepting it here let an editor move a deal onto any firm's branch (C-06).
 * A client that still sends {@code firmBranchId} has it ignored.
 */
public record UpdateDealRequest(
        TransactionType transactionType,
        BigDecimal transactionValue,
        @Size(max = 255) String pocName,
        @Size(max = 128) String pocRole,
        @Size(max = 64) String pocPhone,
        @Size(max = 255) String pocEmail,
        @Size(max = 4000) String notes,
        @Size(max = 4000) String transactionPurpose,
        Boolean trustInvolved,
        @PositiveOrZero @Max(200) Integer ownershipTenureYears,
        @PositiveOrZero @Max(11) Integer ownershipTenureMonths,
        Boolean faceToFaceIdVerified,
        /**
         * The individual on the ownership structure who is the point of contact. Only offered
         * once a structure exists, so it never arrives on a create.
         */
        Long keyContactNodeId,
        @Pattern(regexp = "(NONE|[A-Z]{2})?", message = "Must be 'NONE' or an ISO alpha-2 country code")
        String foreignExposureCountry,
        Boolean clientRemote,
        Boolean redFlagPresent,
        @Size(max = 64) String redFlag,
        @PositiveOrZero BigDecimal valuationMin,
        @PositiveOrZero BigDecimal valuationMax,
        /**
         * Tenure asked and not known yet. True clears years and months; false with no figures
         * leaves them as they are. A figure sent without this turns TBC off.
         */
        Boolean ownershipTenureTbc,
        /** A purchase's answers. Null leaves the stored value; there is no "clear" for these. */
        SourceOfFunds sourceOfFunds,
        ReasonForPurchase reasonForPurchase
) {}
