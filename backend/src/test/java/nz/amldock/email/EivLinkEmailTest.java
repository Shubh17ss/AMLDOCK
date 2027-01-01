package nz.amldock.email;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class EivLinkEmailTest {

    private static final Instant EXPIRES = Instant.parse("2027-01-01T02:45:00Z");
    private final EivLinkEmail email = new EivLinkEmail();

    @Test
    void saysWhoAskedForWhichDealAndUntilWhen() {
        EmailMessage m = email.render("jane@x.nz", "Jane Tāne", "Sam Lee", "Harbour Realty",
                "12 Queen St, Ponsonby", "https://eiv.test/#a&b", EXPIRES, "NZ");
        assertThat(m.to()).isEqualTo("jane@x.nz");
        assertThat(m.subject()).isEqualTo("Confirm your identity for 12 Queen St, Ponsonby");
        assertThat(m.textBody()).contains("Hi Jane Tāne", "Sam Lee from Harbour Realty",
                "the deal at 12 Queen St, Ponsonby", "https://eiv.test/#a&b", "anti-money laundering",
                "3:45 pm on 1 January 2027 (New Zealand time)");
        assertThat(m.htmlBody()).contains("Sam Lee", "Harbour Realty", "12 Queen St, Ponsonby",
                "href=\"https://eiv.test/#a&amp;b\"", "3:45 pm");
        // Goes out from AMLDOCK's configured address.
        assertThat(m.fromAddress()).isNull();
        assertThat(m.replyTo()).isNull();
    }

    @Test
    void escapesNamesAndKeepsTheSubjectOnOneLine() {
        EmailMessage m = email.render("jane@x.nz", "<b>Jane</b>", "<script>", "A & B\r\nBcc: all@x.nz", null,
                "https://eiv.test/#a", EXPIRES, "AU");
        assertThat(m.subject()).isEqualTo("Confirm your identity for A & B Bcc: all@x.nz");
        assertThat(m.htmlBody()).contains("&lt;script&gt;", "&lt;b&gt;Jane", "A &amp; B", "a property deal")
                .doesNotContain("<script>", "null");
        assertThat(m.textBody()).contains("1:45 pm on 1 January 2027 (Sydney time)").doesNotContain("null");
    }
}
