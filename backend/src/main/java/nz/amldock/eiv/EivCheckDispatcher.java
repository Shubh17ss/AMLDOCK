package nz.amldock.eiv;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Polls the EIV service for the checks that are due. Does nothing while EIV is switched off. */
@Component
public class EivCheckDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EivCheckDispatcher.class);
    private static final int BATCH = 8;

    private final EivCheckWorker worker;
    private final EivSettings settings;

    public EivCheckDispatcher(EivCheckWorker worker, EivSettings settings) {
        this.worker = worker;
        this.settings = settings;
    }

    /** {@code fixedDelay}: the next poll is measured from the end of the last, so ticks never stack. */
    @Scheduled(fixedDelayString = "${amldock.eiv.tick-ms:3000}",
               initialDelayString = "${amldock.eiv.initial-delay-ms:15000}")
    public void pump() {
        if (!settings.enabled()) return;
        // Closing the executor waits for the batch, so the next tick can't claim more than this runs.
        try (ExecutorService batch = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Long> ids = worker.claim(BATCH);
            ids.forEach(id -> batch.submit(() -> {
                try {
                    worker.run(id);
                } catch (Exception e) {
                    log.error("Could not record the failure of EIV check {}", id, e);
                }
            }));
        } catch (Exception e) {
            // Never let a bad poll kill the schedule; Spring cancels a task that throws.
            log.error("Could not claim EIV checks", e);
        }
    }
}
