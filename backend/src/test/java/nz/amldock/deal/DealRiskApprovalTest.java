package nz.amldock.deal;

import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.audit.AuditAction;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.beneficialowner.BeneficialOwnerService;
import nz.amldock.client.ClientRepository;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.deal.access.DealUserRepository;
import nz.amldock.deal.dto.RiskAssessmentDto;
import nz.amldock.dealnote.DealNoteRepository;
import nz.amldock.dealnote.DealNoteService;
import nz.amldock.document.DocumentRepository;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.ownership.OwnershipNodeRepository;
import nz.amldock.ownership.OwnershipStructureRepository;
import nz.amldock.property.PropertyRepository;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Approving a risk, and manually overriding one.
 *
 * <p>Three rules are worth holding here because each of them is a thing the UI merely asks for
 * politely and the server has to actually enforce: approval is refused while a contributing
 * question is unanswered, an override withdraws an approval, and an override is an override
 * whatever band it names — including the one the engine already arrived at.
 */
@ExtendWith(MockitoExtension.class)
class DealRiskApprovalTest {

    static final Long DEAL_ID = 1L;
    static final Long BRANCH_ID = 10L;
    static final Long FIRM_ID = 1L;

    @Mock DealRepository deals;
    @Mock PropertyRepository properties;
    @Mock ClientRepository clients;
    @Mock FirmBranchRepository branches;
    @Mock RealEstateFirmRepository firms;
    @Mock UserRepository users;
    @Mock DealNoteRepository dealNotes;
    @Mock DocumentRepository documents;
    @Mock BeneficialOwnerService beneficialOwners;
    @Mock BeneficialOwnerRepository people;
    @Mock OwnershipStructureRepository structures;
    @Mock OwnershipNodeRepository nodes;
    @Mock nz.amldock.audit.AuditService audit;
    @Mock nz.amldock.ownership.OwnershipEdgeRepository edges;
    @Mock nz.amldock.ownership.OwnershipService ownership;
    @Mock nz.amldock.notification.DealNotificationEnqueuer notifier;
    @Mock nz.amldock.deal.version.DealVersionService versions;
    @Mock nz.amldock.deal.sale.DealSaleUnitRepository saleUnits;

    final ScopeStatusGuard scope = mock(ScopeStatusGuard.class);
    DealService service;
    Deal deal;

