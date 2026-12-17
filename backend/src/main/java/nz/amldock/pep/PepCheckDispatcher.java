package nz.amldock.pep;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Polls the PEP queue and screens on a pool of its own, so no request thread ever waits on
 * OpenSanctions. Also sweeps the caches past their retention.
 *
 * <p>Switched off with {@code amldock.pep.enabled=false}. Nothing is queued while it is off either
 * (see {@link PepCheckService#onDetailsSaved}), so switching it on starts from the next change.
 */
@Component
@ConditionalOnProperty(name = "amldock.pep.enabled", havingValue = "true")
public class PepCheckDispatcher {

    private static final Logger log = LoggerFactory.getLogger(PepCheckDispatcher.class);

    private final PepCheckWorker worker;
    private final ThreadPoolTaskExecutor executor;
    private final PepQueryCacheRepository queryCache;
    private final PepEntityCacheRepository entityCache;
    private final PepSettings settings;
    private final int batchSize;

    public PepCheckDispatcher(PepCheckWorker worker,
                              @Qualifier("pepExecutor") ThreadPoolTaskExecutor executor,
                              PepQueryCacheRepository queryCache,
                              PepEntityCacheRepository entityCache,
                              PepSettings settings,
                              @Value("${amldock.pep.batch-size:8}") int batchSize) {
        this.worker = worker;
        this.executor = executor;
        this.queryCache = queryCache;
        this.entityCache = entityCache;
        this.settings = settings;
        this.batchSize = batchSize;
    }

    /** {@code fixedDelay}: the next poll is measured from the end of the last, so ticks never stack. */
    @Scheduled(fixedDelayString = "${amldock.pep.poll-ms:2000}",
               initialDelayString = "${amldock.pep.initial-delay-ms:15000}")
    public void pump() {
        List<Long> ids;
        try {
            ids = worker.claim(batchSize);
        } catch (Exception e) {
            // Never let a bad poll kill the schedule; Spring cancels a task that throws.
            log.error("Could not claim PEP checks", e);
            return;
        }
        if (ids.isEmpty()) return;

        // Waiting for the batch is the backpressure: the next tick cannot claim more than the pool runs.
        CompletableFuture.allOf(ids.stream()
                        .map(id -> CompletableFuture.runAsync(() -> runOne(id), executor))
                        .toArray(CompletableFuture[]::new))
                .join();
    }

    private void runOne(Long checkId) {
        try {
            PepCheckWorker.Target target = worker.snapshot(checkId).orElse(null);
            if (target == null) return;   // the owner was removed after the claim
            if (target.cachedAnswer() != null) {
                worker.complete(target, target.cachedAnswer(), true);
            } else {
                worker.complete(target, worker.screen(target), false);
            }
        } catch (Exception e) {
            try {
                worker.fail(checkId, e);
            } catch (Exception recordingFailure) {
                log.error("Could not record failure of PEP check {}", checkId, recordingFailure);
            }
        }
    }

    /** Keeps the personal details behind the cache keys no longer than the cache can use them. */
    @Scheduled(fixedDelayString = "${amldock.pep.sweep-ms:3600000}",
               initialDelayString = "${amldock.pep.initial-delay-ms:15000}")
    public void sweep() {
        try {
            Instant before = Instant.now().minus(settings.cacheRetention());
            int queries = queryCache.deleteFetchedBefore(before);
            int entities = entityCache.deleteFetchedBefore(before);
            if (queries + entities > 0) {
                log.info("Swept {} PEP query and {} entity cache row(s)", queries, entities);
            }
        } catch (Exception e) {
            log.error("Could not sweep the PEP caches", e);
        }
    }
}
