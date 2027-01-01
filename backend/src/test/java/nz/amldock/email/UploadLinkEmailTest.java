package nz.amldock.email;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class UploadLinkEmailTest {

    private static final Instant EXPIRES = Instant.parse("2027-01-01T02:45:00Z");

    @Test
    void saysWhoAskedAndUntilWhenAndEscapesTheirNames() {
        EmailMessage m = new UploadLinkEmail().render("jane@x.nz", "Sam <b>Lee</b>", "A & B\r\nBcc: all@x.nz",
                "https://amldock.test/upload#abc", 10, EXPIRES, "NZ");
        assertThat(m.to()).isEqualTo("jane@x.nz");
        assertThat(m.subject()).isEqualTo("A & B Bcc: all@x.nz has asked you for documents");
        assertThat(m.textBody()).contains("https://amldock.test/upload#abc", "up to 10 files",
                "3:45 pm on 1 January 2027 (New Zealand time)");
        assertThat(m.htmlBody()).contains("Sam &lt;b&gt;Lee", "A &amp; B", "href=\"https://amldock.test/upload#abc\"")
                .doesNotContain("<b>Lee");
    }
}
