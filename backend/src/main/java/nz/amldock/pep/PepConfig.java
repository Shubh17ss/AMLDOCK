package nz.amldock.pep;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration
public class PepConfig {

    /**
     * The screening pool. Small: each thread spends its time waiting on OpenSanctions, and the
     * size is the most queries we will have in flight at once.
     */
    @Bean("pepExecutor")
    public ThreadPoolTaskExecutor pepExecutor(@Value("${amldock.pep.threads:2}") int threads,
                                              @Value("${amldock.pep.queue-capacity:32}") int queueCapacity) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(threads);
        ex.setMaxPoolSize(threads);
        ex.setQueueCapacity(queueCapacity);
        ex.setThreadNamePrefix("pep-");
        // The dispatcher waits on each batch, so the queue should not fill. If it does, running on
        // the caller slows the dispatcher down instead of dropping a run.
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(20);
        return ex;
    }
}
