package nz.amldock.contact;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The public contact form at {@code /contact}. Name, work email and message are required; the
 * entity's legal and trading names are optional.
 *
 * @param agency the entity's legal name. Kept under its old wire name so the API does not change.
 * @param tradingName the name the entity trades under, if different
 * @param website a honeypot: the form hides it from people, so anything in it came from a bot
 */
public record ContactRequest(
        @NotBlank(message = "Enter your name") @Size(max = 200) String name,
        @NotBlank(message = "Enter your work email") @Email(message = "Enter a valid email address")
        @Size(max = 254) String email,
        @Size(max = 200) String agency,
        @Size(max = 200) String tradingName,
        @NotBlank(message = "Tell us how we can help") @Size(max = 5000) String message,
        String website
) {
    boolean isBot() {
        return website != null && !website.isBlank();
    }
}
