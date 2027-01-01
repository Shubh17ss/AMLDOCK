package nz.amldock.document.uploadlink;

import nz.amldock.common.exception.BadRequestException;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What a customer may send through an upload link: documents and photos, and only when the file's own
 * first bytes say that is what it is. Not a virus scan.
 */
final class GuestFileRules {

    /** How much of a file {@link #detect} needs. A PDF's marker may sit anywhere in its first 1 KB. */
    static final int HEAD_BYTES = 1024;
    private static final int MAX_NAME = 255;

    static final String PDF = "application/pdf";
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String JPEG = "image/jpeg";
    private static final String PNG = "image/png";
    private static final String WEBP = "image/webp";
    private static final String HEIC = "image/heic";

    private static final Map<String, String> TYPES = Map.of(
            "pdf", PDF, "docx", DOCX, "jpg", JPEG, "jpeg", JPEG, "png", PNG, "webp", WEBP,
            "heic", HEIC, "heif", HEIC);
    private static final Set<String> HEIF_BRANDS = Set.of(
            "heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "heif");

    /** For the page's file picker. */
    static final List<String> EXTENSIONS = TYPES.keySet().stream().sorted().map(e -> "." + e).toList();

    private GuestFileRules() {}

    /** The type a file is stored under. Taken from its name: what the browser claims is not used. */
    static String contentTypeFor(String filename) {
        int dot = filename.lastIndexOf('.');
        String type = dot < 1 ? null : TYPES.get(filename.substring(dot + 1).toLowerCase(Locale.ROOT));
        if (type == null) {
            throw new BadRequestException("This type of file can't be uploaded. Send a PDF, a photo or a Word (.docx) file.");
        }
        return type;
    }

    /**
     * The type the file really is, or empty if it isn't what its name said. One kind of photo named as
     * another is let through under its real type: phones and screenshot tools mix those up.
     */
    static Optional<String> detect(String expected, byte[] head) {
        return sniff(head).filter(actual -> actual.equals(expected) || (isImage(actual) && isImage(expected)));
    }

    private static Optional<String> sniff(byte[] b) {
        if (startsWith(b, 0, 0xFF, 0xD8, 0xFF)) return Optional.of(JPEG);
        if (startsWith(b, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return Optional.of(PNG);
        if (startsWith(b, 0, 'R', 'I', 'F', 'F') && startsWith(b, 8, 'W', 'E', 'B', 'P')) return Optional.of(WEBP);
        if (startsWith(b, 4, 'f', 't', 'y', 'p') && b.length >= 12
                && HEIF_BRANDS.contains(new String(b, 8, 4, StandardCharsets.ISO_8859_1))) return Optional.of(HEIC);
        if (startsWith(b, 0, 'P', 'K', 3, 4)) return Optional.of(DOCX);
        // A Windows or Linux program that merely mentions the PDF marker is still a program.
        if (startsWith(b, 0, 'M', 'Z') || startsWith(b, 0, 0x7F, 'E', 'L', 'F')) return Optional.empty();
        return new String(b, 0, Math.min(b.length, HEAD_BYTES), StandardCharsets.ISO_8859_1).contains("%PDF-")
                ? Optional.of(PDF) : Optional.empty();
    }

    private static boolean isImage(String type) {
        return type.startsWith("image/");
    }

    private static boolean startsWith(byte[] b, int at, int... expected) {
        if (b.length < at + expected.length) return false;
        byte[] want = new byte[expected.length];
        for (int i = 0; i < want.length; i++) want[i] = (byte) expected[i];
        return Arrays.equals(b, at, at + want.length, want, 0, want.length);
    }

    /**
     * The name staff will see: the last part of any path, without control characters or the invisible
     * ones that reverse text (which make "gpj.exe" read as "exe.jpg"). The extension survives the cut.
     */
    static String cleanName(String raw) {
        String name = Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC);
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Co}\\p{Cn}\\p{Zl}\\p{Zp}]", "")
                .replaceAll("\\s+", " ").trim();
        if (name.length() <= MAX_NAME) return name;
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
        int cut = MAX_NAME - ext.length();
        // Never half of a two-part character.
        if (Character.isHighSurrogate(name.charAt(cut - 1))) cut--;
        return name.substring(0, cut) + ext;
    }
}
