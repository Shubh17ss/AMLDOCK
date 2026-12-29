package nz.amldock.contact;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** POST /api/contact: open without sign-in, every field required, bots quietly dropped. */
@SpringBootTest(properties = {"JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "CONTACT_RATE_LIMIT_PER_MINUTE=1000"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class ContactControllerWebTest {

    @Autowired MockMvc mvc;
    @MockitoBean ContactService contact;

    private static String body(String name, String email, String agency, String message, String website) {
        return """
                {"name":%s,"email":%s,"agency":%s,"message":%s,"website":%s}
                """.formatted(q(name), q(email), q(agency), q(message), q(website));
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    @Test
    void anyoneMaySendAFilledInForm() throws Exception {
        mvc.perform(post("/api/contact").contentType(MediaType.APPLICATION_JSON)
                        .content(body("Jo", "jo@agency.co.nz", "Harbour Realty", "Hello", null)))
                .andExpect(status().isNoContent());
        verify(contact).send(any());
    }

    @Test
    void nameEmailAndMessageAreRequired() throws Exception {
        String[][] bad = {
                {"", "jo@agency.co.nz", "Harbour Realty", "Hello", "name"},
                {"Jo", " ", "Harbour Realty", "Hello", "email"},
                {"Jo", "jo@agency.co.nz", "Harbour Realty", "", "message"},
                {"Jo", "not-an-email", "Harbour Realty", "Hello", "email"},
        };
        for (String[] b : bad) {
            mvc.perform(post("/api/contact").contentType(MediaType.APPLICATION_JSON)
                            .content(body(b[0], b[1], b[2], b[3], null)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors[0].field").value(b[4]));
        }
        verify(contact, never()).send(any());
    }

    @Test
    void aFilledHoneypotIsAcceptedButNotSent() throws Exception {
        mvc.perform(post("/api/contact").contentType(MediaType.APPLICATION_JSON)
                        .content(body("Jo", "jo@agency.co.nz", "Harbour Realty", "Hello", "http://spam")))
                .andExpect(status().isNoContent());
        verify(contact, never()).send(any());
    }

    @Test
    void theEntityNamesMayBeLeftOut() throws Exception {
        mvc.perform(post("/api/contact").contentType(MediaType.APPLICATION_JSON)
                        .content(body("Jo", "jo@agency.co.nz", null, "Hello", null)))
                .andExpect(status().isNoContent());
        verify(contact).send(any());
    }
}
