package nz.amldock.contact;

import nz.amldock.common.exception.ApiException;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A contact enquiry goes from enquiry@ to contact@, answerable by Reply, and failures surface. */
class ContactServiceTest {

    private final EmailService email = mock(EmailService.class);
    private final ContactService service = new ContactService(email,
            new ContactEnquiryEmail("enquiry@amldock.com", "contact@amldock.com", "https://app.test/"));

    private static ContactRequest request(String name, String agency, String message) {
        return new ContactRequest(name, " jo@agency.co.nz ", agency, "Harbour Homes", message, null);
    }

    private EmailMessage sent() {
        ArgumentCaptor<EmailMessage> m = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email).send(m.capture());
        return m.getValue();
    }

    @Test
    void sendsFromEnquiryToContactWithRepliesToTheEnquirer() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));

        service.send(request("Jo Bloggs", "Harbour Realty", "Two branches.\nPaper files today."));

        EmailMessage m = sent();
        assertThat(m.to()).isEqualTo("contact@amldock.com");
        assertThat(m.fromAddress()).isEqualTo("enquiry@amldock.com");
        assertThat(m.replyTo()).isEqualTo("jo@agency.co.nz");
        assertThat(m.subject()).isEqualTo("Website enquiry from Jo Bloggs, Harbour Realty");
        assertThat(m.textBody()).contains("Jo Bloggs", "jo@agency.co.nz", "Harbour Realty", "Harbour Homes",
                "Two branches.\nPaper files today.");
        assertThat(m.htmlBody()).contains("Two branches.<br>Paper files today.");
    }

    @Test
    void fieldsAreEscapedInTheHtml() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));

        service.send(request("<b>Jo</b>", "A & B", "<script>x</script>"));

        assertThat(sent().htmlBody()).doesNotContain("<script>", "<b>Jo</b>").contains("&lt;script&gt;");
    }

    @Test
    void lineBreaksNeverReachTheSubject() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));

        service.send(request("Jo\r\nBcc: x@evil.test", "Harbour\nRealty", "Hi"));

        assertThat(sent().subject()).doesNotContain("\r", "\n")
                .isEqualTo("Website enquiry from Jo Bcc: x@evil.test, Harbour Realty");
    }

    @Test
    void aFailedSendIsReportedAs503() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(false));

        assertThatThrownBy(() -> service.send(request("Jo", "Harbour Realty", "Hi")))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus().value()).isEqualTo(503));
    }

    @Test
    void anExceptionalSendIsReportedAs503() {
        when(email.send(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("smtp down")));

        assertThatThrownBy(() -> service.send(request("Jo", "Harbour Realty", "Hi")))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void theEntityNamesAreOptional() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));

        service.send(new ContactRequest("Jo", "jo@agency.co.nz", null, null, "Hi", null));

        EmailMessage m = sent();
        assertThat(m.subject()).isEqualTo("Website enquiry from Jo");
        assertThat(m.textBody()).contains("Entity legal name: —", "Trading name:      —");
    }
}
