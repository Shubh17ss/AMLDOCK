package nz.amldock.document.uploadlink;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UploadLinkTokensTest {

    private final UploadLinkTokens tokens = new UploadLinkTokens("a-secret-a-secret-a-secret-a-secret");

    private static DealUploadLink stored(String nonce, String token) {
        return new DealUploadLink(1L, 2L, nonce, UploadLinkTokens.hash(token), Instant.now(), 10);
    }

    @Test
    void aLinkCanBeShownAgainButNotWithoutTheServersSecret() {
        String nonce = tokens.newNonce();
        String token = tokens.tokenFor(nonce);
        DealUploadLink link = stored(nonce, token);

        assertThat(token).matches("[A-Za-z0-9_-]{43}").isNotEqualTo(nonce);
        assertThat(tokens.tokenOf(link)).contains(token);
        // What a copy of the database gives: the row, and a secret of one's own.
        assertThat(new UploadLinkTokens("another-secret-another-secret-123").tokenOf(link)).isEmpty();
        assertThat(link.getTokenHash()).doesNotContain(token);
    }

    @Test
    void everyLinkIsDifferentAndASecretIsRequired() {
        assertThat(tokens.tokenFor(tokens.newNonce())).isNotEqualTo(tokens.tokenFor(tokens.newNonce()));
        assertThatThrownBy(() -> new UploadLinkTokens("")).isInstanceOf(IllegalStateException.class);
    }
}
