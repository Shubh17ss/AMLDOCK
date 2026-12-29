package nz.amldock.common.web;

import jakarta.servlet.FilterChain;
import nz.amldock.common.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What one request may make the server hold (CVE-2025-48988, CVE-2025-48976, and plain large bodies). */
class RequestSizeLimitFilterTest {

    final RequestSizeLimitFilter filter = new RequestSizeLimitFilter(100);
    final MockHttpServletResponse response = new MockHttpServletResponse();
    /** Bytes the application got to read; -1 when it was never reached. */
    final AtomicInteger seen = new AtomicInteger(-1);
    final FilterChain app = (req, res) -> seen.set(req.getInputStream().readAllBytes().length);

    @Test
    void aBodyUpToTheLimitGoesThroughWhetherOrNotItsLengthIsStated() throws Exception {
        filter.doFilter(body(100, true), response, app);
        assertThat(seen).hasValue(100);
        filter.doFilter(body(100, false), response, app);
        assertThat(seen).hasValue(100);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void aStatedLengthOverTheLimitIsRefusedUnread() throws Exception {
        filter.doFilter(body(101, true), response, app);

        assertThat(seen).hasValue(-1);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"message\":\"This request is too large.\"");
    }

    @Test
    void anUnstatedLengthIsCutOffAtTheLimit() {
        assertThatThrownBy(() -> filter.doFilter(body(101, false), response, app))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus().value()).isEqualTo(413));
        assertThatThrownBy(() -> filter.doFilter(body(101, false), response, (req, res) -> {
            while (req.getReader().read() >= 0) { /* read on */ }
        })).isInstanceOf(ApiException.class);
    }

    @Test
    void anUploadIsRefusedWhateverItsSize() throws Exception {
        MockHttpServletRequest upload = body(10, true);
        upload.setContentType("Multipart/Form-Data; boundary=x");

        filter.doFilter(upload, response, app);

        assertThat(seen).hasValue(-1);
        assertThat(response.getStatus()).isEqualTo(415);
    }

    private static MockHttpServletRequest body(int bytes, boolean lengthStated) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/refresh") {
            @Override
            public long getContentLengthLong() {
                return lengthStated ? super.getContentLengthLong() : -1;
            }
        };
        request.setContentType("application/json");
        request.setContent(new byte[bytes]);
        return request;
    }
}
