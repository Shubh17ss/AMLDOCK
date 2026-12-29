package nz.amldock.deal.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.deal.ReasonForPurchase;
import nz.amldock.deal.SourceOfFunds;
import nz.amldock.deal.TransactionType;
import nz.amldock.property.dto.PropertyInput;

import java.math.BigDecimal;

public record CreateDealRequest(
        /**
         * Optional — defaults to the caller's own branch. Agents may only create deals on the
         * branch they are assigned to (DealService.create enforces this), so requiring the
         * client to send back a value it has no freedom over was ceremony.
         */
        Long firmBranchId,
        @NotNull TransactionType transactionType,
        BigDecimal transactionValue,
        @Size(max = 255) String pocName,
        @Size(max = 128) String pocRole,
        @Size(max = 64) String pocPhone,
        @Size(max = 255) @Email String pocEmail,
        /** General broker notes captured in section 4. */
        @Size(max = 4000) String notes,

        /* ---------- section 2: transaction context ---------- */

        @Size(max = 4000) String transactionPurpose,
        Boolean trustInvolved,
        /** How long the client has held the property. Months is the remainder beside years. */
        @PositiveOrZero @Max(200) Integer ownershipTenureYears,
        @PositiveOrZero @Max(11) Integer ownershipTenureMonths,
        /**
         * "NONE" or an ISO alpha-2 code. Null and "" both pass — the question is unanswered
         * until section 3 asks it, and the form sends "" for every field it owns on every save,
         * including the create at the end of section 2. DealService reads either as null.
         */
        @Pattern(regexp = "(NONE|[A-Z]{2})?", message = "Must be 'NONE' or an ISO alpha-2 country code")
        String foreignExposureCountry,

        /* ---------- section 3: client identity ---------- */

        /** Not met face to face. Drives remote identity verification later, not the risk rating. */
        Boolean clientRemote,

        /**
         * Met face to face <em>and</em> their original IDs sighted. Distinct from clientRemote
         * above, which asks only whether they met — and unlike it, this one feeds the risk score.
         */
        Boolean faceToFaceIdVerified,

        /* ---------- section 4: risk and valuation ---------- */

        Boolean redFlagPresent,
        @Size(max = 64) String redFlag,
        @PositiveOrZero BigDecimal valuationMin,
        @PositiveOrZero BigDecimal valuationMax,

        @Valid PropertyInput property,
        @Valid ClientInput client,

        /** Tenure asked and not known yet. True clears any years/months sent beside it. */
        Boolean ownershipTenureTbc,

        /* ---------- a purchase's answers, in place of tenure and reason for selling ---------- */

        SourceOfFunds sourceOfFunds,
        ReasonForPurchase reasonForPurchase
) {}
