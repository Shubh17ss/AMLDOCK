package nz.amldock.document.uploadlink;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Makes and recognises the secret in an upload link.
 *
 * <p>The secret is an HMAC of a random nonce under a key only the server has. The database keeps the
 * nonce and the secret's hash, so staff can be shown the same link again, while a copy of the
 * database is not enough to work out any link.
 *
 * <p>The key comes from the JWT secret, under a label of its own so that neither can stand in for the
 * other. After that secret is changed, links already sent keep working but can't be shown again.
 */
@Component
public class UploadLinkTokens {

    private static final String KEY_LABEL = "amldock:upload-link:v1";
    private static final int BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final byte[] key;

    public UploadLinkTokens(@Value("${amldock.jwt.secret:${JWT_SECRET:}}") String secret) {
        if (secret.isBlank()) throw new IllegalStateException("JWT_SECRET is not set");
        this.key = hmac(secret.getBytes(StandardCharsets.UTF_8), KEY_LABEL.getBytes(StandardCharsets.UTF_8));
    }

    String newNonce() {
        byte[] nonce = new byte[BYTES];
        random.nextBytes(nonce);
        return encode(nonce);
    }

    String tokenFor(String nonce) {
        return encode(hmac(key, nonce.getBytes(StandardCharsets.US_ASCII)));
    }

    /** The link's secret, or empty if it was made under an earlier server secret. */
    Optional<String> tokenOf(DealUploadLink link) {
        String token = tokenFor(link.getTokenNonce());
        return hash(token).equals(link.getTokenHash()) ? Optional.of(token) : Optional.empty();
    }

    /** Plain SHA-256: the token is 256 random bits, so there is nothing to guess or to slow down. */
    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] hmac(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
