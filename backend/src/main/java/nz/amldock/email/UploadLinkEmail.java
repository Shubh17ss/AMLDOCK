package nz.amldock.email;

import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Sends a customer the link to upload their documents with.
 *
 * <p>Names who asked but not the property or the client: the address is typed by hand, and a link
 * sent to the wrong person should tell them nothing.
 */
@Component
public class UploadLinkEmail {

    /** @param firmCountry ISO code. Decides the time zone the expiry is written in */
    public EmailMessage render(String to, String senderName, String firmName, String linkUrl, int maxFiles,
                               Instant expiresAt, String firmCountry) {
        String sender = EmailLayout.oneLine(senderName);
        String firm = EmailLayout.oneLine(firmName);
        String expires = EmailLayout.expiry(expiresAt, firmCountry);
        String limits = "You can send up to " + maxFiles + " files: PDFs, photos or Word documents.";

        String text = """
                Hi,

                %s from %s has asked you for some documents.

                %s You don't need an account.

                Upload your documents: %s

                The link works until %s. Anyone who has it can use it, so please don't forward it.

                Replies to this email aren't read. If you weren't expecting it, contact %s before opening the link.

                — AMLDOCK
                """.formatted(sender, firm, limits, linkUrl, expires, firm);

        String body = EmailLayout.paragraph("Hi,")
                + EmailLayout.paragraph("<strong>" + EmailLayout.escape(sender) + "</strong> from <strong>"
                        + EmailLayout.escape(firm) + "</strong> has asked you for some documents.")
                + EmailLayout.paragraph(limits + " You don't need an account.")
                + EmailLayout.button(linkUrl, "Upload your documents")
                + EmailLayout.finePrint("If the button doesn't work, open this link:<br>"
                        + "<span style=\"word-break:break-all;\">" + EmailLayout.escape(linkUrl) + "</span>")
                + EmailLayout.finePrint("The link works until " + expires
                        + ". Anyone who has it can use it, so please don't forward it.")
                + EmailLayout.finePrint("Replies to this email aren't read. If you weren't expecting it, contact "
                        + EmailLayout.escape(firm) + " before opening the link.");

        return EmailMessage.of(to, firm + " has asked you for documents",
                EmailLayout.page("Send your documents", body), text);
    }
}
