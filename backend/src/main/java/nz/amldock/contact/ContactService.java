package nz.amldock.contact;

import nz.amldock.common.exception.ApiException;
import nz.amldock.email.EmailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Sends a contact-form enquiry and waits for the result, so the visitor is told when it did not
 * go: EmailService swallows failures, which suits a sign-in code but not a message someone typed.
 */
@Service
public class ContactService {

    private static final Logger log = LoggerFactory.getLogger(ContactService.class);
    static final long SEND_TIMEOUT_SECONDS = 15;
    static final String FAILED = "We couldn't send your message. Please email contact@amldock.com instead.";

    private final EmailService email;
    private final ContactEnquiryEmail enquiry;

    public ContactService(EmailService email, ContactEnquiryEmail enquiry) {
        this.email = email;
        this.enquiry = enquiry;
    }

    public void send(ContactRequest req) {
        // Name and entity name go into the subject header: no line breaks there.
        String name = oneLine(req.name());
        String agency = oneLine(req.agency());
        String tradingName = oneLine(req.tradingName());
        boolean sent;
        try {
            sent = Boolean.TRUE.equals(email.send(enquiry.render(name, req.email().trim(), agency,
                    tradingName, req.message().trim())).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sent = false;
        } catch (Exception e) {
            log.error("Contact enquiry could not be sent: {}", e.getMessage(), e);
            sent = false;
        }
        if (!sent) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, FAILED);
        }
    }

    /** Null-safe: the optional fields come through as "" when left out. */
    static String oneLine(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\r\\n]+", " ").trim();
    }
}
