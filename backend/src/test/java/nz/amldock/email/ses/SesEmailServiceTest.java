package nz.amldock.email.ses;

import nz.amldock.email.EmailMessage;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;
import software.amazon.awssdk.services.sesv2.model.TooManyRequestsException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Single messages: paced by lane, sign-in codes on their own threads, throttling retried. */
class SesEmailServiceTest {

    /** Runs tasks on the calling thread and counts them, so a test can see which pool got one. */
    static final class CountingExecutor implements Executor {
        int runs;
        @Override public void execute(Runnable r) { runs++; r.run(); }
    }

    private final SesV2Client ses = mock(SesV2Client.class);
    private final SesSendRateLimiter limiter = mock(SesSendRateLimiter.class);
    private final CountingExecutor urgentPool = new CountingExecutor();
    private final CountingExecutor standardPool = new CountingExecutor();
    private final List<Long> sleeps = new ArrayList<>();
    private final SesEmailService service = new SesEmailService(ses, "noreply@amldock.com", "AMLDOCK", "", "",
            limiter, urgentPool, standardPool, 1000L, sleeps::add);

    private static EmailMessage message() {
        return EmailMessage.of("someone@firm.nz", "Hello", "<p>Hi</p>", "Hi");
    }

    private static SendEmailResponse ok() {
        return SendEmailResponse.builder().messageId("m-1").build();
    }

    @Test
    void aThrottledSendIsRetriedAfterABackoff() throws Exception {
        when(ses.sendEmail(any(SendEmailRequest.class)))
                .thenThrow(TooManyRequestsException.builder().message("slow down").statusCode(429).build())
                .thenReturn(ok());

        assertThat(service.send(message()).get()).isTrue();

        verify(ses, times(2)).sendEmail(any(SendEmailRequest.class));
        assertThat(sleeps).containsExactly(1000L);
        // A fresh permit for the retry too: it is another message against the rate.
        verify(limiter, times(2)).acquire(1, SesSendRateLimiter.Lane.STANDARD);
    }

    @Test
    void throttlingIsRetriedOnlyUpToTheLimit() throws Exception {
        when(ses.sendEmail(any(SendEmailRequest.class)))
                .thenThrow(TooManyRequestsException.builder().message("slow down").statusCode(429).build());

        assertThat(service.send(message()).get()).isFalse();

        verify(ses, times(SesEmailService.MAX_ATTEMPTS)).sendEmail(any(SendEmailRequest.class));
        assertThat(sleeps).containsExactly(1000L, 2000L);
    }

    @Test
    void aRejectedMessageIsNotRetried() throws Exception {
        when(ses.sendEmail(any(SendEmailRequest.class)))
                .thenThrow(MessageRejectedException.builder().message("Email address is not verified").build());

        assertThat(service.send(message()).get()).isFalse();

        verify(ses, times(1)).sendEmail(any(SendEmailRequest.class));
        assertThat(sleeps).isEmpty();
    }

    @Test
    void aSignInCodeGoesOnTheUrgentPoolAndLane() throws Exception {
        when(ses.sendEmail(any(SendEmailRequest.class))).thenReturn(ok());

        assertThat(service.send(message().urgent()).get()).isTrue();

        assertThat(urgentPool.runs).isEqualTo(1);
        assertThat(standardPool.runs).isZero();
        verify(limiter).acquire(1, SesSendRateLimiter.Lane.URGENT);
    }

    @Test
    void ordinaryMailGoesOnTheStandardPoolAndLane() throws Exception {
        when(ses.sendEmail(any(SendEmailRequest.class))).thenReturn(ok());

        assertThat(service.send(message()).get()).isTrue();

        assertThat(standardPool.runs).isEqualTo(1);
        assertThat(urgentPool.runs).isZero();
        verify(limiter).acquire(1, SesSendRateLimiter.Lane.STANDARD);
    }

    @Test
    void aFullQueueDropsTheMessageInsteadOfBlockingTheCaller() throws Exception {
        SesEmailService full = new SesEmailService(ses, "noreply@amldock.com", "AMLDOCK", "", "", limiter,
                r -> { throw new java.util.concurrent.RejectedExecutionException("full"); },
                r -> { throw new java.util.concurrent.RejectedExecutionException("full"); },
                1000L, sleeps::add);

        assertThat(full.send(message()).get()).isFalse();
        verify(ses, times(0)).sendEmail(any(SendEmailRequest.class));
    }
}
