package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.user.User;
import nz.amldock.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The queue side of PEP screening, in the three phases {@link PepCheckDispatcher} runs:
 * claim (short transaction), screen (no transaction, the only network call), record (short
 * transaction). Same shape as {@code IdExtractionService}, and split from the dispatcher for the
 * same reason: one {@code @Transactional} method calling another on the same bean would bypass the
 * proxy.
 */
@Service
public class PepCheckWorker {

    private static final Logger log = LoggerFactory.getLogger(PepCheckWorker.class);

    /** Wait before retry n (1-based). The last entry repeats if max-attempts is raised past it. */
    private static final Duration[] BACKOFF = {Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10)};

    private final PepCheckRepository checks;
    private final PepQueryCacheRepository queryCache;
    private final OpenSanctionsClient client;
    private final PepSettings settings;
    private final AuditService audit;
    private final UserRepository users;
    private final ObjectMapper json;

    public PepCheckWorker(PepCheckRepository checks,
                          PepQueryCacheRepository queryCache,
                          OpenSanctionsClient client,
                          PepSettings settings,
                          AuditService audit,
                          UserRepository users,
                          ObjectMapper json) {
        this.checks = checks;
        this.queryCache = queryCache;
        this.client = client;
        this.settings = settings;
        this.audit = audit;
        this.users = users;
        this.json = json;
    }

    /**
     * What one run will ask, and the cached answer if there is a fresh one.
     *
     * @param cachedAnswer the stored /match answer when it is younger than the cache TTL; null otherwise
     */
    public record Target(Long checkId, PepSubject subject, String cacheKey, String cachedAnswer) {}

    /* ---------- phase 1: claim ---------- */

    /** Abandoned claims first, so a crashed worker's runs are not starved, then due work. */
    @Transactional
    public List<Long> claim(int batchSize) {
        Instant staleBefore = Instant.now().minus(settings.lease());
        List<Long> ids = new ArrayList<>(checks.findStaleClaimIds(staleBefore, batchSize));
        if (ids.size() < batchSize) ids.addAll(checks.findDueIds(batchSize - ids.size()));
        if (ids.isEmpty()) return List.of();

        Instant now = Instant.now();
        for (PepCheck c : checks.findAllById(ids)) {
            if (c.getStatus() == PepCheckStatus.IN_PROGRESS) {
                log.warn("Reclaiming PEP check {}; previous worker did not finish", c.getId());
            }
            c.setStatus(PepCheckStatus.IN_PROGRESS);
            c.setClaimedAt(now);
        }
        return ids;
    }

    @Transactional(readOnly = true)
    public Optional<Target> snapshot(Long checkId) {
        return checks.findById(checkId).map(c -> {
            PepSubject subject = new PepSubject(c.getQueryName(), c.getQueryDob(), c.getQueryCountry());
            String key = subject.cacheKey(settings);
            Instant freshAfter = Instant.now().minus(settings.cacheTtl());
            String cached = queryCache.findByQueryKey(key)
                    .filter(q -> q.getFetchedAt().isAfter(freshAfter))
                    .map(PepQueryCache::getResponse)
                    .orElse(null);
            return new Target(c.getId(), subject, key, cached);
        });
    }

    /* ---------- phase 2: screen (no transaction, no connection held) ---------- */

    /** The /match answer for this run, as JSON text. Throws {@link OpenSanctionsException}. */
    public String screen(Target target) {
        return client.match(target.subject()).toString();
    }

    /* ---------- phase 3: record ---------- */

    @Transactional
    public void complete(Target target, String answerJson, boolean cacheHit) throws Exception {
        PepCheck c = checks.findById(target.checkId()).orElse(null);
        if (c == null) return;   // the owner was removed while the screen was in flight

        JsonNode answer = json.readTree(answerJson);
        ArrayNode matches = PepMatches.matchesOf(answer, json);
        if (!cacheHit) {
            queryCache.upsert(target.cacheKey(), answerJson, matches.size(), Instant.now());
        }

        c.setStatus(matches.isEmpty() ? PepCheckStatus.PASSED : PepCheckStatus.FAILED);
        c.setMatches(matches.toString());
        c.setMatchCount(matches.size());
        c.setCacheHit(cacheHit);
        c.setError(null);
        c.setClaimedAt(null);
        c.setNextAttemptAt(null);
        c.setCompletedAt(Instant.now());

        String outcome = matches.isEmpty()
                ? "passed"
                : "failed with " + matches.size() + " possible match" + (matches.size() == 1 ? "" : "es");
        record(c, AuditAction.PEP_CHECK_COMPLETED,
                "PEP check on \"" + c.getQueryName() + "\" " + outcome + (cacheHit ? " (cached result)" : ""));
    }

    @Transactional
    public void fail(Long checkId, Exception cause) {
        PepCheck c = checks.findById(checkId).orElse(null);
        if (c == null) return;

        int attempt = c.getAttemptCount() + 1;
        c.setAttemptCount(attempt);
        c.setError(truncate(cause.toString()));
        c.setClaimedAt(null);

        boolean retryable = !(cause instanceof OpenSanctionsException ose) || ose.retryable();
        if (retryable && attempt < settings.maxAttempts()) {
            c.setStatus(PepCheckStatus.PENDING);
            c.setNextAttemptAt(Instant.now().plus(BACKOFF[Math.min(attempt - 1, BACKOFF.length - 1)]));
            // Not audited: a retry that then succeeds is noise in a compliance trail.
            log.warn("PEP check {} attempt {} failed, retrying: {}", checkId, attempt, cause.toString());
            return;
        }

        c.setStatus(PepCheckStatus.ERROR);
        c.setNextAttemptAt(null);
        c.setCompletedAt(Instant.now());
        log.warn("PEP check {} failed after {} attempt(s): {}", checkId, attempt, cause.toString());
        record(c, AuditAction.PEP_CHECK_FAILED,
                "PEP check on \"" + c.getQueryName() + "\" could not complete after " + attempt + " attempt(s)");
    }

    /**
     * Audits under the person who caused the run, so the row stays visible in their firm's trail.
     * The worker has no security context of its own.
     */
    private void record(PepCheck c, AuditAction action, String summary) {
        Long userId = c.getRequestedByUserId();
        String email = userId == null ? null : users.findById(userId).map(User::getEmail).orElse(null);
        audit.recordForUser(userId, email, action, "OwnershipNode", c.getOwnershipNodeId(), summary);
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 2000 ? s : s.substring(0, 2000);
    }
}
