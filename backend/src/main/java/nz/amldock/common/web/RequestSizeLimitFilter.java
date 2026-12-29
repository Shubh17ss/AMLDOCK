package nz.amldock.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import nz.amldock.common.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

/**
 * Bounds what one request can make the server hold in memory.
 *
 * <p>The public endpoints read a body before anyone has signed in, so without this a few hundred
 * large requests at once could use up the heap. Two rules:
 * <ul>
 *   <li>A body over {@code REQUEST_MAX_BYTES} is refused: by its stated length before any of it is
 *       read, or, when no length is stated, as soon as that much has been read.</li>
 *   <li>A multipart request is refused outright. Files go from the browser straight to S3, so
 *       nothing here takes one, yet Spring would unpack it before finding that out
 *       (CVE-2025-48988 and CVE-2025-48976 made that very costly).</li>
 * </ul>
 */
@Component
public class RequestSizeLimitFilter extends OncePerRequestFilter {

    private static final String TOO_LARGE = "This request is too large.";

    private final long maxBytes;

    public RequestSizeLimitFilter(@Value("${REQUEST_MAX_BYTES:1048576}") long maxBytes) {
        this.maxBytes = maxBytes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String type = request.getContentType();
        if (type != null && type.trim().toLowerCase(Locale.ROOT).startsWith("multipart/")) {
            refuse(response, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "File uploads are not accepted here.");
            return;
        }
        long stated = request.getContentLengthLong();
        if (stated > maxBytes) {
            refuse(response, HttpStatus.CONTENT_TOO_LARGE, TOO_LARGE);
            return;
        }
        // With a length stated, the container stops reading there. Only the rest need counting.
        chain.doFilter(stated >= 0 ? request : new CountedRequest(request, maxBytes), response);
    }

    private static void refuse(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        // Fixed text only, so nothing here needs escaping. Same shape as ApiError.
        response.getWriter().write("{\"timestamp\":\"" + Instant.now() + "\",\"status\":" + status.value()
                + ",\"error\":\"" + status.getReasonPhrase() + "\",\"message\":\"" + message
                + "\",\"fieldErrors\":[]}");
    }

    private static final class CountedRequest extends HttpServletRequestWrapper {
        private final long max;
        private ServletInputStream in;

        CountedRequest(HttpServletRequest request, long max) {
            super(request);
            this.max = max;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (in == null) in = new CountedStream(super.getInputStream(), max);
            return in;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            return new BufferedReader(new InputStreamReader(getInputStream(),
                    encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding)));
        }
    }

    private static final class CountedStream extends ServletInputStream {
        private final ServletInputStream in;
        private final long max;
        private long read;

        CountedStream(ServletInputStream in, long max) {
            this.in = in;
            this.max = max;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            if (n > 0) count(n);
            return n;
        }

        /** The JSON reader wraps this; GlobalExceptionHandler unwraps it into the 413. */
        private void count(int n) {
            read += n;
            if (read > max) throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, TOO_LARGE);
        }

        @Override
        public boolean isFinished() {
            return in.isFinished();
        }

        @Override
        public boolean isReady() {
            return in.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            in.setReadListener(listener);
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
