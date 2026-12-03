package nz.amldock.beneficialowner;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealStatus;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.document.IdSide;
import nz.amldock.document.ocr.ExtractedField;
import nz.amldock.document.ocr.ExtractedIdFields;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.OwnershipNode;
import nz.amldock.ownership.OwnershipService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How scanned IDs become people.
 *
 * <p>The behaviour worth guarding is the rule that a document never chooses whose evidence it is:
 * the person is decided at upload and extraction only fills them in. Everything else follows from
 * that — including the deliberate absence of any merging.
 */
@ExtendWith(MockitoExtension.class)
class BeneficialOwnerServiceTest {

    static final Long DEAL_ID = 1L;
    static final Long BRANCH_ID = 10L;
    static final Long FIRM_ID = 100L;
    static final Long OWNER_ID = 50L;

    @Mock BeneficialOwnerRepository owners;
    @Mock DealBeneficialOwnerRepository links;
    @Mock DealRepository deals;
    @Mock DocumentRepository documents;
    @Mock FirmBranchRepository branches;
    @Mock OwnershipService ownership;
    @Mock DealLifecycleService lifecycle;

    BeneficialOwnerService service;

    Deal deal;

    @BeforeEach
    void setUp() {
        service = new BeneficialOwnerService(owners, links, deals, documents, branches, ownership,
                lifecycle, new ObjectMapper());

        deal = new Deal();
        deal.setFirmBranchId(BRANCH_ID);
        // Extraction is held back from a signed-off deal (C-13); NEW is where scans normally land.
        deal.setStatus(DealStatus.NEW);
        FirmBranch branch = new FirmBranch();
        branch.setRealEstateFirmId(FIRM_ID);

        lenient().when(deals.findById(DEAL_ID)).thenReturn(Optional.of(deal));
        lenient().when(branches.findById(BRANCH_ID)).thenReturn(Optional.of(branch));
        lenient().when(owners.save(any())).thenAnswer(i -> i.getArgument(0));
        // Every scan here names a person on its own deal unless a test says otherwise.
        lenient().when(links.existsById(any())).thenReturn(true);
        lenient().when(ownership.attachExtractedIndividual(anyLong(), any(), anyString(), any(), any()))
                .thenReturn(new OwnershipNode());
    }

    /* ---------- creation at upload ---------- */

    @Test
    void confirmingAScanCreatesThePersonBeforeAnythingIsRead() {
        // The individual must exist from upload, not from a successful extraction — a card
        // Textract cannot read is still evidence that someone was presented.
        service.createProvisional(document("licence-front.jpg", DocumentType.NZ_DRIVER_LICENCE));

        ArgumentCaptor<BeneficialOwner> saved = ArgumentCaptor.forClass(BeneficialOwner.class);
        verify(owners).save(saved.capture());
        assertThat(saved.getValue().getFullName()).isNull();
        assertThat(saved.getValue().getDateOfBirth()).isNull();
        assertThat(saved.getValue().getReviewStatus()).isEqualTo(ReviewStatus.UNREVIEWED);
        assertThat(saved.getValue().getRealEstateFirmId()).isEqualTo(FIRM_ID);

        verify(links).save(any(DealBeneficialOwner.class));
        verify(ownership).attachExtractedIndividual(
                eq(DEAL_ID), any(), anyString(), eq(null), eq("NZ_DRIVER_LICENCE"));
    }

    @Test
    void anUnreadPersonIsNamedAfterTheirScan() {
        // ownership_node.display_name is NOT NULL, and naming the node after the file keeps it
        // traceable to its evidence in a way "Unknown" would not.
        service.createProvisional(document("blurry-licence.jpg", DocumentType.NZ_DRIVER_LICENCE));

        ArgumentCaptor<String> displayName = ArgumentCaptor.forClass(String.class);
        verify(ownership).attachExtractedIndividual(
                anyLong(), any(), displayName.capture(), any(), any());
        assertThat(displayName.getValue()).contains("blurry-licence.jpg");
    }

    /* ---------- extraction fills the person in ---------- */

    @Test
    void extractionFillsTheOwnerTheScanAlreadyBelongsTo() {
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields("Anna Eriksson", LocalDate.of(1974, 8, 12), LocalDate.of(2030, 4, 15), "0.950"));

