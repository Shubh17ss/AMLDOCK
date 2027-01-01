package nz.amldock.document.uploadlink;

import nz.amldock.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GuestFileRulesTest {

    private static byte[] bytes(String latin1) {
        return latin1.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void theTypeComesFromTheName() {
        assertThat(GuestFileRules.contentTypeFor("Agreement.PDF")).isEqualTo("application/pdf");
        assertThat(GuestFileRules.contentTypeFor("IMG_1.HEIC")).isEqualTo("image/heic");
        assertThat(GuestFileRules.contentTypeFor("a.b.jpeg")).isEqualTo("image/jpeg");
    }

    @ParameterizedTest
    @ValueSource(strings = {"run.exe", "page.html", "logo.svg", "sheet.docm", "a.pdf.js", "pdf", ".pdf", "", "a.pdf "})
    void otherTypesAreRefused(String name) {
        assertThatThrownBy(() -> GuestFileRules.contentTypeFor(name)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void theContentsMustAgreeWithTheName() {
        assertThat(GuestFileRules.detect("application/pdf", bytes("%PDF-1.7"))).contains("application/pdf");
        assertThat(GuestFileRules.detect("application/pdf", bytes("\r\n\r\n%PDF-1.4"))).contains("application/pdf");
        assertThat(GuestFileRules.detect(GuestFileRules.DOCX, bytes("PK\3\4...."))).contains(GuestFileRules.DOCX);
        assertThat(GuestFileRules.detect("image/heic", bytes("\0\0\0\30ftypheic"))).contains("image/heic");
        assertThat(GuestFileRules.detect("image/webp", bytes("RIFF1234WEBPVP8 "))).contains("image/webp");
        // A photo named as another kind of photo is kept as what it is.
        assertThat(GuestFileRules.detect("image/heic", bytes("\u00FF\u00D8\u00FF\u00E0"))).contains("image/jpeg");

        assertThat(GuestFileRules.detect("application/pdf", bytes("MZ\u0090 %PDF-1.7"))).isEmpty();
        assertThat(GuestFileRules.detect("application/pdf", bytes("<html><script>"))).isEmpty();
        assertThat(GuestFileRules.detect("application/pdf", bytes("PK\3\4"))).isEmpty();
        assertThat(GuestFileRules.detect("image/png", bytes("%PDF-1.7"))).isEmpty();
        assertThat(GuestFileRules.detect("image/heic", bytes("\0\0\0\30ftypisom"))).isEmpty();
        assertThat(GuestFileRules.detect("image/png", new byte[0])).isEmpty();
    }

    @Test
    void namesAreMadeSafeToShow() {
        assertThat(GuestFileRules.cleanName("../../etc/a.pdf")).isEqualTo("a.pdf");
        assertThat(GuestFileRules.cleanName("C:\\Users\\me\\a.pdf")).isEqualTo("a.pdf");
        assertThat(GuestFileRules.cleanName("Tāne  passport\r\n.pdf")).isEqualTo("Tāne passport.pdf");
        // U+202E turns what follows around: this would read as "invoice-exe.pdf" on screen.
        assertThat(GuestFileRules.cleanName("invoice-\u202Efdp.exe")).isEqualTo("invoice-fdp.exe");
        assertThat(GuestFileRules.cleanName("a".repeat(400) + ".pdf")).hasSize(255).endsWith("a.pdf");
        assertThat(GuestFileRules.cleanName(null)).isEmpty();
    }
}
