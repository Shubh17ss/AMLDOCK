package nz.amldock.notification;

import nz.amldock.deal.DealStatus;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Everything an email needs, snapshotted at the moment the event happened.
 *
 * <p>Stored as JSONB on {@code deal_notification.payload} and handed to SES as the per-recipient
 * {@code replacementTemplateData}. The email renders from this and never from a re-read of the
 * deal, which is what makes the queue safe to run behind: a deal whose status moves again before
 * the poller catches up still produces a correct email for the earlier event, and a deal moved
 * between branches — {@code DealService.update} permits that — still names the branch it was in
 * at the time.
 *
 * <p><strong>This record owns the template variable names.</strong> {@link #toTemplateData()} is
 * the only place they are spelled, and {@code DealNotificationTemplateTest} asserts that the
 * {{placeholders}} in every template resource match its keys, so the two cannot drift.
 *
 * @param fromStatus null for {@link DealNotificationEvent#DEAL_CREATED}, which has no prior state
 */
public record DealNotificationPayload(
        Long dealId,
        String reference,
        String branchName,
        String firmName,
        String propertyAddress,
        String clientName,
        String fromStatus,
        String toStatus,
        String actorName,
        String recipientName,
        String dealUrl
) {

    /** Suffix marking the unescaped copy of a value, for the text body and the subject line. */
    public static final String PLAIN_SUFFIX = "_plain";

    /**
     * The flat string map SES substitutes into a template.
     *
     * <p>Every free-text field appears <strong>twice</strong>: {@code name} escaped for the HTML
     * body, and {@code name_plain} raw for the text body and the subject line. That is not
     * belt-and-braces — SES takes a single {@code replacementTemplateData} per recipient that feeds
     * all three parts, so one escaped value would put a literal {@code &amp;} in front of every
     * plain-text reader, and one raw value would inject unescaped broker input into an HTML
     * document. Two families of keys is the only way to be correct in both places from one map.
     *
     * <p>Escaping happens here and nowhere else: SES is not assumed to escape substituted values,
     * and several of these are free text a broker typed. Nulls become empty strings — a template
     * referencing a variable SES was not given fails the whole send.
     */
    public Map<String, String> toTemplateData() {
        Map<String, String> data = new LinkedHashMap<>();
        put(data, "reference", reference);
        put(data, "branchName", branchName);
        put(data, "firmName", firmName);
        put(data, "propertyAddress", propertyAddress);
        put(data, "clientName", clientName);
        put(data, "fromStatus", fromStatus);
        put(data, "toStatus", toStatus);
        // Worded from toStatus here rather than stored, so rows already queued get them too.
        DealStatus to = toStatus == null ? null : DealStatus.valueOf(toStatus);
        put(data, "toStatusLabel", to == null ? null : label(to));
        put(data, "statusMessage", to == null ? null : message(fromStatus, to, propertyAddress));
        // Not in the templates any more; still supplied for SES's older copy, like logoUrl below.
        put(data, "statusSentence", to == null ? null : sentence(to));
        put(data, "actorName", actorName);
        put(data, "recipientName", recipientName);
        // Built by us from APP_BASE_URL and a numeric id, so it carries no user input. It appears
        // in an href and in the text body unchanged, so there is only one form of it.
        data.put("dealUrl", dealUrl == null ? "" : dealUrl);
        // Not in the templates any more; still supplied for SES's older copy. See EmailLayout.logoUrl.
        data.put("logoUrl", logoUrlFrom(dealUrl));
        return data;
    }

    /** The status as the subject line names it. */
    private static String label(DealStatus status) {
        return switch (status) {
            case NEW -> "New";
            case REVIEW -> "In Review";
            case ON_HOLD -> "On Hold";
            case VERIFIED -> "Verified";
            case CLOSED -> "Closed";
        };
    }

    /**
     * The body's one line, completing "This notification is to advise that …". Verified has its own
     * wording, because it tells the agent what they may do next; the rest only report the move.
     * Undoing a closure also lands on Verified, but completes nothing, so it says what it is.
     */
    private static String message(String fromStatus, DealStatus status, String propertyAddress) {
        String address = propertyAddress == null ? "" : propertyAddress;
        if (status == DealStatus.VERIFIED && DealStatus.CLOSED.name().equals(fromStatus)) {
            return "transaction '" + address
                    + "' has been moved back from closed state to verified state";
        }
        if (status == DealStatus.VERIFIED) {
            return "AML Client Due Diligence for transaction '" + address + "' has now been completed"
                    + " & the agent may now proceed with the listing";
        }
        return "the transaction '" + address + "' " + sentence(status);
    }

    /** What happened to the transaction, completing "the transaction '…' …". */
    private static String sentence(DealStatus status) {
        return switch (status) {
            case NEW -> "has been returned to New for changes";
            case REVIEW -> "has been submitted for review";
            case ON_HOLD -> "has been placed on hold";
            case VERIFIED -> "has been verified";
            // Never emailed today (see DealNotificationEnqueuer); worded so the switch is complete.
            case CLOSED -> "has been closed";
        };
    }

    /** {@code https://app/deals/abc…} → {@code https://app/email/amldock-logo.png}. */
    static String logoUrlFrom(String dealUrl) {
        if (dealUrl == null) return "";
        int at = dealUrl.indexOf("/deals/");
        return at < 0 ? "" : nz.amldock.email.EmailLayout.logoUrl(dealUrl.substring(0, at));
    }

    private static void put(Map<String, String> data, String name, String value) {
        String raw = value == null ? "" : value;
        data.put(name, escape(raw));
        data.put(name + PLAIN_SUFFIX, raw);
    }

    /**
     * Mirrors the escaping in {@link nz.amldock.email.WelcomeEmail}. Kept as a local copy rather
     * than shared, so that neither can be changed on the other's behalf by accident.
     */
    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
