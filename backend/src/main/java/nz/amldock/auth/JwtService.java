package nz.amldock.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import nz.amldock.user.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

@Service
public class JwtService {

    /**
     * The fallback this service used to start with when JWT_SECRET was unset. It is in the
     * repository's history, so anyone who has read the code can sign tokens with it — refused
     * even when supplied explicitly.
     */
    static final String RETIRED_DEFAULT = "dev-secret-change-me-dev-secret-change-me-32chars";

    private final SecretKey key;
    private final Duration accessTtl;

    /**
     * There is deliberately no default: the role, firm and branch claims are trusted as signed
     * (only the token version and active flag are checked against the database), so a guessable
     * key is a forgeable ROOT session. A
     * missing secret stops startup rather than falling back to anything.
     *
     * <p>Read from {@code amldock.jwt.secret} (where application.yml declares it, usually as
     * {@code ${JWT_SECRET:...}}), falling back to a bare {@code JWT_SECRET} for deployments that
     * set only the environment variable. Reading the env var alone ignored the yml entry.
     */
    public JwtService(@Value("${amldock.jwt.secret:${JWT_SECRET:}}") String secret,
                      @Value("${amldock.jwt.access-ttl-minutes:15}") long accessTtlMinutes) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "JWT_SECRET is not set. Set it to a random value of at least 32 bytes "
                            + "(e.g. `openssl rand -base64 48`); there is no default.");
        }
        if (secret.equals(RETIRED_DEFAULT)) {
            throw new IllegalStateException(
                    "JWT_SECRET is set to the retired source default, which is public. Generate a new one.");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes (256 bits)");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
        this.accessTtl = Duration.ofMinutes(accessTtlMinutes);
    }

    /** Claim carrying the user's token version; see {@link JwtAuthenticationFilter}. */
    public static final String TOKEN_VERSION_CLAIM = "tv";

    /** The seat ({@code firm_membership} row) the session is in, and that seat's token version. */
    public static final String SEAT_CLAIM = "mid";
    public static final String SEAT_VERSION_CLAIM = "mv";

    /**
     * When the person signed in, in epoch seconds (the OpenID Connect name for it). Carried here as
     * well as on the refresh token because some requests that re-issue a session never see that one.
     */
    public static final String SIGNED_IN_CLAIM = "auth_time";

    /**
     * {@code seatId} is null only for ROOT, who has no seat; {@code seatVersion} is then ignored.
     * {@code ttl} is {@link #accessTtl()}, or less when the session ends sooner.
     */
    public String generateAccessToken(Long userId, String email, Role role, Long firmId, Long branchId,
                                      int tokenVersion, Long seatId, int seatVersion,
                                      Instant signedInAt, Duration ttl) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("email", email)
                .claim("role", role.name())
                .claim(TOKEN_VERSION_CLAIM, tokenVersion)
                .claim(SIGNED_IN_CLAIM, signedInAt.getEpochSecond())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key, Jwts.SIG.HS256);
        if (seatId != null) {
            builder.claim(SEAT_CLAIM, seatId).claim(SEAT_VERSION_CLAIM, seatVersion);
        }
        if (firmId != null) {
            builder.claim("firmId", firmId);
        }
        if (branchId != null) {
            builder.claim("branchId", branchId);
        }
        return builder.compact();
    }

    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public Duration accessTtl() {
        return accessTtl;
    }
}
