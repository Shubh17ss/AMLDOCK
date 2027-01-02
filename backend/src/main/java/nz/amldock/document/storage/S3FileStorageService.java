package nz.amldock.document.storage;

import nz.amldock.common.exception.BadRequestException;
import nz.amldock.document.ViewableTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.time.Duration;
import java.util.OptionalLong;

@Service
public class S3FileStorageService implements FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(S3FileStorageService.class);

    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;
    private final long maxBytes;

    public S3FileStorageService(S3Client client,
                                S3Presigner presigner,
                                @Value("${amldock.s3.bucket:amldock-deals-documents}") String bucket,
                                @Value("${S3_MAX_BYTES:26214400}") long maxBytes) {
        this.client = client;
        this.presigner = presigner;
        this.bucket = bucket;
        this.maxBytes = maxBytes;
    }

    @Override
    public String presignIncomingUpload(String key, String contentType, long sizeBytes, Duration ttl) {
        PutObjectRequest put = PutObjectRequest.builder()
                .bucket(bucket)
                .key(FileStorageService.incomingKey(key))
                .contentType(contentType)
                .contentLength(sizeBytes)
                .build();
        PutObjectPresignRequest req = PutObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .putObjectRequest(put)
                .build();
        return presigner.presignPutObject(req).url().toString();
    }

    @Override
    public OptionalLong promoteUpload(String key) {
        String incoming = FileStorageService.incomingKey(key);
        boolean staged;
        try {
            copy(incoming, key);
            staged = true;
        } catch (NoSuchKeyException e) {
            staged = false;
        } catch (S3Exception e) {
            if (e.statusCode() != 404) throw e;
            staged = false;
        }
        // Size of what now sits at the final key: whatever the copy took, even if the uploader
        // PUT again between any head we might have made and the copy.
        OptionalLong size = headSize(key);
        if (staged) {
            delete(incoming);
        }
        if (size.isPresent() && size.getAsLong() > maxBytes) {
            delete(key);
            throw new BadRequestException("File exceeds " + (maxBytes / 1024 / 1024) + " MB limit");
        }
        return size;
    }

    /** One HEAD: the object's size, or empty if it isn't there. */
    private OptionalLong headSize(String key) {
        try {
            return OptionalLong.of(client.headObject(HeadObjectRequest.builder()
                    .bucket(bucket).key(key).build()).contentLength());
        } catch (NoSuchKeyException e) {
            return OptionalLong.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) return OptionalLong.empty();
            throw e;
        }
    }

    @Override
    public void put(String key, String contentType, byte[] content) {
        client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                RequestBody.fromBytes(content));
    }

    @Override
    public String presignDownload(String key, String originalFilename, Duration ttl) {
        GetObjectRequest.Builder get = GetObjectRequest.builder()
                .bucket(bucket)
                .key(key);
        if (originalFilename != null) get.responseContentDisposition(disposition("attachment", originalFilename));
        return presignGet(get, ttl);
    }

    @Override
    public String presignView(String key, String originalFilename, String contentType, Duration ttl) {
        String servedAs = ViewableTypes.servedAs(contentType).orElseThrow(() ->
                new BadRequestException("This type of file can't be opened in the browser. Download it instead."));
        // no-store: these are identity documents, and the computer may be shared.
        return presignGet(GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .responseContentDisposition(originalFilename == null ? "inline" : disposition("inline", originalFilename))
                .responseContentType(servedAs)
                .responseCacheControl("private, no-store"), ttl);
    }

    private String presignGet(GetObjectRequest.Builder get, Duration ttl) {
        GetObjectPresignRequest req = GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(get.build())
                .build();
        return presigner.presignGetObject(req).url().toString();
    }

    @Override
    public boolean exists(String key) {
        try {
            client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) return false;
            throw e;
        }
    }

    @Override
    public long size(String key) {
        HeadObjectResponse head = client.headObject(HeadObjectRequest.builder()
                .bucket(bucket).key(key).build());
        return head.contentLength();
    }

    @Override
    public byte[] readHead(String key, int maxBytes) {
        return client.getObjectAsBytes(GetObjectRequest.builder()
                .bucket(bucket).key(key).range("bytes=0-" + (maxBytes - 1)).build()).asByteArray();
    }

    @Override
    public void copy(String sourceKey, String destinationKey) {
        // Server-side: S3 does the work and the bytes never enter this JVM, so the cost is the
        // same whether the file is 50 KB or 50 MB. Failures are thrown, not logged and swallowed
        // as in delete() — a copy that silently did nothing would leave a document row promising
        // an object that was never written.
        client.copyObject(CopyObjectRequest.builder()
                .sourceBucket(bucket).sourceKey(sourceKey)
                .destinationBucket(bucket).destinationKey(destinationKey)
                .build());
    }

    @Override
    public void delete(String key) {
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (S3Exception e) {
            log.warn("S3 delete failed for key={} status={}: {}", key, e.statusCode(), e.getMessage());
        }
    }

    private static String disposition(String kind, String filename) {
        return kind + "; filename=\"" + sanitizeForHeader(filename) + "\"";
    }

    private static String sanitizeForHeader(String filename) {
        return filename.replaceAll("[\\r\\n\"]", "_");
    }
}
