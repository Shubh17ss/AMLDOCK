package nz.amldock.email;

import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Sends a beneficial owner their remote identity check link.
 *
 * <p>The reader has usually never heard of AMLDOCK, so the message leads with who asked and for
 * which deal. Replies go to the configured no-reply address, and the text says so.
 */
@Component
public class EivLinkEmail {

    /**
     * @param propertyAddress the deal's address, or null when it has none
     * @param firmCountry     ISO code. Decides the time zone the expiry is written in
     */
    public EmailMessage render(String to, String recipientName, String senderName, String firmName,
                               String propertyAddress, String linkUrl, Instant expiresAt, String firmCountry) {
        // These reach the subject header or read as one line of text: no line breaks.
        String recipient = EmailLayout.oneLine(recipientName);
        String sender = EmailLayout.oneLine(senderName);
        String firm = EmailLayout.oneLine(firmName);
        String address = EmailLayout.oneLine(propertyAddress);
        String expires = EmailLayout.expiry(expiresAt, firmCountry);

        String subject = "Confirm your identity for " + (address.isEmpty() ? firm : address);

        String text = """
                Hi %s,

                %s from %s has asked you to confirm your identity for %s.

                %s

                Confirm your identity: %s

                The link works until %s. It is only for you, so please don't forward it.

                Replies to this email aren't read. If you weren't expecting it, contact %s before opening the link.

                — AMLDOCK
                """.formatted(recipient, sender, firm,
                address.isEmpty() ? "a property deal" : "the deal at " + address,
                PURPOSE, linkUrl, expires, firm);

        String body = EmailLayout.paragraph("Hi " + EmailLayout.escape(recipient) + ",")
                + EmailLayout.paragraph("<strong>" + EmailLayout.escape(sender) + "</strong> from <strong>"
                        + EmailLayout.escape(firm) + "</strong> has asked you to confirm your identity for "
                        + (address.isEmpty() ? "a property deal"
                                : "the deal at <strong>" + EmailLayout.escape(address) + "</strong>") + ".")
                + EmailLayout.paragraph(PURPOSE)
                + EmailLayout.button(linkUrl, "Confirm your identity")
                + EmailLayout.finePrint("If the button doesn't work, open this link on your phone:<br>"
                        + "<span style=\"word-break:break-all;\">" + EmailLayout.escape(linkUrl) + "</span>")
                + EmailLayout.finePrint("The link works until " + expires
                        + ". It is only for you, so please don't forward it.")
                + EmailLayout.finePrint("Replies to this email aren't read. If you weren't expecting it, contact "
                        + EmailLayout.escape(firm) + " before opening the link.");

        return EmailMessage.of(to, subject, EmailLayout.page("Confirm your identity", body), text);
    }

    private static final String PURPOSE = "Real estate agencies must confirm who their clients are under "
            + "anti-money laundering law. You'll photograph your ID and record a short face video on your phone.";
}
