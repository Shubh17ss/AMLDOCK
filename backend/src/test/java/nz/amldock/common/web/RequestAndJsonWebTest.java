package nz.amldock.common.web;

import nz.amldock.document.DocumentType;
import nz.amldock.document.dto.UploadUrlRequest;
import nz.amldock.training.dto.CreateTrainingCourseRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What the public API will read, and that its JSON is what it was before Spring Boot 4. */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class RequestAndJsonWebTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    enum Shade {
        DARK_BLUE;

        @Override
        public String toString() {
            return "dark blue";
        }
    }

    record Sample(String zebra, Instant at, LocalDate day, Duration took, Shade shade, Long none, int apples) {}

    @Test
    void anUploadToAPublicEndpointIsRefusedWithoutBeingUnpacked() throws Exception {
        AtomicBoolean unpacked = new AtomicBoolean();
        mvc.perform(post("/api/auth/mobile/refresh").with(r -> watched(r, unpacked)))
                .andExpect(status().isUnsupportedMediaType());
        assertThat(unpacked).isFalse();
    }

    @Test
    void aBodyOverTheLimitIsRefusedOnAPublicEndpoint() throws Exception {
        String big = "{\"refreshToken\":\"" + "a".repeat(1_048_576) + "\"}";
        mvc.perform(post("/api/auth/mobile/refresh").contentType(MediaType.APPLICATION_JSON).content(big))
                .andExpect(status().is(413)).andExpect(jsonPath("$.status").value(413));
        // With no length stated it is refused while being read, with the same answer.
        mvc.perform(post("/api/auth/mobile/refresh").contentType(MediaType.APPLICATION_JSON).with(r -> {
            MockHttpServletRequest chunked = new MockHttpServletRequest(r.getServletContext(), "POST", r.getRequestURI()) {
                @Override
                public long getContentLengthLong() {
                    return -1;
                }
            };
            chunked.setContentType(MediaType.APPLICATION_JSON_VALUE);
            chunked.setContent(big.getBytes());
            return chunked;
        })).andExpect(status().is(413)).andExpect(jsonPath("$.message").value("This request is too large."));
    }

    @Test
    void jsonIsWrittenAsBefore() {
        // In declaration order, dates as text, enums by name, nulls present.
        assertThat(json.writeValueAsString(new Sample("z", Instant.parse("2026-12-29T01:02:03.456789Z"),
                LocalDate.of(2026, 12, 29), Duration.ofMinutes(5), Shade.DARK_BLUE, null, 3)))
                .isEqualTo("{\"zebra\":\"z\",\"at\":\"2026-12-29T01:02:03.456789Z\",\"day\":\"2026-12-29\","
                        + "\"took\":\"PT5M\",\"shade\":\"DARK_BLUE\",\"none\":null,\"apples\":3}");
    }

    @Test
    void jsonIsReadAsBefore() {
        // A primitive left out or null is zero or false, for validation to judge; unknown fields are ignored.
        UploadUrlRequest upload = json.readValue(
                "{\"filename\":\"a.pdf\",\"documentType\":\"OTHER\",\"sizeBytes\":null,\"unknown\":1}", UploadUrlRequest.class);
        assertThat(upload.sizeBytes()).isZero();
        assertThat(upload.documentType()).isEqualTo(DocumentType.OTHER);
        assertThat(json.readValue("{\"label\":\"Yes\"}", CreateTrainingCourseRequest.OptionInput.class).correct()).isFalse();
        assertThat(json.readValue("{\"shade\":\"DARK_BLUE\"}", Sample.class).shade()).isEqualTo(Shade.DARK_BLUE);
    }

    private static MockHttpServletRequest watched(MockHttpServletRequest original, AtomicBoolean unpacked) {
        MockHttpServletRequest upload = new MockHttpServletRequest(original.getServletContext(), "POST", original.getRequestURI()) {
            @Override
            public java.util.Collection<jakarta.servlet.http.Part> getParts() throws java.io.IOException, jakarta.servlet.ServletException {
                unpacked.set(true);
                return super.getParts();
            }
        };
        upload.setContentType("multipart/form-data; boundary=x");
        upload.setContent("--x--".getBytes());
        return upload;
    }
}
