package nz.amldock.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Polls the notification outbox and sends what it finds.
 *
 * <p>Nothing here touches a Tomcat request thread: {@code @Scheduled} supplies its own scheduler
 * thread, and the send happens on it. Deal saves stay exactly as fast as they were.
 *
 * <p>Orchestration lives here rather than in {@link DealNotificationDispatchService} because the
 * three phases are separate transactions, and calling one {@code @Transactional} method from
 * another on the same bean would bypass Spring's proxy and quietly run the whole thing outside a
 * transaction.
 *
 * <p>No executor of its own, unlike the OCR poller. That one needs a pool because each Textract
 * call blocks for seconds and the work is per-document; here a whole event's recipients go out in
 * one API call, so a batch is a handful of calls and concurrency would buy nothing but a pool to
 * tune.
 */
@Component
@ConditionalOnProperty(name = "amldock.notifications.enabled",
                       havingValue = "true", matchIfMissing = true)
public class ScheduledDealNotificationDispatcher {

    private static final Logger log =
            LoggerFactory.getLogger(ScheduledDealNotificationDispatcher.class);

    private final DealNotificationDispatchService dispatch;
    private final int batchSize;
    private final int maxBatchesPerTick;

    /**
     * @param maxBatchesPerTick how many batches one tick may send back to back while the outbox
     *                          keeps returning full batches. Each SES call waits on the instance's
     *                          sending rate (SesSendRateLimiter), so this no longer sets the send
     *                          rate; it bounds how long one tick holds a scheduler thread. If SES
     *                          throttles anyway, ACCOUNT_THROTTLED is retryable and goes into the
     *                          normal backoff.
     */
    public ScheduledDealNotificationDispatcher(
            DealNotificationDispatchService dispatch,
            @Value("${amldock.notifications.batch-size:50}") int batchSize,
            @Value("${amldock.notifications.max-batches-per-tick:5}") int maxBatchesPerTick) {
        this.dispatch = dispatch;
        this.batchSize = batchSize;
        this.maxBatchesPerTick = Math.max(1, maxBatchesPerTick);
    }

    /**
     * {@code fixedDelay}, not {@code fixedRate}: the next poll is measured from the end of the
     * last, so a slow batch can never stack ticks on top of each other.
     *
     * <p>The initial delay lets the context finish starting — including SES template provisioning —
     * before the first send.
     *
     * <p>A full batch means there is probably more waiting, so the tick keeps going, up to
     * {@code maxBatchesPerTick} batches. An idle outbox costs one cheap claim per tick; a backlog
     * drains at up to {@code maxBatchesPerTick x batchSize} per tick instead of one batch, which
     * matters most after an SES outage, exactly when the backlog has built up.
     */
    @Scheduled(fixedDelayString = "${amldock.notifications.poll-ms:10000}",
               initialDelayString = "${amldock.notifications.initial-delay-ms:20000}")
    public void pump() {
        try {
            for (int i = 0; i < maxBatchesPerTick; i++) {
                List<DealNotificationDispatchService.Sendable> batch = dispatch.claim(batchSize);
                if (batch.isEmpty()) return;

                log.debug("Sending {} deal notification(s)", batch.size());
                dispatch.applyOutcomes(dispatch.send(batch));
                if (batch.size() < batchSize) return;   // drained
            }
        } catch (Exception e) {
            // Never let a bad tick kill the schedule — Spring cancels a task that throws. Rows
            // claimed but not resolved are recovered by the stale-claim query once their lease
            // expires.
            log.error("Deal notification dispatch failed", e);
        }
    }

    /**
     * Clears delivered rows the audit trail already records. Hourly is far more often than a
     * 90-day window needs, which is the point: a cheap sweep that never has much to do beats one
     * that has to be scheduled carefully.
     */
    @Scheduled(fixedDelayString = "${amldock.notifications.purge-ms:3600000}",
               initialDelayString = "${amldock.notifications.purge-initial-delay-ms:60000}")
    public void purge() {
        try {
            int deleted = dispatch.purgeOldSent();
            if (deleted > 0) {
                log.info("Purged {} sent deal notification(s) past the retention window", deleted);
            }
        } catch (Exception e) {
            log.error("Could not purge sent deal notifications", e);
        }
    }
}
