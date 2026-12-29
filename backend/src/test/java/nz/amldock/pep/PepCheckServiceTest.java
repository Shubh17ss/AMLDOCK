package nz.amldock.pep;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.OwnershipNode;
import nz.amldock.ownership.OwnershipNodeRepository;
import nz.amldock.ownership.OwnershipStructure;
import nz.amldock.ownership.OwnershipStructureRepository;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static nz.amldock.pep.PepFixtures.DOB;
import static nz.amldock.pep.PepFixtures.check;
import static nz.amldock.pep.PepFixtures.individual;
import static nz.amldock.pep.PepFixtures.person;
import static nz.amldock.pep.PepFixtures.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PepCheckServiceTest {

    static final Long DEAL_ID = 1L;
    static final Long NODE_ID = 10L;

    @Mock PepCheckRepository checks;
    @Mock PepEntityCacheRepository entityCache;
    @Mock OpenSanctionsClient client;
    @Mock OwnershipNodeRepository nodes;
    @Mock OwnershipStructureRepository structures;
    @Mock BeneficialOwnerRepository owners;
    @Mock DealRepository deals;
    @Mock FirmBranchRepository branches;
    @Mock DealLifecycleService lifecycle;
    @Mock UserRepository users;
    @Mock nz.amldock.deal.version.DealVersionRepository versions;
    @Mock nz.amldock.deal.version.DealVersionNodeRepository versionNodes;
    @Mock nz.amldock.deal.version.DealVersionPepCheckRepository versionPepChecks;
    @Mock nz.amldock.audit.AuditLogRepository auditLog;

    final ObjectMapper json = new ObjectMapper();
    OwnershipNode node;
    Deal deal;

    PepCheckService service(boolean enabled) {
        return new PepCheckService(checks, entityCache, client, settings(enabled), nodes, structures, owners,
                deals, branches, lifecycle, users, json,
                // Real, but switched off: no catalog to fetch, so dataset codes stand as they are.
                new PepReferenceData(client, settings(false)), versions, versionNodes, versionPepChecks, auditLog);
    }

    @BeforeEach
    void setUp() {
        node = individual(NODE_ID, "Anna Smith", DOB);
        deal = new Deal();
        ReflectionTestUtils.setField(deal, "id", DEAL_ID);
        deal.setFirmBranchId(5L);
        OwnershipStructure structure = new OwnershipStructure();
        structure.setDealId(DEAL_ID);
        FirmBranch branch = new FirmBranch();
        branch.setRealEstateFirmId(3L);

        when(structures.findById(30L)).thenReturn(Optional.of(structure));
        when(deals.findById(DEAL_ID)).thenReturn(Optional.of(deal));
        when(branches.findById(5L)).thenReturn(Optional.of(branch));
        when(nodes.findById(NODE_ID)).thenReturn(Optional.of(node));
        when(owners.findById(900L)).thenReturn(Optional.of(person("NZ")));
        when(checks.save(any(PepCheck.class))).thenAnswer(inv -> inv.getArgument(0));
        when(checks.findAllByOwnershipNodeIdAndStatus(NODE_ID, PepCheckStatus.PENDING)).thenReturn(List.of());
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of());
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.empty());

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(7L, "officer@firm.nz", "x", Role.AML_COMPLIANCE_OFFICER, 3L, null, true),
                null, List.of()));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    /* ---------- the automatic trigger ---------- */

    @Test
    void aNewlyCompleteIndividualIsQueued() {
        service(true).onDetailsSaved(node, person("NZ"));

        ArgumentCaptor<PepCheck> saved = ArgumentCaptor.forClass(PepCheck.class);
        verify(checks).save(saved.capture());
        PepCheck c = saved.getValue();
        assertThat(c.getStatus()).isEqualTo(PepCheckStatus.PENDING);
        assertThat(c.getTrigger()).isEqualTo(PepTrigger.AUTO);
        assertThat(c.getDealId()).isEqualTo(DEAL_ID);
        assertThat(c.getQueryName()).isEqualTo("Anna Smith");
        assertThat(c.getQueryCountry()).isEqualTo("NZ");
        assertThat(c.getRequestedByUserId()).isEqualTo(7L);
    }

    @Test
    void nothingIsQueuedUntilAllThreeDetailsAreKnown() {
        service(true).onDetailsSaved(node, person(null));
        service(true).onDetailsSaved(individual(NODE_ID, "Anna Smith", null), person("NZ"));
        verify(checks, never()).save(any());
    }

    @Test
    void anEditThatLeavesTheThreeDetailsAloneQueuesNothing() {
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.of(check(50L, "anna  SMITH", DOB, "NZ", PepCheckStatus.PASSED)));

        service(true).onDetailsSaved(node, person("NZ"));

        verify(checks, never()).save(any());
    }

    @Test
    void aChangedDetailQueuesAgainAndSupersedesTheRunStillWaiting() {
        PepCheck waiting = check(50L, "Anna Smith", LocalDate.of(1970, 1, 1), "NZ", PepCheckStatus.PENDING);
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.of(waiting));
        when(checks.findAllByOwnershipNodeIdAndStatus(NODE_ID, PepCheckStatus.PENDING)).thenReturn(List.of(waiting));

        service(true).onDetailsSaved(node, person("NZ"));

        assertThat(waiting.getStatus()).isEqualTo(PepCheckStatus.SUPERSEDED);
        verify(checks).save(any(PepCheck.class));
    }

    @Test
    void nothingIsQueuedWhileScreeningIsOff() {
        service(false).onDetailsSaved(node, person("NZ"));
        verify(checks, never()).save(any());
    }

    /* ---------- the limit per owner ---------- */

    /** How many runs count towards the limit: neither replaced nor still waiting to start. */
    private void runsSoFar(long n) {
        when(checks.countByOwnershipNodeIdAndStatusNotIn(NODE_ID,
                List.of(PepCheckStatus.SUPERSEDED, PepCheckStatus.PENDING))).thenReturn(n);
    }

    @Test
    void theFifteenthRunIsQueuedAndTheSixteenthIsNot() {
        runsSoFar(14);
        service(true).onDetailsSaved(node, person("NZ"));
        verify(checks).save(any(PepCheck.class));

        org.mockito.Mockito.clearInvocations(checks);
        runsSoFar(15);
        // Returns quietly: the owner's details must still save.
        service(true).onDetailsSaved(node, person("NZ"));
        verify(checks, never()).save(any());
    }

    @Test
    void aManualRunPastTheLimitIsRefused() {
        runsSoFar(15);

        assertThatThrownBy(() -> service(true).runManual(DEAL_ID, NODE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("all 15 PEP checks");
        verify(checks, never()).save(any());
    }

    /** At the limit a rename is not screened, so the old pass must not read as covering it. */
    @Test
    void theViewSaysWhenTheResultIsForEarlierDetails() {
        runsSoFar(15);
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.PASSED)));

        var before = service(true).view(DEAL_ID, NODE_ID);
        assertThat(before.limitReached()).isTrue();
        assertThat(before.maxChecks()).isEqualTo(15);
        assertThat(before.outOfDate()).isFalse();

        node.setDisplayName("Somebody Else");
        assertThat(service(true).view(DEAL_ID, NODE_ID).outOfDate()).isTrue();

        // Clearing a detail is a change as well.
        node.setDisplayName("Anna Smith");
        when(owners.findById(900L)).thenReturn(Optional.of(person(null)));
        assertThat(service(true).view(DEAL_ID, NODE_ID).outOfDate()).isTrue();
    }

    /* ---------- manual run ---------- */

    @Test
    void aReviewerCanRunACheckByHand() {
        service(true).runManual(DEAL_ID, NODE_ID);

        verify(lifecycle).assertReviewer(eq(deal), any(UserPrincipal.class), eq(3L));
        ArgumentCaptor<PepCheck> saved = ArgumentCaptor.forClass(PepCheck.class);
        verify(checks).save(saved.capture());
        assertThat(saved.getValue().getTrigger()).isEqualTo(PepTrigger.MANUAL);
    }

    @Test
    void aManualRunIsRefusedToSomeoneWhoCannotVerifyTheDeal() {
        doThrow(new ForbiddenException("no")).when(lifecycle).assertReviewer(any(), any(), any());

        assertThatThrownBy(() -> service(true).runManual(DEAL_ID, NODE_ID)).isInstanceOf(ForbiddenException.class);
        verify(checks, never()).save(any());
    }

    @Test
    void aManualRunNamesTheMissingDetails() {
        when(owners.findById(900L)).thenReturn(Optional.of(person(null)));

        assertThatThrownBy(() -> service(true).runManual(DEAL_ID, NODE_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("countryOfResidence");
    }

    @Test
    void aManualRunWhileOneIsAlreadyInFlightQueuesNoSecond() {
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.of(check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS)));

        service(true).runManual(DEAL_ID, NODE_ID);

        verify(checks, never()).save(any());
    }

    /* ---------- override ---------- */

    @Test
    void theLatestFailedCheckCanBeOverriddenWithANote() {
        PepCheck failed = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED);
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.of(failed));

        service(true).override(DEAL_ID, NODE_ID, 50L, "  Different person: DOB and city differ ");

        assertThat(failed.getStatus()).isEqualTo(PepCheckStatus.OVERRIDDEN);
        assertThat(failed.getOverrideByUserId()).isEqualTo(7L);
        assertThat(failed.getOverrideNote()).isEqualTo("Different person: DOB and city differ");
        assertThat(failed.getOverrideAt()).isNotNull();
    }

    @Test
    void onlyAFailedCheckCanBeOverridden() {
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.of(check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.PASSED)));

        assertThatThrownBy(() -> service(true).override(DEAL_ID, NODE_ID, 50L, "note"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void anOlderCheckCannotBeOverridden() {
        when(checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(Optional.of(check(51L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED)));

        assertThatThrownBy(() -> service(true).override(DEAL_ID, NODE_ID, 50L, "note"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("latest");
    }

    /* ---------- the record behind a match ---------- */

    @Test
    void onlyARecordThisOwnerMatchedCanBeFetched() {
        PepCheck failed = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED);
        failed.setMatches("[{\"id\":\"Q123\"}]");
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(failed));

        assertThatThrownBy(() -> service(true).entity(DEAL_ID, NODE_ID, "Q999"))
                .isInstanceOf(NotFoundException.class);
        verify(client, never()).entity(anyString());
    }

    @Test
    void aFetchedRecordIsCachedUnderItsIdAndItsCanonicalId() throws Exception {
        PepCheck failed = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED);
        failed.setMatches("[{\"id\":\"old-id\"}]");
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(failed));
        when(entityCache.findById("old-id")).thenReturn(Optional.empty());
        when(client.entity("old-id")).thenReturn(json.readTree("{\"id\":\"Q123\",\"caption\":\"Anna Smith\"}"));
        when(client.statements("Q123")).thenReturn(json.readTree("[]"));

        assertThat(service(true).entity(DEAL_ID, NODE_ID, "old-id").caption()).isEqualTo("Anna Smith");

        verify(entityCache).upsert(eq("old-id"), eq("Q123"), anyString(), any());
        verify(entityCache).upsert(eq("Q123"), eq("Q123"), anyString(), any());
    }

    @Test
    void aCachedRecordIsServedWithoutCallingUpstream() {
        PepCheck failed = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED);
        failed.setMatches("[{\"id\":\"Q123\"}]");
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(failed));
        PepEntityCache row = new PepEntityCache();
        ReflectionTestUtils.setField(row, "payload",
                "{\"entity\":{\"id\":\"Q123\",\"caption\":\"Anna Smith\"},\"statements\":[]}");
        ReflectionTestUtils.setField(row, "fetchedAt", java.time.Instant.now().minusSeconds(60));
        when(entityCache.findById("Q123")).thenReturn(Optional.of(row));

        assertThat(service(true).entity(DEAL_ID, NODE_ID, "Q123").caption()).isEqualTo("Anna Smith");
        verify(client, never()).entity(anyString());
    }

    @Test
    void aRecordWhoseStatementsCannotBeFetchedIsShownButNotCached() throws Exception {
        PepCheck failed = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED);
        failed.setMatches("[{\"id\":\"Q123\"}]");
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(failed));
        when(entityCache.findById("Q123")).thenReturn(Optional.empty());
        when(client.entity("Q123")).thenReturn(json.readTree("{\"id\":\"Q123\",\"caption\":\"Anna Smith\"}"));
        when(client.statements("Q123")).thenThrow(new OpenSanctionsException("HTTP 503", true, null));

        assertThat(service(true).entity(DEAL_ID, NODE_ID, "Q123").provenance()).isEmpty();
        verify(entityCache, never()).upsert(anyString(), anyString(), anyString(), any());
    }

    @Test
    void anUpstreamFailureFetchingARecordIsAnInternalError() {
        PepCheck failed = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.FAILED);
        failed.setMatches("[{\"id\":\"Q123\"}]");
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(failed));
        when(entityCache.findById("Q123")).thenReturn(Optional.empty());
        when(client.entity("Q123")).thenThrow(new OpenSanctionsException("HTTP 503", true, null));

        assertThatThrownBy(() -> service(true).entity(DEAL_ID, NODE_ID, "Q123"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Internal error");
    }

    /* ---------- the view ---------- */

    @Test
    void anErroredRunShowsOnlyAGenericMessage() {
        PepCheck errored = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.ERROR);
        errored.setError("java.net.ConnectException: secret upstream detail");
        when(checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(NODE_ID, PepCheckStatus.SUPERSEDED))
                .thenReturn(List.of(errored));

        var view = service(true).view(DEAL_ID, NODE_ID);

        assertThat(view.latest().error()).isEqualTo(PepCheckService.INTERNAL_ERROR);
        assertThat(view.missingFields()).isEmpty();
        assertThat(view.individual()).isTrue();
    }
}
