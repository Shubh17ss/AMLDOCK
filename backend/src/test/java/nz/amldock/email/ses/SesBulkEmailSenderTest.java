package nz.amldock.email.ses;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.email.BulkEmailSender.BulkRecipient;
import nz.amldock.email.BulkEmailSender.BulkSendOutcome;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.BulkEmailEntryResult;
import software.amazon.awssdk.services.sesv2.model.BulkEmailStatus;
import software.amazon.awssdk.services.sesv2.model.SendBulkEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendBulkEmailResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Each bulk call waits on the shared sending rate, one permit per recipient, before reaching SES. */
class SesBulkEmailSenderTest {

    private final SesV2Client ses = mock(SesV2Client.class);
    private final SesSendRateLimiter limiter = mock(SesSendRateLimiter.class);
    private final SesBulkEmailSender sender =
            new SesBulkEmailSender(ses, new ObjectMapper(), "noreply@amldock.com", "AMLDOCK", "", "", limiter, 11);

    @Test
    void takesOnePermitPerRecipientBeforeCallingSes() throws Exception {
        when(ses.sendBulkEmail(any(SendBulkEmailRequest.class))).thenReturn(SendBulkEmailResponse.builder()
                .bulkEmailEntryResults(
                        BulkEmailEntryResult.builder().status(BulkEmailStatus.SUCCESS).messageId("a").build(),
                        BulkEmailEntryResult.builder().status(BulkEmailStatus.SUCCESS).messageId("b").build())
                .build());

        List<BulkSendOutcome> out = sender.sendBulk("deal-created", List.of(
                new BulkRecipient("a@firm.nz", Map.of()), new BulkRecipient("b@firm.nz", Map.of())));

        assertThat(out).extracting(BulkSendOutcome::sent).containsExactly(true, true);
        InOrder order = inOrder(limiter, ses);
        order.verify(limiter).acquire(2, SesSendRateLimiter.Lane.STANDARD);
        order.verify(ses).sendBulkEmail(any(SendBulkEmailRequest.class));
    }

    @Test
    void callersChunkToWhatTheRateAllowsNotTheApiCap() {
        assertThat(sender.maxRecipientsPerCall()).isEqualTo(11);
    }
}
