package nz.amldock.document.uploadlink;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** The limits on customer upload links. */
@Component
public class UploadLinkSettings {

    private final Duration ttl;
    private final int maxFiles;
    private final int maxAttempts;
    private final int linksPerUserPerDay;
    private final long maxBytes;
    private final Duration uploadTtl;
    private final String pageUrl;

    // The env variables are read directly too: application.yml is local to each machine, and a
    // copy without the entries must still honour them.
    public UploadLinkSettings(
            @Value("${amldock.upload-links.ttl:${UPLOAD_LINK_TTL:PT6H}}") Duration ttl,
            @Value("${amldock.upload-links.max-files:${UPLOAD_LINK_MAX_FILES:10}}") int maxFiles,
            @Value("${amldock.upload-links.max-attempts:${UPLOAD_LINK_MAX_ATTEMPTS:30}}") int maxAttempts,
            @Value("${amldock.upload-links.links-per-user-per-day:${UPLOAD_LINKS_PER_DAY:50}}") int linksPerUserPerDay,
            @Value("${S3_MAX_BYTES:26214400}") long maxBytes,
            @Value("${S3_UPLOAD_TTL_MINUTES:5}") long uploadTtlMinutes,
            @Value("${amldock.mail.app-base-url:${APP_BASE_URL:http://localhost:5173}}") String appBaseUrl) {
        this.ttl = ttl;
        this.maxFiles = maxFiles;
        this.maxAttempts = maxAttempts;
        this.linksPerUserPerDay = linksPerUserPerDay;
        this.maxBytes = maxBytes;
        this.uploadTtl = Duration.ofMinutes(uploadTtlMinutes);
        this.pageUrl = appBaseUrl.replaceAll("/+$", "") + "/upload#";
    }

    public Duration ttl() { return ttl; }
    public int maxFiles() { return maxFiles; }
    /** Upload addresses one link may hand out, counting those never finished. */
    public int maxAttempts() { return maxAttempts; }
    public int linksPerUserPerDay() { return linksPerUserPerDay; }
    public long maxBytes() { return maxBytes; }
    /** How long one file's upload address works, and how long it holds one of the link's places. */
    public Duration uploadTtl() { return uploadTtl; }

    /** The secret goes after the #, which browsers never send: it stays out of logs and referrers. */
    public String urlFor(String token) { return pageUrl + token; }
}
