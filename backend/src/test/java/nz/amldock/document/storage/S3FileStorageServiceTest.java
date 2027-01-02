package nz.amldock.document.storage;

import nz.amldock.common.exception.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.net.URL;
import java.time.Duration;
import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F7: a presigned upload URL never writes the key a record points at. Confirm copies the staged
 * bytes across, so the URL, still valid for minutes, can't change what was confirmed.
 */
@ExtendWith(MockitoExtension.class)
class S3FileStorageServiceTest {

    static final long MAX = 26214400L;
    static final String KEY = "deals/1/abc-passport.jpg";
    static final String INCOMING = "incoming/deals/1/abc-passport.jpg";

    @Mock S3Client client;
    @Mock S3Presigner presigner;

    S3FileStorageService storage;

    @BeforeEach
    void setUp() {
        storage = new S3FileStorageService(client, presigner, "bucket", MAX);
    }

    private void headReturns(String key, long size) {
        when(client.headObject(argThat((HeadObjectRequest r) -> r != null && key.equals(r.key()))))
                .thenReturn(HeadObjectResponse.builder().contentLength(size).build());
    }

    private void headMissing(String key) {
        when(client.headObject(argThat((HeadObjectRequest r) -> r != null && key.equals(r.key()))))
                .thenThrow(NoSuchKeyException.builder().build());
    }

    @Test
    void theUploadUrlIsSignedForTheStagingKey() throws Exception {
        PresignedPutObjectRequest signed = mock(PresignedPutObjectRequest.class);
        when(signed.url()).thenReturn(new URL("https://s3.example/put"));
        ArgumentCaptor<PutObjectPresignRequest> captor = ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        when(presigner.presignPutObject(captor.capture())).thenReturn(signed);

        storage.presignIncomingUpload(KEY, "image/jpeg", 1234L, Duration.ofMinutes(5));

        assertThat(captor.getValue().putObjectRequest().key()).isEqualTo(INCOMING);
    }

    @Test
    void promoteCopiesTheStagedBytesAcrossAndDropsTheStagingObject() {
        headReturns(KEY, 1234L);

        OptionalLong size = storage.promoteUpload(KEY);

        assertThat(size).hasValue(1234L);
        verify(client).copyObject(argThat((CopyObjectRequest r) ->
                INCOMING.equals(r.sourceKey()) && KEY.equals(r.destinationKey())));
        verify(client).deleteObject(argThat((DeleteObjectRequest r) -> INCOMING.equals(r.key())));
    }

    @Test
    void anUploadPresignedBeforeStagingIsStillAccepted() {
        when(client.copyObject(any(CopyObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
        headReturns(KEY, 99L);

        assertThat(storage.promoteUpload(KEY)).hasValue(99L);
        verify(client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void nothingUploadedIsEmpty() {
        when(client.copyObject(any(CopyObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
        headMissing(KEY);

        assertThat(storage.promoteUpload(KEY)).isEmpty();
    }

    /** The real signer, offline: S3 checks every signed header, so this pins the body's length. */
    @Test
    void theUploadUrlIsSignedForTheExactSize() {
        try (S3Presigner real = S3Presigner.builder().region(Region.AP_SOUTHEAST_2)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("id", "secret")))
                .build()) {
            String url = new S3FileStorageService(client, real, "bucket", MAX)
                    .presignIncomingUpload(KEY, "image/jpeg", 1234L, Duration.ofMinutes(5));

            assertThat(url).contains("X-Amz-SignedHeaders=content-length%3Bcontent-type%3Bhost");
        }
    }

    /** What opens in a tab is served as a type we chose, never as the one the uploader claimed. */
    @Test
    void theViewUrlOpensInTheBrowserAsASafeType() {
        try (S3Presigner real = S3Presigner.builder().region(Region.AP_SOUTHEAST_2)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("id", "secret")))
                .build()) {
            S3FileStorageService signing = new S3FileStorageService(client, real, "bucket", MAX);

            assertThat(signing.presignView(KEY, "pass\"port.jpg", "IMAGE/JPG; charset=x", Duration.ofMinutes(5)))
                    .contains("response-content-disposition=inline%3B%20filename%3D%22pass_port.jpg%22")
                    .contains("response-content-type=image%2Fjpeg")
                    .contains("response-cache-control=private%2C%20no-store")
                    .contains("X-Amz-Expires=300");
            assertThat(signing.presignDownload(KEY, "passport.jpg", Duration.ofMinutes(5)))
                    .contains("response-content-disposition=attachment%3B")
                    .doesNotContain("response-content-type");
        }
    }

    @Test
    void aFileThatCouldRunScriptOrCannotBeShownIsNotViewable() {
        for (String type : new String[]{"text/html", "image/svg+xml", "application/xhtml+xml", "image/heic",
                "application/octet-stream", "", null}) {
            assertThatThrownBy(() -> storage.presignView(KEY, "file", type, Duration.ofMinutes(5)))
                    .as(String.valueOf(type)).isInstanceOf(BadRequestException.class);
        }
        verify(presigner, never()).presignGetObject(any(GetObjectPresignRequest.class));
    }

    @Test
    void anObjectOverTheLimitIsDeletedAndRefused() {
        headReturns(KEY, MAX + 1);

        assertThatThrownBy(() -> storage.promoteUpload(KEY))
                .isInstanceOf(BadRequestException.class).hasMessage("File exceeds 25 MB limit");

        verify(client).deleteObject(argThat((DeleteObjectRequest r) -> INCOMING.equals(r.key())));
        verify(client).deleteObject(argThat((DeleteObjectRequest r) -> KEY.equals(r.key())));
    }

    @Test
    void anObjectExactlyAtTheLimitIsAccepted() {
        headReturns(KEY, MAX);

        assertThat(storage.promoteUpload(KEY)).hasValue(MAX);
        verify(client, never()).deleteObject(argThat((DeleteObjectRequest r) -> KEY.equals(r.key())));
    }

    /** Only the start is fetched, however large the file. */
    @Test
    void readingTheHeadAsksForNoMoreThanThat() {
        when(client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), new byte[]{1, 2}));
        assertThat(storage.readHead(KEY, 1024)).containsExactly(1, 2);
        verify(client).getObjectAsBytes(argThat((GetObjectRequest r) ->
                KEY.equals(r.key()) && "bytes=0-1023".equals(r.range())));
    }
}
