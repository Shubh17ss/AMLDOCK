package nz.amldock.contact;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public website's contact form. Open to anyone (SecurityConfig) and throttled per IP
 * (LoginRateLimitFilter).
 */
@RestController
@RequestMapping("/api/contact")
public class ContactController {

    private final ContactService contact;

    public ContactController(ContactService contact) {
        this.contact = contact;
    }

    @PostMapping
    public ResponseEntity<Void> send(@Valid @RequestBody ContactRequest request) {
        // A bot that filled the hidden field is told it worked, so it has nothing to learn from.
        if (!request.isBot()) {
            contact.send(request);
        }
        return ResponseEntity.noContent().build();
    }
}
