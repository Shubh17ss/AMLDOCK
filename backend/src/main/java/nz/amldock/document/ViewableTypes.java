package nz.amldock.document;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The kinds of file a browser may open in a tab rather than save.
 *
 * <p>A stored content type is whatever the uploader claimed, so it is never served back as it is:
 * an HTML or SVG file shown in a tab can run script. The type served is the one from this list, and
 * a file that lied about being a photo is then just a broken photo. HEIC and Word are left out
 * because most browsers can't show them.
 */
public final class ViewableTypes {

    private static final Map<String, String> SERVED_AS = Map.ofEntries(
            Map.entry("application/pdf", "application/pdf"),
            Map.entry("image/jpeg", "image/jpeg"),
            Map.entry("image/jpg", "image/jpeg"),
            Map.entry("image/png", "image/png"),
            Map.entry("image/webp", "image/webp"),
            Map.entry("image/gif", "image/gif"),
            Map.entry("audio/mpeg", "audio/mpeg"),
            Map.entry("audio/mp4", "audio/mp4"),
            Map.entry("audio/x-m4a", "audio/mp4"),
            Map.entry("audio/webm", "audio/webm"),
            Map.entry("audio/ogg", "audio/ogg"),
            Map.entry("audio/wav", "audio/wav"));

    private ViewableTypes() {}

    /** The type to serve it as, or empty if it may only be downloaded. */
    public static Optional<String> servedAs(String storedType) {
        if (storedType == null) return Optional.empty();
        String bare = storedType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return Optional.ofNullable(SERVED_AS.get(bare));
    }
}
