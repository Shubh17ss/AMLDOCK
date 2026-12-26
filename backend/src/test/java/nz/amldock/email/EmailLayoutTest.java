package nz.amldock.email;

import nz.amldock.user.Role;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The shared account-email look: brand colours, centred, and user text escaped. */
class EmailLayoutTest {

    @Test
    void anAccountEmailCarriesTheBrandColoursCentredTextAndNoImage() {
        String html = new WelcomeEmail("https://app.amldock.nz")
                .render("jane@firm.nz", "Jane <b>Smith</b>", Role.AGENT, "Acme Realty", "Ponsonby").htmlBody();

        assertThat(html).doesNotContain("<img").doesNotContain("logo");
        assertThat(html).contains(EmailLayout.BLUE).contains(EmailLayout.INK);
        assertThat(html).contains("text-align:center");
        assertThat(html).contains("href=\"https://app.amldock.nz/login\"");
        // A name is text, never markup.
        assertThat(html).contains("Jane &lt;b&gt;Smith&lt;/b&gt;").doesNotContain("<b>Smith</b>");
    }

    @Test
    void aCodeIsShownOnItsOwnPanel() {
        assertThat(EmailLayout.code("123456")).contains("123456").contains(EmailLayout.BLUE);
    }
}
