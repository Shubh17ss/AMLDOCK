package nz.amldock.contact;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The public contact form at {@code /contact}. Every visible field is required.
 *
 * @param website a honeypot: the form hides it from people, so anything in it came from a bot
 */
public record ContactRequest(
        @NotBlank(message = "Enter your name") @Size(max = 200) String name,
        @NotBlank(message = "Enter your work email") @Email(message = "Enter a valid email address")
        @Size(max = 254) String email,
        @NotBlank(message = "Enter your agency") @Size(max = 200) String agency,
        @NotBlank(message = "Tell us how we can help") @Size(max = 5000) String message,
        String website
) {
    boolean isBot() {
        return website != null && !website.isBlank();
    }
}