    final UserPrincipal complianceOfficer = new UserPrincipal(
            5L, "amlco@firm.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_ID, BRANCH_ID, true);
    final UserPrincipal agent = new UserPrincipal(
            7L, "agent@firm.com", null, Role.AGENT, FIRM_ID, BRANCH_ID, true);

    @BeforeEach
    void setUp() {
        service = new DealService(deals, properties, clients, branches, firms, users,
                new DealLifecycleService(mock(DealUserRepository.class), scope),
                new DealNoteService(dealNotes, documents, users),
                beneficialOwners, new DealRiskService(deals, structures, nodes, people, edges, audit),
                ownership, audit, notifier, versions, saleUnits,
                org.mockito.Mockito.mock(nz.amldock.deal.readiness.VerificationReadinessService.class),
                org.mockito.Mockito.mock(nz.amldock.deal.monitoring.TransactionMonitoringService.class),
                org.mockito.Mockito.mock(nz.amldock.document.storage.StoredFileReaper.class));

        FirmBranch branch = new FirmBranch();
        branch.setRealEstateFirmId(FIRM_ID);
        branch.setActive(true);
        ReflectionTestUtils.setField(branch, "id", BRANCH_ID);
        lenient().when(branches.findById(BRANCH_ID)).thenReturn(Optional.of(branch));

        deal = new Deal();
        ReflectionTestUtils.setField(deal, "id", DEAL_ID);
        deal.setReference("DEAL-2026-0001");
        deal.setStatus(DealStatus.REVIEW);
        deal.setFirmBranchId(BRANCH_ID);
        deal.setCreatedByUserId(agent.id());
        deal.setRiskRating(RiskRating.LOW);
        lenient().when(deals.findById(DEAL_ID)).thenReturn(Optional.of(deal));

        lenient().when(structures.findSubjectOf(any())).thenReturn(Optional.empty());
        lenient().when(people.findAllById(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());

        asUser(complianceOfficer);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    /* ---------- approval ---------- */

    @Test
    void approvalIsRefusedWhileAnythingIsUnanswered() {
        // Nothing answered at all: three deal-level questions outstanding.
        assertThatThrownBy(() -> service.approveRisk(DEAL_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("3 still outstanding");

        assertThat(deal.isRiskApproved()).isFalse();
    }

    @Test
    void aFullyAnsweredDealCanBeApproved() {
        answerEverything();

        RiskAssessmentDto dto = service.approveRisk(DEAL_ID);

        assertThat(dto.approved()).isTrue();
        assertThat(dto.complete()).isTrue();
        assertThat(deal.isRiskApproved()).isTrue();
        assertThat(deal.getRiskApprovedByUserId()).isEqualTo(complianceOfficer.id());
        assertThat(deal.getRiskApprovedAt()).isNotNull();
        verify(audit).record(eq(AuditAction.DEAL_RISK_APPROVED), eq("Deal"), eq(DEAL_ID),
                anyString());
    }

    @Test
    void anAgentMayNotApproveARisk() {
        answerEverything();
        asUser(agent);

        assertThatThrownBy(() -> service.approveRisk(DEAL_ID))
                .isInstanceOf(ForbiddenException.class);
    }

    /** Audit finding 32: a deactivated branch's records are read-only, its risk ratings included. */
    @Test
    void neitherApprovalNorOverrideOnADeactivatedBranchsDeal() {
        answerEverything();
        org.mockito.Mockito.doThrow(new nz.amldock.common.exception.ApiException(
                org.springframework.http.HttpStatus.CONFLICT, "Branch A is deactivated")).when(scope).assertBranchWritable(BRANCH_ID);

        assertThatThrownBy(() -> service.approveRisk(DEAL_ID)).hasMessageContaining("is deactivated");
        assertThatThrownBy(() -> service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Known PEP"))
                .hasMessageContaining("is deactivated");

        assertThat(deal.isRiskApproved()).isFalse();
        assertThat(deal.getRiskRating()).isEqualTo(RiskRating.LOW);
        assertThat(deal.getRiskOverriddenByUserId()).isNull();
        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    /* ---------- overriding ---------- */

    @Test
    void anOverridePinsTheBandAndRecordsWhy() {
        answerEverything();   // scores 0, so the calculated band is LOW

        RiskAssessmentDto dto = service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Known PEP");

        assertThat(dto.rating()).isEqualTo(RiskRating.HIGH);
        assertThat(dto.calculatedRating()).isEqualTo(RiskRating.LOW);
        assertThat(dto.source()).isEqualTo(RiskRatingSource.OVERRIDE);
        assertThat(dto.overrideComment()).isEqualTo("Known PEP");
        verify(audit).record(eq(AuditAction.DEAL_RISK_OVERRIDDEN), eq("Deal"), eq(DEAL_ID),
                contains("Known PEP"));
    }

    @Test
    void anOverrideIsStampedWithWhoSetItAndWhen() {
        // A comment with no byline reads as the deal saying something about itself rather than a
        // named person taking a decision, which is the whole point of allowing an override.
        answerEverything();

        RiskAssessmentDto dto = service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Known PEP");

        assertThat(deal.getRiskOverriddenByUserId()).isEqualTo(complianceOfficer.id());
        assertThat(deal.getRiskOverriddenAt()).isNotNull();
        assertThat(dto.overriddenAt()).isEqualTo(deal.getRiskOverriddenAt());
    }

    @Test
    void anOverrideWithdrawsAnApproval() {
        answerEverything();
        service.approveRisk(DEAL_ID);
        assertThat(deal.isRiskApproved()).isTrue();

        service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Known PEP");

        assertThat(deal.isRiskApproved()).isFalse();
        assertThat(deal.getRiskApprovedByUserId()).isNull();
        assertThat(deal.getRiskApprovedAt()).isNull();
    }

    @Test
    void choosingTheCalculatedBandIsStillAnOverride() {
        // A reviewer who pins a deal to the band the engine already reached is agreeing with it
        // deliberately, on the record, with a reason. Treating that as "never mind" — flipping
        // back to DERIVED and deleting the comment, the author and the timestamp — leaves the
        // file saying nobody ever made a decision. The intent is identical either way; only the
        // value differs, and the value is not what makes something an override.
        answerEverything();                                   // the calculated band is LOW
        service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Known PEP");

        RiskAssessmentDto dto = service.overrideRisk(DEAL_ID, RiskRating.LOW, "PEP check cleared");

        assertThat(dto.source()).isEqualTo(RiskRatingSource.OVERRIDE);
        assertThat(dto.rating()).isEqualTo(RiskRating.LOW);
        assertThat(dto.calculatedRating()).isEqualTo(RiskRating.LOW);
        assertThat(dto.overrideComment()).isEqualTo("PEP check cleared");
        assertThat(deal.getRiskOverriddenByUserId()).isEqualTo(complianceOfficer.id());
        assertThat(deal.getRiskOverriddenAt()).isNotNull();
    }

    @Test
    void theBylineIsThePersonsNameRatherThanTheirLogin() {
        // Every other case here asserts the byline is null, so wiring getEmail() back in by
        // accident would pass all of them. This is the one that would fail.
        nz.amldock.user.User officer = new nz.amldock.user.User();
        officer.setFullName("Abhi Saluja");
        officer.setEmail("amlco@firm.com");
        when(users.findById(complianceOfficer.id())).thenReturn(Optional.of(officer));

        answerEverything();

        RiskAssessmentDto dto = service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Known PEP");

        assertThat(dto.overriddenByName()).isEqualTo("Abhi Saluja");
    }

    @Test
    void anAgentMayNotOverrideARisk() {
        asUser(agent);

        assertThatThrownBy(() -> service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Because"))
                .isInstanceOf(ForbiddenException.class);
        verify(audit, org.mockito.Mockito.never())
                .record(eq(AuditAction.DEAL_RISK_OVERRIDDEN), anyString(), anyLong(), anyString());
    }

    /* ---------- reading ---------- */

    @Test
    void theAgentWhoOwnsTheDealMayStillReadItsWorkings() {
        // The workings are the part worth showing widely — a rating nobody outside compliance
        // can account for is the thing this replaced.
        asUser(agent);

        RiskAssessmentDto dto = service.risk(DEAL_ID);

        assertThat(dto.dealId()).isEqualTo(DEAL_ID);
        assertThat(dto.unanswered()).hasSize(3);
        assertThat(dto.complete()).isFalse();
    }

    /* ---------- helpers ---------- */

    /** The three deal-level questions, answered so that nothing scores and nothing is missing. */
    /* ---------- a signed-off deal's risk is locked ---------- */

    @Test
    void riskCannotBeApprovedOrOverriddenOnceVerifiedOrClosed() {
        answerEverything();
        for (DealStatus signedOff : List.of(DealStatus.VERIFIED, DealStatus.CLOSED)) {
            deal.setStatus(signedOff);

            assertThatThrownBy(() -> service.approveRisk(DEAL_ID))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("reopen it first");
            assertThatThrownBy(() -> service.overrideRisk(DEAL_ID, RiskRating.HIGH, "Because"))
                    .isInstanceOf(BadRequestException.class);

            assertThat(deal.getRiskRating()).isEqualTo(RiskRating.LOW);
            assertThat(deal.isRiskApproved()).isFalse();
        }
    }

    @Test
    void aBackgroundRecomputeLeavesASignedOffDealAlone() {
        deal.setStatus(DealStatus.VERIFIED);
        deal.setRiskValue(0);
        deal.setRiskRating(RiskRating.HIGH);   // deliberately out of step with the score

        DealRiskService risk = new DealRiskService(deals, structures, nodes, people, edges, audit);
        assertThat(risk.recomputeFor(DEAL_ID)).isNull();
        assertThat(deal.getRiskRating()).isEqualTo(RiskRating.HIGH);
    }

    /* ---------- delay CDD ---------- */

    @Test
    void anAgentCanDelayCddAndUndoIt() {
        asUser(agent);

        service.setCddDelayed(DEAL_ID, true);
        assertThat(deal.isCddDelayed()).isTrue();
        assertThat(deal.getCddDelayedByUserId()).isEqualTo(agent.id());
        assertThat(deal.getCddDelayedAt()).isNotNull();
        verify(audit).record(eq(AuditAction.DEAL_CDD_DELAYED), eq("Deal"), eq(DEAL_ID), anyString());

        service.setCddDelayed(DEAL_ID, false);
        assertThat(deal.isCddDelayed()).isFalse();
        assertThat(deal.getCddDelayedByUserId()).isNull();
        assertThat(deal.getCddDelayedAt()).isNull();
        verify(audit).record(eq(AuditAction.DEAL_CDD_DELAY_UNDONE), eq("Deal"), eq(DEAL_ID), anyString());
    }

    @Test
    void auditAndFinanceMayNotDelayCdd() {
        for (Role role : List.of(Role.AUDIT, Role.FINANCE)) {
            asUser(new UserPrincipal(9L, "x@firm.com", null, role, FIRM_ID, null, true));
            assertThatThrownBy(() -> service.setCddDelayed(DEAL_ID, true))
                    .isInstanceOf(ForbiddenException.class);
        }
        assertThat(deal.isCddDelayed()).isFalse();
    }

    @Test
    void cddDelayIsFixedOnceVerifiedOrClosed() {
        deal.setCddDelayed(true);
        for (DealStatus signedOff : List.of(DealStatus.VERIFIED, DealStatus.CLOSED)) {
            deal.setStatus(signedOff);
            assertThatThrownBy(() -> service.setCddDelayed(DEAL_ID, false))
                    .isInstanceOf(BadRequestException.class);
        }
        assertThat(deal.isCddDelayed()).isTrue();
    }

    private void answerEverything() {
        deal.setOwnershipTenureYears(10);
        deal.setOwnershipTenureMonths(0);
        deal.setFaceToFaceIdVerified(true);
        deal.setForeignExposureCountry(CountryRisk.NONE);
    }

    private void asUser(UserPrincipal who) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(who, null, who.getAuthorities()));
    }
}
