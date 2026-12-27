package nz.amldock.announcement;

import nz.amldock.email.BulkEmailSender;
import nz.amldock.email.EmailLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Drains the announcement email outbox, in the same three phases as
 * {@link nz.amldock.notification.DealNotificationDispatchService}: claim (short transaction),
 * send (no transaction, no connection held across the SES call), record (short transaction).
 * Orchestrated by {@link ScheduledAnnouncementDispatcher} so each phase keeps its own transaction.
 *
 * <p>Per-recipient sends are not audited: one notice to every user would put thousands of rows
 * on the trail. The send itself is audited once, when ROOT makes it, and the console shows
 * how many were delivered.
 */
@Service
public class AnnouncementDispatchService {

    private static final Logger log = LoggerFactory.getLogger(AnnouncementDispatchService.class);

    public static final String TEMPLATE = "platform-announcement";
    static final int MAX_ATTEMPTS = 4;
    private static final Duration[] BACKOFF = {
            Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(25),
    };
    private static final int MAX_ERROR_LENGTH = 500;

    private final AnnouncementDeliveryRepository deliveries;
    private final AnnouncementRepository announcements;
    private final BulkEmailSender sender;
    private final Duration lease;
    private final String appBaseUrl;

    public AnnouncementDispatchService(
            AnnouncementDeliveryRepository deliveries,
            AnnouncementRepository announcements,
            BulkEmailSender sender,
            @Value("${amldock.notifications.lease-minutes:5}") long leaseMinutes,
            @Value("${amldock.mail.app-base-url:http://localhost:5173}") String appBaseUrl) {
        this.deliveries = deliveries;
        this.announcements = announcements;
        this.sender = sender;
        this.lease = Duration.ofMinutes(leaseMinutes);
        this.appBaseUrl = appBaseUrl.endsWith("/") ? appBaseUrl.substring(0, appBaseUrl.length() - 1) : appBaseUrl;
    }

    public record Sendable(Long id, Long announcementId, String recipientEmail,
                           Map<String, String> templateData) {}

    public record SendOutcome(Long id, boolean sent, boolean retryable, String error) {}

    /* ---------- phase 1: claim ---------- */

    @Transactional
    public List<Sendable> claim(int batchSize) {
        List<Long> ids = new ArrayList<>(deliveries.findStaleClaimIds(Instant.now().minus(lease), batchSize));
        if (ids.size() < batchSize) ids.addAll(deliveries.findDueIds(batchSize - ids.size()));
        if (ids.isEmpty()) return List.of();

        Map<Long, Announcement> byId = new HashMap<>();
        Instant now = Instant.now();
        List<Sendable> claimed = new ArrayList<>(ids.size());
        for (AnnouncementDelivery d : deliveries.findAllById(ids)) {
            Announcement a = byId.computeIfAbsent(d.getAnnouncementId(),
                    k -> announcements.findById(k).orElse(null));
            d.setStatus(AnnouncementDeliveryStatus.IN_PROGRESS);
            d.setClaimedAt(now);
            if (a == null) continue;   // cascade-deleted meanwhile; the row goes with it
            claimed.add(new Sendable(d.getId(), a.getId(), d.getRecipientEmail(), templateData(a, d)));
        }
        return claimed;
    }

    /* ---------- phase 2: send ---------- */

    public List<SendOutcome> send(List<Sendable> batch) {
        List<SendOutcome> outcomes = new ArrayList<>(batch.size());
        // Chunked to what one call may carry at this instance's sending rate, not the SES API cap.
        int size = BulkEmailSender.callSize(sender);
        for (int i = 0; i < batch.size(); i += size) {
            List<Sendable> chunk = batch.subList(i, Math.min(i + size, batch.size()));
            outcomes.addAll(sendChunk(chunk));
        }
        return outcomes;
    }

    private List<SendOutcome> sendChunk(List<Sendable> chunk) {
        List<BulkEmailSender.BulkRecipient> recipients = chunk.stream()
                .map(s -> new BulkEmailSender.BulkRecipient(s.recipientEmail(), s.templateData()))
                .toList();
        List<BulkEmailSender.BulkSendOutcome> results;
        try {
            results = sender.sendBulk(TEMPLATE, recipients);
        } catch (Exception e) {
            log.error("Announcement bulk send failed ({} recipients): {}", chunk.size(), e.toString());
            return chunk.stream().map(s -> new SendOutcome(s.id(), false, true, e.toString())).toList();
        }
        if (results.size() != chunk.size()) {
            log.error("Transport returned {} outcomes for {} recipients — retrying the chunk",
                    results.size(), chunk.size());
            return chunk.stream()
                    .map(s -> new SendOutcome(s.id(), false, true, "transport returned a mismatched result count"))
                    .toList();
        }
        List<SendOutcome> outcomes = new ArrayList<>(chunk.size());
        for (int i = 0; i < chunk.size(); i++) {
            BulkEmailSender.BulkSendOutcome r = results.get(i);
            outcomes.add(new SendOutcome(chunk.get(i).id(), r.sent(), r.retryable(), r.error()));
        }
        return outcomes;
    }

    /* ---------- phase 3: record ---------- */

    @Transactional
    public void applyOutcomes(List<SendOutcome> outcomes) {
        for (SendOutcome o : outcomes) {
            AnnouncementDelivery d = deliveries.findById(o.id()).orElse(null);
            if (d == null) continue;
            d.setClaimedAt(null);
            if (o.sent()) {
                d.setStatus(AnnouncementDeliveryStatus.SENT);
                d.setSentAt(Instant.now());
                d.setNextAttemptAt(null);
                d.setError(null);
                continue;
            }
            int attempt = d.getAttemptCount() + 1;
            d.setAttemptCount(attempt);
            d.setError(truncate(o.error()));
            if (o.retryable() && attempt < MAX_ATTEMPTS) {
                d.setStatus(AnnouncementDeliveryStatus.PENDING);
                d.setNextAttemptAt(Instant.now().plus(BACKOFF[Math.min(attempt - 1, BACKOFF.length - 1)]));
            } else {
                d.setStatus(AnnouncementDeliveryStatus.FAILED);
                d.setNextAttemptAt(null);
                log.warn("Announcement email to {} failed after {} attempt(s): {}",
                        d.getRecipientEmail(), attempt, o.error());
            }
        }
    }

    /* ---------- template data ---------- */

    /**
     * Each free-text value twice, as the deal notifications do: escaped for the HTML body, and raw
     * ({@code _plain}) for the text body and subject. The message also keeps its line breaks in
     * the HTML.
     */
    Map<String, String> templateData(Announcement a, AnnouncementDelivery d) {
        Map<String, String> data = new LinkedHashMap<>();
        String name = d.getRecipientName() == null || d.getRecipientName().isBlank()
                ? "there" : d.getRecipientName().trim().split("\\s+")[0];
        put(data, "recipientName", name);
        put(data, "title", a.getTitle());
        put(data, "message", a.getMessage());
        data.put("message", data.get("message").replace("\r\n", "\n").replace("\n", "<br>"));
        data.put("appUrl", appBaseUrl + "/dashboard");
        // Not in the template any more; still supplied for SES's older copy. See EmailLayout.logoUrl.
        data.put("logoUrl", EmailLayout.logoUrl(appBaseUrl));
        return data;
    }

    private static void put(Map<String, String> data, String key, String value) {
        String raw = value == null ? "" : value;
        data.put(key, EmailLayout.escape(raw));
        data.put(key + "_plain", raw);
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() <= MAX_ERROR_LENGTH ? s : s.substring(0, MAX_ERROR_LENGTH);
    }
}
