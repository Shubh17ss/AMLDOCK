package nz.amldock.contact;

import nz.amldock.common.exception.ApiException;
import nz.amldock.email.EmailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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

    static final String BUSY =
            "We're getting a lot of messages right now. Please email contact@amldock.com instead.";
    private static final Duration WINDOW = Duration.ofHours(1);

    private final EmailService email;
    private final ContactEnquiryEmail enquiry;
    private final int maxPerHour;
    private final Clock clock;
    private Instant windowStart = Instant.EPOCH;
    private int sentInWindow;

    // The env variable is read directly too: application.yml is local to each machine, and a copy
    // without the entry must still honour it.
    @Autowired
    public ContactService(EmailService email, ContactEnquiryEmail enquiry,
                          @Value("${amldock.contact.max-per-hour:${CONTACT_MAX_PER_HOUR:60}}") int maxPerHour) {
        this(email, enquiry, maxPerHour, Clock.systemUTC());
    }

    ContactService(EmailService email, ContactEnquiryEmail enquiry, int maxPerHour, Clock clock) {
        this.email = email;
        this.enquiry = enquiry;
        this.maxPerHour = maxPerHour;
        this.clock = clock;
    }

    public void send(ContactRequest req) {
        countOne();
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

    /**
     * Bounds the form as a whole. The filter's limits are per network, and someone with many
     * networks could otherwise spend the SES quota that sign-in codes go out on (audit finding 23).
     * In memory: a restart starts the hour again.
     */
    private synchronized void countOne() {
        Instant now = clock.instant();
        if (!now.isBefore(windowStart.plus(WINDOW))) {
            windowStart = now;
            sentInWindow = 0;
        }
        if (sentInWindow >= maxPerHour) {
            log.warn("Refused a contact enquiry: {} already sent since {}", sentInWindow, windowStart);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, BUSY);
        }
        sentInWindow++;
    }

    /** Null-safe: the optional fields come through as "" when left out. */
    static String oneLine(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\r\\n]+", " ").trim();
    }
}
