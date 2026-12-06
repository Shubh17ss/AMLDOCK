package nz.amldock.deal;

import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.beneficialowner.BeneficialOwnerService;
import nz.amldock.client.ClientRepository;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.deal.access.DealUserRepository;
import nz.amldock.deal.readiness.VerificationReadinessService;
import nz.amldock.dealnote.DealNoteService;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirmRepository;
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

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Every way into VERIFIED goes through the readiness check: verifying from review and verifying a
 * NEW deal directly alike. The checks themselves are covered in VerificationReadinessServiceTest;
 * this is about where they are enforced — and about what leaving VERIFIED records on the version.
 */
@ExtendWith(MockitoExtension.class)
class DealVerifyReadinessGateTest {

    static final Long DEAL_ID = 1L;
    static final Long BRANCH_ID = 10L;
    static final Long FIRM_ID = 1L;

    @Mock DealRepository deals;
    @Mock FirmBranchRepository branches;
    @Mock DealNoteService dealNotes;
    @Mock nz.amldock.audit.AuditService audit;
    @Mock nz.amldock.notification.DealNotificationEnqueuer notifier;
    @Mock nz.amldock.deal.version.DealVersionService versions;
    @Mock VerificationReadinessService readiness;

    DealService service;
    Deal deal;

    final UserPrincipal complianceOfficer = new UserPrincipal(
            5L, "amlco@firm.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_ID, BRANCH_ID, true);
    final UserPrincipal seniorManager = new UserPrincipal(
            6L, "sm@firm.com", null, Role.SENIOR_MANAGER, FIRM_ID, BRANCH_ID, true);
    final UserPrincipal agent = new UserPrincipal(
            7L, "agent@firm.com", null, Role.AGENT, FIRM_ID, BRANCH_ID, true);
    final UserPrincipal salesManager = new UserPrincipal(
            8L, "sales@firm.com", null, Role.SALES_MANAGER, FIRM_ID, BRANCH_ID, true);

    @BeforeEach
    void setUp() {
        service = new DealService(deals, mock(PropertyRepository.class), mock(ClientRepository.class),
                branches, mock(RealEstateFirmRepository.class), mock(UserRepository.class),
                new DealLifecycleService(mock(DealUserRepository.class), mock(ScopeStatusGuard.class)), dealNotes,
                mock(BeneficialOwnerService.class), mock(DealRiskService.class),
                mock(nz.amldock.ownership.OwnershipService.class), audit, notifier, versions,
                mock(nz.amldock.deal.sale.DealSaleUnitRepository.class), readiness,
                mock(nz.amldock.deal.monitoring.TransactionMonitoringService.class),
                mock(nz.amldock.document.storage.StoredFileReaper.class));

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
        lenient().when(deals.findById(DEAL_ID)).thenReturn(Optional.of(deal));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anIncompleteDealCannotBeVerified() {
        asUser(complianceOfficer);
        doThrow(new BadRequestException("Please provide all the mandatory information: Risk level approved"))
                .when(readiness).assertReady(deal);

        assertThatThrownBy(() -> service.act(DEAL_ID, DealAction.VERIFY, "All checked"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("mandatory information");
        // Nothing past the gate ran: no snapshot, no timeline entry, no email.
        verify(versions, never()).snapshotIfVerified(any(), any(), any(), any());
        verify(dealNotes, never()).appendTransition(any(), any(), any(), any(), any());
        verify(notifier, never()).enqueueStatusChanged(any(), any(), any());
    }

    @Test
    void aReadyDealIsVerified() {
        asUser(complianceOfficer);

        service.act(DEAL_ID, DealAction.VERIFY, "All checked");

        verify(readiness).assertReady(deal);
        assertThat(deal.getStatus()).isEqualTo(DealStatus.VERIFIED);
    }

    @Test
    void aReadyDealIsVerifiedWithoutANote() {
        asUser(complianceOfficer);

        service.act(DEAL_ID, DealAction.VERIFY, null);

        assertThat(deal.getStatus()).isEqualTo(DealStatus.VERIFIED);
        verify(versions).snapshotIfVerified(deal, complianceOfficer, null, DealStatus.REVIEW);
    }

    @Test
    void otherTransitionsAreNotChecked() {
        asUser(complianceOfficer);

        service.act(DEAL_ID, DealAction.HOLD, "Waiting on ID");

        verify(readiness, never()).assertReady(any());
    }

    /** Verifying a NEW deal skips submitting, not the readiness check. */
    @Test
    void verifyingANewDealDirectlyIsCheckedToo() {
        asUser(seniorManager);
        deal.setStatus(DealStatus.NEW);
        doThrow(new BadRequestException("Please provide all the mandatory information: Ownership structure"))
                .when(readiness).assertReady(deal);

        assertThatThrownBy(() -> service.act(DEAL_ID, DealAction.VERIFY, null))
                .isInstanceOf(BadRequestException.class);
        verify(versions, never()).snapshotIfVerified(any(), any(), any(), any());
    }

    @Test
    void aBranchManagerVerifiesANewDealOfTheirBranch() {
        asUser(salesManager);
        deal.setStatus(DealStatus.NEW);

        service.act(DEAL_ID, DealAction.VERIFY, null);

        verify(readiness).assertReady(deal);
        assertThat(deal.getStatus()).isEqualTo(DealStatus.VERIFIED);
        verify(versions).snapshotIfVerified(deal, salesManager, null, DealStatus.NEW);
    }

    /** Both ways back out of VERIFIED stamp the version they leave, so its record says who and why. */
    @Test
    void revertingOrReopeningAVerifiedDealStampsTheVersion() {
        asUser(complianceOfficer);
        deal.setStatus(DealStatus.VERIFIED);
        service.act(DEAL_ID, DealAction.REVERT, "Wrong client on the file");
        assertThat(deal.getStatus()).isEqualTo(DealStatus.NEW);
        verify(versions).recordReopen(deal, complianceOfficer, "Wrong client on the file");

        deal.setStatus(DealStatus.VERIFIED);
        service.act(DEAL_ID, DealAction.REOPEN, "New ID supplied");
        assertThat(deal.getStatus()).isEqualTo(DealStatus.REVIEW);
        verify(versions).recordReopen(deal, complianceOfficer, "New ID supplied");
    }

    /** Only leaving VERIFIED takes a sign-off back; reverting a deal still in review stamps nothing. */
    @Test
    void revertingFromReviewStampsNothing() {
        asUser(complianceOfficer);
        service.act(DEAL_ID, DealAction.REVERT, "Please attach the deed");
        verify(versions, never()).recordReopen(any(), any(), any());
    }

    @Test
    void someoneWhoMayNotVerifyIsToldThatRatherThanTheGaps() {
        asUser(agent);

        assertThatThrownBy(() -> service.act(DEAL_ID, DealAction.VERIFY, "All checked"))
                .isInstanceOf(ForbiddenException.class);
        verify(readiness, never()).assertReady(any());
    }

    /* ---------- notes ---------- */

    @Test
    void aNoteCanBeAddedWhileTheDealIsInReview() {
        asUser(complianceOfficer);

        service.comment(DEAL_ID, "Asked the broker for the trust deed");

        verify(dealNotes).appendComment(deal, complianceOfficer, "Asked the broker for the trust deed");
    }

    @Test
    void aVerifiedOrClosedDealStillTakesNotes() {
        // Notes are open in every status; a signed-off version keeps only the notes up to its
        // sign-off, so a later note never becomes part of what was signed.
        asUser(complianceOfficer);
        for (DealStatus finished : new DealStatus[] {DealStatus.VERIFIED, DealStatus.CLOSED}) {
            deal.setStatus(finished);

            service.comment(DEAL_ID, "One more thing");
        }
        verify(dealNotes, org.mockito.Mockito.times(2))
                .appendComment(deal, complianceOfficer, "One more thing");
    }

    private void asUser(UserPrincipal who) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(who, null, who.getAuthorities()));
    }
}
