package nz.amldock.announcement;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Polls the announcement outbox and sends what it finds, on the scheduler's own thread. Shares
 * the deal notifications' switches and pacing ({@code amldock.notifications.*}): one SES account,
 * one sending rate to stay under.
 */
@Component
@ConditionalOnProperty(name = "amldock.notifications.enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledAnnouncementDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ScheduledAnnouncementDispatcher.class);

    private final AnnouncementDispatchService dispatch;
    private final int batchSize;
    private final int maxBatchesPerTick;

    public ScheduledAnnouncementDispatcher(
            AnnouncementDispatchService dispatch,
            @Value("${amldock.notifications.batch-size:50}") int batchSize,
            @Value("${amldock.notifications.max-batches-per-tick:10}") int maxBatchesPerTick) {
        this.dispatch = dispatch;
        this.batchSize = batchSize;
        this.maxBatchesPerTick = Math.max(1, maxBatchesPerTick);
    }

    @Scheduled(fixedDelayString = "${amldock.notifications.poll-ms:10000}",
               initialDelayString = "${amldock.notifications.initial-delay-ms:20000}")
    public void pump() {
        try {
            for (int i = 0; i < maxBatchesPerTick; i++) {
                List<AnnouncementDispatchService.Sendable> batch = dispatch.claim(batchSize);
                if (batch.isEmpty()) return;
                log.debug("Sending {} announcement email(s)", batch.size());
                dispatch.applyOutcomes(dispatch.send(batch));
                if (batch.size() < batchSize) return;
            }
        } catch (Exception e) {
            // Never let a bad tick kill the schedule; stale claims are recovered after the lease.
            log.error("Announcement dispatch failed", e);
        }
    }
}
