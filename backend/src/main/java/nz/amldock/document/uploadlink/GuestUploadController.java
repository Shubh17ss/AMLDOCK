package nz.amldock.document.uploadlink;

import jakarta.validation.Valid;
import nz.amldock.document.uploadlink.dto.GuestLinkDto;
import nz.amldock.document.uploadlink.dto.GuestReceiptDto;
import nz.amldock.document.uploadlink.dto.GuestUploadDto;
import nz.amldock.document.uploadlink.dto.GuestUploadRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The page a customer opens from an upload link. Open to anyone (SecurityConfig) and throttled per IP
 * (LoginRateLimitFilter).
 *
 * <p>The link's secret comes in the Authorization header, never the address: proxies log addresses, and
 * leave that header out.
 */
@RestController
@RequestMapping("/api/public/upload-link")
public class GuestUploadController {

    private static final Pattern CREDENTIAL = Pattern.compile("UploadLink ([A-Za-z0-9_-]{43})");

    private final GuestUploadService uploads;

    public GuestUploadController(GuestUploadService uploads) {
        this.uploads = uploads;
    }

    @GetMapping
    public GuestLinkDto view(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        return uploads.view(token(auth));
    }

    @PostMapping("/files")
    public GuestUploadDto start(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
                                @Valid @RequestBody GuestUploadRequest req) {
        return uploads.start(token(auth), req);
    }

    @PostMapping("/files/{fileId}/confirm")
    public GuestReceiptDto confirm(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
                                   @PathVariable Long fileId) {
        return uploads.confirm(token(auth), fileId);
    }

    private static String token(String header) {
        Matcher m = CREDENTIAL.matcher(header == null ? "" : header);
        if (!m.matches()) throw GuestUploadService.unknownLink();
        return m.group(1);
    }
}
