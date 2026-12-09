package nz.amldock.contact;

import nz.amldock.email.EmailLayout;
import nz.amldock.email.EmailMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * A website enquiry from the public contact form, sent from {@code amldock.contact.from} to
 * {@code amldock.contact.to}, with Reply-To set to the enquirer so a reply goes straight to them.
 */
@Component
public class ContactEnquiryEmail {

    private final String from;
    private final String to;
    private final String appBaseUrl;

    public ContactEnquiryEmail(@Value("${amldock.contact.from:enquiry@amldock.com}") String from,
                               @Value("${amldock.contact.to:contact@amldock.com}") String to,
                               @Value("${APP_BASE_URL:http://localhost:5173}") String appBaseUrl) {
        this.from = from;
        this.to = to;
        this.appBaseUrl = appBaseUrl.endsWith("/")
                ? appBaseUrl.substring(0, appBaseUrl.length() - 1)
                : appBaseUrl;
    }

    /**
     * Inputs are already trimmed, and name and the entity names carry no line breaks. The entity
     * names are optional and arrive as "" when left out.
     */
    public EmailMessage render(String name, String email, String agency, String tradingName,
                               String message) {
        String subject = "Website enquiry from " + name + (agency.isEmpty() ? "" : ", " + agency);
        String legal = orDash(agency);
        String trading = orDash(tradingName);

        String text = """
                A new enquiry has come in through the contact form.

                Name:              %s
                Email:             %s
                Entity legal name: %s
                Trading name:      %s

                %s

                Reply to this email to answer %s directly.
                """.formatted(name, email, legal, trading, message, name);

        String body = EmailLayout.paragraph("A new enquiry has come in through the contact form.")
                + EmailLayout.paragraph("<strong>Name:</strong> " + EmailLayout.escape(name)
                        + "<br><strong>Email:</strong> " + EmailLayout.escape(email)
                        + "<br><strong>Entity legal name:</strong> " + EmailLayout.escape(legal)
                        + "<br><strong>Trading name:</strong> " + EmailLayout.escape(trading))
                + EmailLayout.paragraph(EmailLayout.escape(message).replace("\n", "<br>"))
                + EmailLayout.finePrint("Reply to this email to answer " + EmailLayout.escape(name) + " directly.");
        String html = EmailLayout.page(EmailLayout.logoUrl(appBaseUrl), "New website enquiry", body);

        return EmailMessage.of(to, subject, html, text).withSender(from, email);
    }

    private static String orDash(String s) {
        return s.isEmpty() ? "—" : s;
    }
}
