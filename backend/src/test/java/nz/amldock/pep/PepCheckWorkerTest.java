package nz.amldock.pep;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.Optional;

import static nz.amldock.pep.PepFixtures.DOB;
import static nz.amldock.pep.PepFixtures.check;
import static nz.amldock.pep.PepFixtures.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PepCheckWorkerTest {

    /** One strong match and one weak candidate, the shape /match answers in. */
    static final String ANSWER_WITH_MATCH = """
            {"results":[
              {"id":"Q1","caption":"Anna Smith","schema":"Person","score":0.93,"match":true,
               "datasets":["peps"],
               "explanations":{
                 "name_match":{"score":0.92,"query":"Anna Smith","candidate":"SMITH, Anna","detail":"Token match"},
                 "dob_year_disjoint":{"score":0.0,"query":null,"candidate":null,"detail":"Birth year match: 1980"},
                 "vessel_imo_match":{"score":0.0,"query":null,"candidate":null,"detail":null}},
               "features":{"ignored":1.0},
               "properties":{"topics":["role.pep"],"birthDate":["1980-07-26"],"country":["nz"],
                             "position":["Member of Parliament"]}},
              {"id":"Q2","caption":"Anne Smithers","schema":"Person","score":0.55,"match":false,
               "datasets":["peps"],"properties":{}}
            ],"total":{"value":2}}
            """;

    static final String ANSWER_WITH_CANDIDATES_ONLY = """
            {"results":[{"id":"Q2","caption":"Anne Smithers","score":0.55,"match":false,"properties":{}}]}
            """;

    @Mock PepCheckRepository checks;
    @Mock PepQueryCacheRepository queryCache;
    @Mock OpenSanctionsClient client;
    @Mock AuditService audit;
    @Mock UserRepository users;

    final ObjectMapper json = new ObjectMapper();

    PepCheckWorker worker() {
        return new PepCheckWorker(checks, queryCache, client, settings(true), audit, users, json);
    }

    PepCheckWorker.Target target(Long id) {
        PepSubject s = new PepSubject("Anna Smith", DOB, "NZ");
        return new PepCheckWorker.Target(id, s, s.cacheKey(settings(true)), null);
    }

    @Test
    void aResultMarkedAsAMatchFailsTheCheckAndOnlyMatchesAreKept() throws Exception {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        when(checks.findById(50L)).thenReturn(Optional.of(c));

        worker().complete(target(50L), ANSWER_WITH_MATCH, false);

        assertThat(c.getStatus()).isEqualTo(PepCheckStatus.FAILED);
        assertThat(c.getMatchCount()).isEqualTo(1);
        var matches = json.readTree(c.getMatches());
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).path("id").asText()).isEqualTo("Q1");
        assertThat(matches.get(0).path("topics").get(0).asText()).isEqualTo("role.pep");
        var explanations = matches.get(0).path("explanations");
        assertThat(explanations.path("name_match").path("candidate").asText()).isEqualTo("SMITH, Anna");
        assertThat(explanations.path("dob_year_disjoint").path("detail").asText()).isEqualTo("Birth year match: 1980");
        // Never fired and has nothing to say.
        assertThat(explanations.has("vessel_imo_match")).isFalse();
        assertThat(matches.get(0).has("features")).isFalse();
        verify(queryCache).upsert(anyString(), eq(ANSWER_WITH_MATCH), eq(1), any(Instant.class));
        verify(audit).recordForUser(isNull(), isNull(), eq(AuditAction.PEP_CHECK_COMPLETED), eq("OwnershipNode"),
                eq(10L), anyString());
    }

    @Test
    void weakCandidatesAloneDoNotFailTheCheck() throws Exception {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        when(checks.findById(50L)).thenReturn(Optional.of(c));

        worker().complete(target(50L), ANSWER_WITH_CANDIDATES_ONLY, false);

        assertThat(c.getStatus()).isEqualTo(PepCheckStatus.PASSED);
        assertThat(c.getMatchCount()).isZero();
        assertThat(c.getCompletedAt()).isNotNull();
    }

    @Test
    void aCachedAnswerIsNotWrittenBackToTheCache() throws Exception {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        when(checks.findById(50L)).thenReturn(Optional.of(c));

        worker().complete(target(50L), ANSWER_WITH_CANDIDATES_ONLY, true);

        assertThat(c.isCacheHit()).isTrue();
        verify(queryCache, never()).upsert(anyString(), anyString(), anyInt(), any());
    }

    @Test
    void aFreshCachedAnswerIsUsedAndAStaleOneIsNot() {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        when(checks.findById(50L)).thenReturn(Optional.of(c));
        PepQueryCache fresh = new PepQueryCache();
        org.springframework.test.util.ReflectionTestUtils.setField(fresh, "response", "{\"results\":[]}");
        org.springframework.test.util.ReflectionTestUtils.setField(fresh, "fetchedAt", Instant.now().minusSeconds(3600));
        when(queryCache.findByQueryKey(anyString())).thenReturn(Optional.of(fresh));

        assertThat(worker().snapshot(50L)).hasValueSatisfying(t -> assertThat(t.cachedAnswer()).isNotNull());

        org.springframework.test.util.ReflectionTestUtils.setField(fresh, "fetchedAt",
                Instant.now().minusSeconds(25 * 3600));
        assertThat(worker().snapshot(50L)).hasValueSatisfying(t -> assertThat(t.cachedAnswer()).isNull());
    }

    @Test
    void aTransientFailureIsRetriedWithBackoff() {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        when(checks.findById(50L)).thenReturn(Optional.of(c));

        worker().fail(50L, new OpenSanctionsException("HTTP 503", true, null));

        assertThat(c.getStatus()).isEqualTo(PepCheckStatus.PENDING);
        assertThat(c.getAttemptCount()).isEqualTo(1);
        assertThat(c.getNextAttemptAt()).isAfter(Instant.now());
        verify(audit, never()).recordForUser(any(), any(), any(), any(), any(), any());
    }

    @Test
    void theLastAttemptSettlesAsError() {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        c.setAttemptCount(2);
        when(checks.findById(50L)).thenReturn(Optional.of(c));

        worker().fail(50L, new OpenSanctionsException("HTTP 503", true, null));

        assertThat(c.getStatus()).isEqualTo(PepCheckStatus.ERROR);
        assertThat(c.getNextAttemptAt()).isNull();
        verify(audit).recordForUser(isNull(), isNull(), eq(AuditAction.PEP_CHECK_FAILED), eq("OwnershipNode"),
                eq(10L), anyString());
    }

    @Test
    void aPermanentFailureSettlesAsErrorAtOnce() {
        PepCheck c = check(50L, "Anna Smith", DOB, "NZ", PepCheckStatus.IN_PROGRESS);
        when(checks.findById(50L)).thenReturn(Optional.of(c));

        worker().fail(50L, new OpenSanctionsException("HTTP 401", false, null));

        assertThat(c.getStatus()).isEqualTo(PepCheckStatus.ERROR);
        assertThat(c.getAttemptCount()).isEqualTo(1);
    }
}
