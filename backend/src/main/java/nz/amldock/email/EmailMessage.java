package nz.amldock.email;

/**
 * Carrier for a single outbound email. Subject + HTML body are required;
 * plain-text body is optional but recommended (multipart/alternative).
 *
 * <p>{@code fromAddress} and {@code replyTo} are optional per-message overrides. Left null, the
 * sender uses the configured {@code amldock.mail.from} and {@code amldock.mail.reply-to}. The
 * display name is always the configured {@code amldock.mail.from-name}.
 */
public record EmailMessage(
        String to,
        String subject,
        String htmlBody,
        String textBody,
        String fromAddress,
        String replyTo
) {
    public static EmailMessage of(String to, String subject, String html, String text) {
        return new EmailMessage(to, subject, html, text, null, null);
    }

    /** The same message, sent from {@code from} with replies going to {@code replyTo}. */
    public EmailMessage withSender(String from, String replyTo) {
        return new EmailMessage(to, subject, htmlBody, textBody, from, replyTo);
    }

    /** The From address to use: this message's own, else {@code configured}. */
    public String fromOr(String configured) {
        return fromAddress != null && !fromAddress.isBlank() ? fromAddress : configured;
    }

    /** The Reply-To to use: this message's own, else {@code configured} (may be blank). */
    public String replyToOr(String configured) {
        return replyTo != null && !replyTo.isBlank() ? replyTo : configured;
    }
}
