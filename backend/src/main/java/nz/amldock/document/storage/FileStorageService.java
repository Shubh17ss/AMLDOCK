package nz.amldock.document.storage;

import java.time.Duration;
import java.util.OptionalLong;

/**
 * Storage abstraction over S3 (or any object store). Uploaded file bytes flow client-to-S3 via
 * presigned URLs. The backend only sends bytes for a file it holds itself ({@link #put}).
 *
 * <p><b>Uploads go through a staging key (security scan F7).</b> A presigned PUT stays usable
 * until it expires, confirm or no confirm. So the URL is signed for {@link #incomingKey}, never
 * for the record's own key, and {@link #promoteUpload} copies the bytes across at confirm. After
 * that the URL can only write an orphan under {@code incoming/}: what a reviewer saw, OCR read
 * and a version signed off stays exactly as it was.
 */
public interface FileStorageService {

    /** Prefix for upload staging objects. Expire it with an S3 lifecycle rule (see infra/). */
    String INCOMING_PREFIX = "incoming/";

    /** Where a presigned upload for {@code key} actually writes. */
    static String incomingKey(String key) {
        return INCOMING_PREFIX + key;
    }

    /**
     * A presigned PUT URL for the upload that will become {@code key}. It writes to
     * {@link #incomingKey(String)}, never to {@code key} itself. Content-Type and the exact size
     * are signed in, so the store refuses a body of any other length: the size limit callers
     * check on the declared number holds for the bytes too.
     */
    String presignIncomingUpload(String key, String contentType, long sizeBytes, Duration ttl);

    /**
     * Confirm step: copy the uploaded bytes from the staging key to {@code key}, drop the staging
     * object, and return the stored size. Empty if nothing was uploaded. An object over the
     * upload limit is deleted and refused, whatever size was declared for it.
     *
     * <p>Also accepts an object already at {@code key} with nothing staged: an upload presigned
     * before staging keys existed. No URL to a final key is issued any more, so this can't be used
     * to slip bytes past the copy.
     */
    OptionalLong promoteUpload(String key);

    /** Stores a file the backend holds itself, replacing any object at {@code key}. */
    void put(String key, String contentType, byte[] content);

    /** Returns a presigned GET URL the client downloads from. */
    String presignDownload(String key, String originalFilename, Duration ttl);

    /**
     * A presigned GET URL that opens in the browser instead of saving. Refuses any type not in
     * {@link nz.amldock.document.ViewableTypes}, and serves the rest as the type listed there.
     */
    String presignView(String key, String originalFilename, String contentType, Duration ttl);

    /** True if the object exists in S3 right now. */
    boolean exists(String key);

    /** Object size in bytes; throws if the object doesn't exist. */
    long size(String key);

    /** The object's first {@code maxBytes} bytes, or all of it if it is shorter. */
    byte[] readHead(String key, int maxBytes);

    /**
     * Copies an object to a second key, leaving the source untouched.
     *
     * <p>The one operation here that moves bytes, and it still does not move them through this
     * process — the store copies server-side. Used when a document follows a person from one deal
     * onto another: each deal gets its own object, so deleting either one cannot reach the other.
     * Sharing a key instead would be silently destructive, because {@code delete} takes no account
     * of whether anything else still points at it.
     */
    void copy(String sourceKey, String destinationKey);

    /** Delete the object. No-op if it doesn't exist. */
    void delete(String key);
}
