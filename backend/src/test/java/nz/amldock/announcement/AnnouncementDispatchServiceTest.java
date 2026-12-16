package nz.amldock.announcement;

import nz.amldock.email.BulkEmailSender;
import nz.amldock.email.BulkEmailSender.BulkSendOutcome;
import nz.amldock.email.EmailTemplateStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The announcement outbox: chunked sends, template data, and the retry ladder. */
class AnnouncementDispatchServiceTest {

    private final AnnouncementDeliveryRepository deliveries = mock(AnnouncementDeliveryRepository.class);
    private final AnnouncementRepository announcements = mock(AnnouncementRepository.class);
    private final BulkEmailSender sender = mock(BulkEmailSender.class);
    private final AnnouncementDispatchService dispatch = new AnnouncementDispatchService(
            deliveries, announcements, sender, 5, "https://app.amldock.nz/");

    private static Announcement announcement(String title, String message) {
        Announcement a = new Announcement();
        ReflectionTestUtils.setField(a, "id", 1L);
        a.setTitle(title);
        a.setMessage(message);
        return a;
    }

    private static AnnouncementDelivery delivery(long id, String email, String name) {
        AnnouncementDelivery d = new AnnouncementDelivery();
        ReflectionTestUtils.setField(d, "id", id);
        ReflectionTestUtils.setField(d, "announcementId", 1L);
        ReflectionTestUtils.setField(d, "recipientEmail", email);
        ReflectionTestUtils.setField(d, "recipientName", name);
        return d;
    }

    @Test
    void templateDataIsEscapedForHtmlAndRawForText() {
        Map<String, String> data = dispatch.templateData(
                announcement("Maintenance <Sat>", "Down 9-10pm.\nSorry & thanks."),
                delivery(1, "a@x.nz", "Jo Bloggs"));

        assertThat(data.get("recipientName")).isEqualTo("Jo");
        assertThat(data.get("title")).isEqualTo("Maintenance &lt;Sat&gt;");
        assertThat(data.get("title_plain")).isEqualTo("Maintenance <Sat>");
        assertThat(data.get("message")).isEqualTo("Down 9-10pm.<br>Sorry &amp; thanks.");
        assertThat(data.get("message_plain")).isEqualTo("Down 9-10pm.\nSorry & thanks.");
        assertThat(data.get("appUrl")).isEqualTo("https://app.amldock.nz/dashboard");
    }

    @Test
    void theTemplateOnlyUsesVariablesTheDispatcherSupplies() {
        Map<String, String> data = dispatch.templateData(announcement("T", "M"), delivery(1, "a@x.nz", null));
        EmailTemplateStore.EmailTemplate t = new EmailTemplateStore().get(AnnouncementDispatchService.TEMPLATE);
        assertThat(EmailTemplateStore.placeholdersIn(t)).isSubsetOf(data.keySet());
        assertThat(data.get("recipientName")).isEqualTo("there");
    }

    @Test
    void sendsInChunksOfFiftyWithTheAnnouncementTemplate() {
        List<AnnouncementDispatchService.Sendable> batch = IntStream.range(0, 120)
                .mapToObj(i -> new AnnouncementDispatchService.Sendable((long) i, 1L, i + "@x.nz", Map.of()))
                .toList();
        when(sender.sendBulk(eq(AnnouncementDispatchService.TEMPLATE), anyList())).thenAnswer(inv -> {
            List<?> r = inv.getArgument(1);
            List<BulkSendOutcome> out = new ArrayList<>();
            r.forEach(x -> out.add(BulkSendOutcome.ok("m")));
            return out;
        });

        List<AnnouncementDispatchService.SendOutcome> outcomes = dispatch.send(batch);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BulkEmailSender.BulkRecipient>> calls = ArgumentCaptor.forClass(List.class);
        verify(sender, times(3)).sendBulk(eq(AnnouncementDispatchService.TEMPLATE), calls.capture());
        assertThat(calls.getAllValues()).extracting(List::size).containsExactly(50, 50, 20);
        assertThat(outcomes).hasSize(120).allMatch(AnnouncementDispatchService.SendOutcome::sent);
    }

    /** SES says how many recipients one call may carry at this instance's sending rate. */
    @Test
    void sendsInChunksTheSenderSizesToTheSendingRate() {
        List<AnnouncementDispatchService.Sendable> batch = IntStream.range(0, 30)
                .mapToObj(i -> new AnnouncementDispatchService.Sendable((long) i, 1L, i + "@x.nz", Map.of()))
                .toList();
        when(sender.maxRecipientsPerCall()).thenReturn(11);
        when(sender.sendBulk(eq(AnnouncementDispatchService.TEMPLATE), anyList())).thenAnswer(inv -> {
            List<?> r = inv.getArgument(1);
            List<BulkSendOutcome> out = new ArrayList<>();
            r.forEach(x -> out.add(BulkSendOutcome.ok("m")));
            return out;
        });

        dispatch.send(batch);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BulkEmailSender.BulkRecipient>> calls = ArgumentCaptor.forClass(List.class);
        verify(sender, times(3)).sendBulk(eq(AnnouncementDispatchService.TEMPLATE), calls.capture());
        assertThat(calls.getAllValues()).extracting(List::size).containsExactly(11, 11, 8);
    }

    @Test
    void aWholeCallFailureIsRetryableForEveryRow() {
        when(sender.sendBulk(eq(AnnouncementDispatchService.TEMPLATE), anyList()))
                .thenThrow(new IllegalStateException("throttled"));
        var outcomes = dispatch.send(List.of(
                new AnnouncementDispatchService.Sendable(1L, 1L, "a@x.nz", Map.of()),
                new AnnouncementDispatchService.Sendable(2L, 1L, "b@x.nz", Map.of())));
        assertThat(outcomes).allMatch(o -> !o.sent() && o.retryable());
    }

    @Test
    void aRetryableFailureBacksOffAndTheFourthIsTerminal() {
        AnnouncementDelivery d = delivery(7, "a@x.nz", "A");
        when(deliveries.findById(7L)).thenReturn(Optional.of(d));
        var fail = new AnnouncementDispatchService.SendOutcome(7L, false, true, "smtp down");

        for (int attempt = 1; attempt <= 3; attempt++) {
            dispatch.applyOutcomes(List.of(fail));
            assertThat(d.getStatus()).isEqualTo(AnnouncementDeliveryStatus.PENDING);
            assertThat(d.getNextAttemptAt()).isAfter(Instant.now());
        }
        dispatch.applyOutcomes(List.of(fail));
        assertThat(d.getStatus()).isEqualTo(AnnouncementDeliveryStatus.FAILED);
        assertThat(d.getAttemptCount()).isEqualTo(4);
        assertThat(d.getError()).isEqualTo("smtp down");
    }

    @Test
    void aSendIsMarkedSent() {
        AnnouncementDelivery d = delivery(8, "a@x.nz", "A");
        d.setStatus(AnnouncementDeliveryStatus.IN_PROGRESS);
        when(deliveries.findById(8L)).thenReturn(Optional.of(d));

        dispatch.applyOutcomes(List.of(new AnnouncementDispatchService.SendOutcome(8L, true, false, null)));

        assertThat(d.getStatus()).isEqualTo(AnnouncementDeliveryStatus.SENT);
        assertThat(d.getSentAt()).isNotNull();
        assertThat(d.getClaimedAt()).isNull();
    }
}