        assertThat(owner.getFullName()).isEqualTo("Anna Eriksson");
        assertThat(owner.getDateOfBirth()).isEqualTo(LocalDate.of(1974, 8, 12));
        assertThat(owner.getIdExpiryDate()).isEqualTo(LocalDate.of(2030, 4, 15));
        verify(ownership).refreshExtractedIndividual(
                eq(OWNER_ID), eq("Anna Eriksson"), eq(LocalDate.of(1974, 8, 12)));
    }

    /** todo.md: a date of birth read off the card lands on the individual's own Date of birth. */
    @Test
    void aReadDateOfBirthReachesTheIndividualsNode() {
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields(null, LocalDate.of(1985, 3, 12), null, "0.950"));

        verify(ownership).refreshExtractedIndividual(eq(OWNER_ID), any(), eq(LocalDate.of(1985, 3, 12)));
    }

    @Test
    void theIdNumberAndTypeAreRecordedOnTheIndividualsNode() {
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));
        when(ownership.recordExtractedIdDocument(OWNER_ID, "NZ_DRIVER_LICENCE", "DL123456", false))
                .thenReturn(true);

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT), withNumber("DL123456", "0.940"));

        verify(ownership).recordExtractedIdDocument(OWNER_ID, "NZ_DRIVER_LICENCE", "DL123456", false);
        assertThat(owner.getExtractionConfidence()).contains("idNumber");
    }

    @Test
    void aBetterReadNumberReplacesAnEarlierOcrOne() {
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        owner.setExtractionConfidence("{\"idNumber\":0.700}");
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.BACK), withNumber("DL123456", "0.950"));

        verify(ownership).recordExtractedIdDocument(OWNER_ID, "NZ_DRIVER_LICENCE", "DL123456", true);
    }

    /** No stored OCR confidence means the number on the node was typed by hand: never replace it. */
    @Test
    void aHandEnteredNumberIsNotReplaced() {
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT), withNumber("DL123456", "0.990"));

        verify(ownership).recordExtractedIdDocument(OWNER_ID, "NZ_DRIVER_LICENCE", "DL123456", false);
    }

    @Test
    void theBackOfACardDoesNotEraseWhatTheFrontRead() {
        // A licence back typically reads nothing. Front and back arrive in either order, so
        // neither may assume it went first.
        BeneficialOwner owner = existing(OWNER_ID, "Anna Eriksson", LocalDate.of(1974, 8, 12), null);
        owner.setExtractionConfidence("{\"fullName\":0.950,\"dateOfBirth\":0.950,\"expiryDate\":null}");
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.BACK), fields(null, null, null, null));

        assertThat(owner.getFullName()).isEqualTo("Anna Eriksson");
        assertThat(owner.getDateOfBirth()).isEqualTo(LocalDate.of(1974, 8, 12));
    }

    @Test
    void theBackFillsAGapTheFrontLeft() {
        BeneficialOwner owner = existing(OWNER_ID, "Anna Eriksson", LocalDate.of(1974, 8, 12), null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.BACK),
                fields(null, null, LocalDate.of(2030, 4, 15), "0.800"));

        assertThat(owner.getIdExpiryDate()).isEqualTo(LocalDate.of(2030, 4, 15));
    }

    @Test
    void extractionIsAnUpdateOnlyAndNeverCreatesAPerson() {
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields("Anna Eriksson", LocalDate.of(1974, 8, 12), null, "0.950"));

        verify(owners, never()).save(any());
        verify(links, never()).save(any());
        verify(ownership, never()).attachExtractedIndividual(anyLong(), any(), anyString(), any(), any());
    }

    @Test
    void aScanWhoseOwnerVanishedMidExtractionIsDropped() {
        // The broker can delete a scan while Textract is still reading it.
        when(owners.findById(OWNER_ID)).thenReturn(Optional.empty());

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields("Anna Eriksson", LocalDate.of(1974, 8, 12), null, "0.950"));

        verify(ownership, never()).refreshExtractedIndividual(anyLong(), any(), any());
    }

    @Test
    void aDocumentWithNoOwnerIsIgnored() {
        service.applyExtraction(scan(null, null),
                fields("Anna Eriksson", LocalDate.of(1974, 8, 12), null, "0.950"));

        verify(owners, never()).findById(any());
    }

    @Test
    void extractionNeverReachesAPersonOnAnotherDeal() {
        // A scan naming someone from elsewhere (planted before upload checked it) must not
        // rewrite that person's identity.
        BeneficialOwner victim = existing(OWNER_ID, "Victim Name", LocalDate.of(1980, 1, 1), null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(victim));
        when(links.existsById(any())).thenReturn(false);

        service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields("Someone Else", LocalDate.of(1990, 5, 5), LocalDate.of(2031, 1, 1), "0.990"));

        assertThat(victim.getFullName()).isEqualTo("Victim Name");
        assertThat(victim.getDateOfBirth()).isEqualTo(LocalDate.of(1980, 1, 1));
        assertThat(victim.getIdExpiryDate()).isNull();
        verify(ownership, never()).refreshExtractedIndividual(anyLong(), any(), any());
    }

    /* ---------- held back once signed off (security audit C-13) ---------- */

    @Test
    void aLateReadingNeverRewritesAVerifiedDealsOwner() {
        // The race: the scan was still queued, or retrying, when compliance verified the deal.
        for (DealStatus s : java.util.EnumSet.of(DealStatus.VERIFIED, DealStatus.CLOSED)) {
            deal.setStatus(s);
            BeneficialOwner owner = existing(OWNER_ID, "Jane Smith", LocalDate.of(1980, 1, 1), null);
            when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

            boolean applied = service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                    fields("Jane Smyth", LocalDate.of(1990, 5, 5), LocalDate.of(2031, 1, 1), "0.990"));

            assertThat(applied).as("on %s", s).isFalse();
            assertThat(owner.getFullName()).isEqualTo("Jane Smith");
            assertThat(owner.getDateOfBirth()).isEqualTo(LocalDate.of(1980, 1, 1));
            assertThat(owner.getIdExpiryDate()).isNull();
        }
        verify(ownership, never()).refreshExtractedIndividual(anyLong(), any(), any());
    }

    @Test
    void aReviewerVerifiedOwnerIsLeftAsTheyVerifiedThem() {
        deal.setStatus(DealStatus.REVIEW);
        BeneficialOwner owner = existing(OWNER_ID, "Jane Smith", null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));
        when(ownership.isVerifiedIndividual(OWNER_ID)).thenReturn(true);

        boolean applied = service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields("Jane Smyth", LocalDate.of(1990, 5, 5), null, "0.990"));

        assertThat(applied).isFalse();
        assertThat(owner.getFullName()).isEqualTo("Jane Smith");
        assertThat(owner.getDateOfBirth()).isNull();
        verify(ownership, never()).refreshExtractedIndividual(anyLong(), any(), any());
    }

    @Test
    void anUnverifiedOwnerUnderReviewIsStillFilledIn() {
        deal.setStatus(DealStatus.REVIEW);
        BeneficialOwner owner = existing(OWNER_ID, null, null, null);
        when(owners.findById(OWNER_ID)).thenReturn(Optional.of(owner));

        boolean applied = service.applyExtraction(scan(OWNER_ID, IdSide.FRONT),
                fields("Anna Eriksson", LocalDate.of(1974, 8, 12), null, "0.950"));

        assertThat(applied).isTrue();
        assertThat(owner.getFullName()).isEqualTo("Anna Eriksson");
    }

    /* ---------- no merging, ever ---------- */

    @Test
    void twoDocumentsReadingAsTheSamePersonStayTwoPeople() {
        // The previous round merged these on an exact name + date-of-birth match. It no longer
        // does: a different card is a different individual, and deciding otherwise is a
        // judgement rather than an extraction result. Asserted so it cannot regress quietly.
        BeneficialOwner first = existing(OWNER_ID, "Anna Eriksson", LocalDate.of(1974, 8, 12), null);
        BeneficialOwner second = existing(51L, null, null, null);
        when(owners.findById(51L)).thenReturn(Optional.of(second));

        service.applyExtraction(scan(51L, IdSide.FRONT),
                fields("Anna Eriksson", LocalDate.of(1974, 8, 12), null, "0.950"));

        // The second person is filled in on their own terms and the first is untouched.
        assertThat(second.getFullName()).isEqualTo("Anna Eriksson");
        assertThat(first.getFullName()).isEqualTo("Anna Eriksson");
        verify(owners, never()).deleteById(anyLong());
        // Nothing looked at who else is on the deal, because nothing needed to.
        verify(links, never()).findAllByDealIdOrderByCreatedAtAsc(anyLong());
    }

    /* ---------- fill-or-improve ---------- */

    @Test
    void aGapIsFilledWhateverTheConfidence() {
        assertThat(BeneficialOwnerService.shouldWrite(
                null, null, ExtractedField.of("X", new BigDecimal("0.100")))).isTrue();
    }

    @Test
    void onlyAStrictlyBetterReadingDisplacesAValue() {
        BigDecimal stored = new BigDecimal("0.900");
        assertThat(BeneficialOwnerService.shouldWrite(
                "old", stored, ExtractedField.of("new", new BigDecimal("0.950")))).isTrue();
        assertThat(BeneficialOwnerService.shouldWrite(
                "old", stored, ExtractedField.of("new", new BigDecimal("0.900")))).isFalse();
        assertThat(BeneficialOwnerService.shouldWrite(
                "old", stored, ExtractedField.of("new", new BigDecimal("0.100")))).isFalse();
    }

    @Test
    void anUnmeasuredReadingNeverDisplacesAMeasuredOne() {
        // Without a number to compare, "different" is not evidence of "better".
        assertThat(BeneficialOwnerService.shouldWrite(
                "old", new BigDecimal("0.900"), ExtractedField.of("new", null))).isFalse();
    }

    @Test
    void nothingReadMeansNothingWritten() {
        assertThat(BeneficialOwnerService.shouldWrite(
                "old", new BigDecimal("0.900"), ExtractedField.empty())).isFalse();
    }

    /* ---------- removal ---------- */

    @Test
    void removingOneSideOfACardKeepsThePerson() {
        // They were still presented, and the remaining image still evidences them.
        linkedOnThisDeal(4L);
        when(documents.findAllByBeneficialOwnerIdAndStatus(OWNER_ID, DocumentStatus.ACTIVE))
                .thenReturn(List.of(scan(OWNER_ID, IdSide.BACK)));

        service.removeIfOrphaned(DEAL_ID, OWNER_ID);

        verify(owners, never()).deleteById(anyLong());
        verify(ownership, never()).removeExtractedIndividual(anyLong());
    }

    @Test
    void removingTheLastScanRemovesThePerson() {
        linkedOnThisDeal(4L);
        when(documents.findAllByBeneficialOwnerIdAndStatus(OWNER_ID, DocumentStatus.ACTIVE))
                .thenReturn(List.of());

        service.removeIfOrphaned(DEAL_ID, OWNER_ID);

        verify(ownership).removeExtractedIndividual(OWNER_ID);
        verify(links).deleteAllByBeneficialOwnerId(OWNER_ID);
        verify(owners).deleteById(OWNER_ID);
    }

    @Test
    void aDocumentThatNeverHadAnOwnerRemovesNothing() {
        service.removeIfOrphaned(DEAL_ID, null);

        verify(owners, never()).deleteById(anyLong());
    }

    @Test
    void aPersonOnAnotherDealIsNeverRemovedByThisDealsScan() {
        // The cross-firm deletion the audit found: a scan naming someone else's individual,
        // then deleted, used to take that individual with it.
        when(links.findById(any())).thenReturn(Optional.empty());

        service.removeIfOrphaned(DEAL_ID, OWNER_ID);

        verify(ownership, never()).removeExtractedIndividual(anyLong());
        verify(links, never()).deleteAllByBeneficialOwnerId(anyLong());
        verify(owners, never()).deleteById(anyLong());
    }

    @Test
    void aHandAddedPersonIsNotRemovedWithAScan() {
        // Added on the ownership tree with no source scan: they leave the way they came.
        linkedOnThisDeal(null);

        service.removeIfOrphaned(DEAL_ID, OWNER_ID);

        verify(ownership, never()).removeExtractedIndividual(anyLong());
        verify(owners, never()).deleteById(anyLong());
    }

    private void linkedOnThisDeal(Long sourceDocumentId) {
        when(links.findById(any()))
                .thenReturn(Optional.of(new DealBeneficialOwner(DEAL_ID, OWNER_ID, sourceDocumentId)));
    }

    /* ---------- release on deal deletion ---------- */

    @Test
    void deletingADealRemovesAPersonLeftOnNoOtherDeal() {
        when(links.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID))
                .thenReturn(List.of(new DealBeneficialOwner(DEAL_ID, OWNER_ID, 4L)));
        when(links.countByBeneficialOwnerId(OWNER_ID)).thenReturn(0L);

        service.releaseFromDeal(DEAL_ID);

        verify(links).deleteAllByDealId(DEAL_ID);
        verify(owners).deleteById(OWNER_ID);
    }

    @Test
    void deletingADealKeepsAPersonWhoAppearsOnAnother() {
        when(links.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID))
                .thenReturn(List.of(new DealBeneficialOwner(DEAL_ID, OWNER_ID, 4L)));
        when(links.countByBeneficialOwnerId(OWNER_ID)).thenReturn(1L);

        service.releaseFromDeal(DEAL_ID);

        verify(links).deleteAllByDealId(DEAL_ID);
        verify(owners, never()).deleteById(anyLong());
    }

    @Test
    void countsAreTakenAfterTheLinksAreActuallyGone() {
        when(links.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID))
                .thenReturn(List.of(new DealBeneficialOwner(DEAL_ID, OWNER_ID, 4L)));
        when(links.countByBeneficialOwnerId(OWNER_ID)).thenReturn(0L);

        service.releaseFromDeal(DEAL_ID);

        // Without the flush the count would still see the rows just deleted and every person
        // would look busy, so nothing would ever be cleaned up.
        InOrder order = inOrder(links);
        order.verify(links).deleteAllByDealId(DEAL_ID);
        order.verify(links).flush();
        order.verify(links).countByBeneficialOwnerId(OWNER_ID);
    }

    @Test
    void aDealWithNoPeopleTouchesNothing() {
        when(links.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID)).thenReturn(List.of());

        service.releaseFromDeal(DEAL_ID);

        verify(links, never()).deleteAllByDealId(anyLong());
        verify(owners, never()).deleteById(anyLong());
    }

    @Test
    void nameNormalisationCollapsesWhitespaceButKeepsCase() {
        assertThat(BeneficialOwnerService.normaliseName("  Anna   Maria  Eriksson "))
                .isEqualTo("Anna Maria Eriksson");
        assertThat(BeneficialOwnerService.normaliseName("   ")).isNull();
        assertThat(BeneficialOwnerService.normaliseName(null)).isNull();
    }

    /* ---------- fixtures ---------- */

    private static Document document(String filename, DocumentType type) {
        Document d = new Document();
        d.setDealId(DEAL_ID);
        d.setOriginalFilename(filename);
        d.setDocumentType(type);
        return d;
    }

    private static Document scan(Long ownerId, IdSide side) {
        Document d = document("licence.jpg", DocumentType.NZ_DRIVER_LICENCE);
        d.setBeneficialOwnerId(ownerId);
        d.setIdSide(side);
        return d;
    }

    private static ExtractedIdFields fields(String name, LocalDate dob, LocalDate expiry, String confidence) {
        BigDecimal c = confidence == null ? null : new BigDecimal(confidence);
        return new ExtractedIdFields(
                ExtractedField.of(name, c),
                ExtractedField.of(dob, c),
                ExtractedField.of(expiry, c),
                "raw text");
    }

    private static ExtractedIdFields withNumber(String number, String confidence) {
        return new ExtractedIdFields(
                ExtractedField.empty(), ExtractedField.empty(), ExtractedField.empty(),
                ExtractedField.of(number, new BigDecimal(confidence)), null, "raw text");
    }

    private static BeneficialOwner existing(Long id, String name, LocalDate dob, LocalDate expiry) {
        BeneficialOwner o = new BeneficialOwner();
        // id is generated by the database, so there is no setter to call.
        ReflectionTestUtils.setField(o, "id", id);
        o.setRealEstateFirmId(FIRM_ID);
        o.setFullName(name);
        o.setDateOfBirth(dob);
        o.setIdExpiryDate(expiry);
        return o;
    }
}
