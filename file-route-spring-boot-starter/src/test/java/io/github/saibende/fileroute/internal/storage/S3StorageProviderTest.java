package io.github.saibende.fileroute.internal.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

class S3StorageProviderTest {

  private static final Instant NOW = Instant.parse("2026-12-19T09:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String KEY = "user-avatar/2026/12/upload-1.png";
  private static final String BUCKET = "uploads";

  @Test
  void presignsPrefixedPathStylePutTargetWithoutChecksumHeaders() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPrefix("tenant/uploads");
    properties.getS3().setPublicBaseUrl("https://cdn.example.com/files/");
    try (S3Presigner presigner = presigner();
        S3Client client = mock(S3Client.class)) {
      S3StorageProvider provider = new S3StorageProvider(client, presigner, properties, CLOCK);

      PresignedUpload upload = provider.presign(request(KEY, "completion-token"));

      assertThat(upload.url().toString())
          .startsWith("http://localhost:9000/uploads/tenant/uploads/" + KEY + "?")
          .doesNotContain("completion-token");
      assertThat(upload.url().getPath()).isEqualTo("/uploads/tenant/uploads/" + KEY);
      assertThat(upload.url().getRawQuery())
          .contains("X-Amz-Expires=900")
          .contains("X-Amz-SignedHeaders=content-type%3Bhost")
          .doesNotContainIgnoringCase("checksum");
      assertThat(upload.method()).isEqualTo("PUT");
      assertThat(upload.headers()).containsExactlyEntriesOf(Map.of("Content-Type", "image/png"));
      assertThat(upload.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }
  }

  @Test
  void presignsPathStylePostTargetWithSignedPolicyAndExactLengthRange() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPresignedPost(true);
    AwsCredentialsProvider credentials =
        StaticCredentialsProvider.create(AwsBasicCredentials.create("test-access", "test-secret"));
    S3StorageProvider provider =
        new S3StorageProvider(
            mock(S3Client.class), mock(S3Presigner.class), credentials, properties, CLOCK);

    PresignedUpload upload = provider.presign(request(KEY, "completion-token"));

    assertThat(upload.url()).isEqualTo(URI.create("http://localhost:9000/uploads/"));
    assertThat(upload.method()).isEqualTo("POST");
    assertThat(upload.headers()).isEmpty();
    assertThat(upload.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    assertThat(upload.fields())
        .containsEntry("key", "uploads/" + KEY)
        .containsEntry("Content-Type", "image/png")
        .containsEntry("x-amz-algorithm", "AWS4-HMAC-SHA256")
        .containsEntry("x-amz-credential", "test-access/20261219/us-east-1/s3/aws4_request")
        .containsEntry("x-amz-date", "20261219T090000Z")
        .containsEntry(
            "policy",
            "eyJleHBpcmF0aW9uIjoiMjAyNi0xMi0xOVQwOToxNTowMFoiLCJjb25kaXRpb25zIjpbeyJidWNr"
                + "ZXQiOiJ1cGxvYWRzIn0seyJrZXkiOiJ1cGxvYWRzL3VzZXItYXZhdGFyLzIwMjYvMTIvdXBsb2Fk"
                + "LTEucG5nIn0seyJDb250ZW50LVR5cGUiOiJpbWFnZS9wbmcifSxbImNvbnRlbnQtbGVuZ3RoLXJh"
                + "bmdlIiwxMSwxMV0seyJ4LWFtei1hbGdvcml0aG0iOiJBV1M0LUhNQUMtU0hBMjU2In0seyJ4LWFt"
                + "ei1jcmVkZW50aWFsIjoidGVzdC1hY2Nlc3MvMjAyNjEyMTkvdXMtZWFzdC0xL3MzL2F3czRfcmVx"
                + "dWVzdCJ9LHsieC1hbXotZGF0ZSI6IjIwMjYxMjE5VDA5MDAwMFoifV19")
        .containsEntry(
            "x-amz-signature", "930e182e85050d66fa43a39c972ee91d9648c014dcfacd4b22d6bc1d25c98d8b")
        .doesNotContainKeys("x-amz-security-token");
    assertThat(upload.toString())
        .doesNotContain(upload.fields().get("policy"))
        .doesNotContain(upload.fields().get("x-amz-signature"))
        .doesNotContain("completion-token");
  }

  @Test
  void presignsVirtualHostedPostTargetWithSessionCredentials() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPresignedPost(true);
    properties.getS3().setEndpoint(null);
    properties.getS3().setPathStyleAccess(false);
    properties.getS3().setPrefix("");
    properties.getS3().setRegion("ap-south-1");
    AwsCredentialsProvider credentials =
        StaticCredentialsProvider.create(
            AwsSessionCredentials.create("test-access", "test-secret", "session-token"));
    S3StorageProvider provider =
        new S3StorageProvider(
            mock(S3Client.class), mock(S3Presigner.class), credentials, properties, CLOCK);

    PresignedUpload upload = provider.presign(request(KEY, "completion-token"));

    assertThat(upload.url()).isEqualTo(URI.create("https://uploads.s3.ap-south-1.amazonaws.com/"));
    assertThat(upload.fields())
        .containsEntry("key", KEY)
        .containsEntry("x-amz-credential", "test-access/20261219/ap-south-1/s3/aws4_request")
        .containsEntry("x-amz-security-token", "session-token");
    String policy =
        new String(
            java.util.Base64.getDecoder().decode(upload.fields().get("policy")),
            java.nio.charset.StandardCharsets.UTF_8);
    assertThat(policy)
        .contains("{\"bucket\":\"uploads\"}")
        .contains("{\"x-amz-security-token\":\"session-token\"}")
        .contains("[\"content-length-range\",11,11]");
  }

  @Test
  void wrapsPostCredentialFailuresWithoutLeakingCauseDetails() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPresignedPost(true);
    AwsCredentialsProvider credentials =
        () -> {
          throw new IllegalStateException("Unable to load credentials for account-secret");
        };
    S3StorageProvider provider =
        new S3StorageProvider(
            mock(S3Client.class), mock(S3Presigner.class), credentials, properties, CLOCK);

    assertThatThrownBy(() -> provider.presign(request(KEY, "completion-token")))
        .isInstanceOf(StorageException.class)
        .hasMessage("The upload target could not be created")
        .hasMessageNotContaining("account-secret")
        .hasCauseInstanceOf(IllegalStateException.class);
  }

  @Test
  void presignsPrefixedPathStyleDownloadTargetWithExpiry() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPrefix("tenant/uploads");
    try (S3Presigner presigner = presigner();
        S3Client client = mock(S3Client.class)) {
      S3StorageProvider provider = new S3StorageProvider(client, presigner, properties, CLOCK);

      PresignedDownload download = provider.presignDownload(KEY, Duration.ofMinutes(5));

      assertThat(download.url().toString())
          .startsWith("http://localhost:9000/uploads/tenant/uploads/" + KEY + "?");
      assertThat(download.url().getPath()).isEqualTo("/uploads/tenant/uploads/" + KEY);
      assertThat(download.url().getRawQuery())
          .contains("X-Amz-Expires=300")
          .contains("X-Amz-Signature=");
      assertThat(download.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
      assertThat(download.toString()).doesNotContain("X-Amz-Signature").doesNotContain(KEY);
    }
  }

  @Test
  void validatesDownloadKeyAndTtlBeforeCallingPresigner() {
    S3Presigner presigner = mock(S3Presigner.class);
    S3StorageProvider provider =
        new S3StorageProvider(mock(S3Client.class), presigner, s3Properties(), CLOCK);

    assertThatThrownBy(() -> provider.presignDownload(KEY, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ttl must be greater than zero");
    assertThatThrownBy(() -> provider.presignDownload(KEY, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ttl must be greater than zero");
    assertThatThrownBy(() -> provider.presignDownload(KEY, Duration.ofDays(8)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ttl must not exceed 7 days");
    assertThatThrownBy(() -> provider.presignDownload("../escape.png", Duration.ofMinutes(5)))
        .isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(presigner);
  }

  @Test
  void wrapsDownloadPresignerFailuresAndRejectsNullResponses() {
    S3Presigner presigner = mock(S3Presigner.class);
    when(presigner.presignGetObject(any(GetObjectPresignRequest.class)))
        .thenThrow(new IllegalStateException("Unable to load credentials for account-secret"));
    S3StorageProvider provider =
        new S3StorageProvider(mock(S3Client.class), presigner, s3Properties(), CLOCK);

    assertThatThrownBy(() -> provider.presignDownload(KEY, Duration.ofMinutes(5)))
        .isInstanceOf(StorageException.class)
        .hasMessage("The download target could not be created")
        .hasMessageNotContaining("account-secret")
        .hasCauseInstanceOf(IllegalStateException.class);

    S3Presigner nullPresigner = mock(S3Presigner.class);
    when(nullPresigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(null);
    S3StorageProvider nullProvider =
        new S3StorageProvider(mock(S3Client.class), nullPresigner, s3Properties(), CLOCK);

    assertThatThrownBy(() -> nullProvider.presignDownload(KEY, Duration.ofMinutes(5)))
        .isInstanceOf(StorageException.class)
        .hasMessage("The download target could not be created");
  }

  @Test
  void statsPrefixedObjectAndResolvesPublicUrl() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPublicBaseUrl("https://cdn.example.com/static/");
    S3Client client = mock(S3Client.class);
    when(client.headObject(any(HeadObjectRequest.class)))
        .thenReturn(
            HeadObjectResponse.builder()
                .contentLength(11L)
                .contentType("image/png")
                .eTag("\"etag-1\"")
                .build());
    S3StorageProvider provider =
        new S3StorageProvider(client, mock(S3Presigner.class), properties, CLOCK);

    Optional<StorageObject> found = provider.stat(KEY);

    assertThat(found).isPresent();
    StorageObject object = found.orElseThrow();
    assertThat(object.key()).isEqualTo(KEY);
    assertThat(object.size()).isEqualTo(11L);
    assertThat(object.contentType()).isEqualTo("image/png");
    assertThat(object.etag()).isEqualTo("\"etag-1\"");
    assertThat(object.publicUrl()).isEqualTo("https://cdn.example.com/static/uploads/" + KEY);
    ArgumentCaptor<HeadObjectRequest> captor = ArgumentCaptor.forClass(HeadObjectRequest.class);
    verify(client).headObject(captor.capture());
    assertThat(captor.getValue().bucket()).isEqualTo(BUCKET);
    assertThat(captor.getValue().key()).isEqualTo("uploads/" + KEY);
  }

  @Test
  void omitsPublicUrlAndDefaultsMissingContentTypeWhenNoPrefixIsConfigured() {
    FileRouteProperties properties = s3Properties();
    properties.getS3().setPrefix("");
    S3Client client = mock(S3Client.class);
    when(client.headObject(any(HeadObjectRequest.class)))
        .thenReturn(
            HeadObjectResponse.builder().contentLength(5L).contentType(" ").eTag(" ").build());
    S3StorageProvider provider =
        new S3StorageProvider(client, mock(S3Presigner.class), properties, CLOCK);

    StorageObject object = provider.stat(KEY).orElseThrow();

    assertThat(object.publicUrl()).isNull();
    assertThat(object.contentType()).isEqualTo("application/octet-stream");
    assertThat(object.etag()).isNull();
    ArgumentCaptor<HeadObjectRequest> captor = ArgumentCaptor.forClass(HeadObjectRequest.class);
    verify(client).headObject(captor.capture());
    assertThat(captor.getValue().key()).isEqualTo(KEY);
  }

  @Test
  void returnsEmptyWhenHeadReportsNotFound() {
    List<RuntimeException> notFound =
        List.of(
            NoSuchKeyException.builder().statusCode(404).build(),
            S3Exception.builder().statusCode(404).build());

    for (RuntimeException exception : notFound) {
      S3Client client = mock(S3Client.class);
      when(client.headObject(any(HeadObjectRequest.class))).thenThrow(exception);
      S3StorageProvider provider =
          new S3StorageProvider(client, mock(S3Presigner.class), s3Properties(), CLOCK);

      assertThat(provider.stat(KEY)).isEmpty();
    }
  }

  @Test
  void wrapsHeadFailuresWithoutLeakingBackendDetails() {
    S3Client client = mock(S3Client.class);
    when(client.headObject(any(HeadObjectRequest.class)))
        .thenThrow(
            S3Exception.builder()
                .statusCode(403)
                .message("AccessDenied for secret-bucket with credential material")
                .build());
    S3StorageProvider provider =
        new S3StorageProvider(client, mock(S3Presigner.class), s3Properties(), CLOCK);

    assertThatThrownBy(() -> provider.stat(KEY))
        .isInstanceOf(StorageException.class)
        .hasMessage("Stored object metadata could not be read")
        .hasMessageNotContaining("secret-bucket")
        .hasCauseInstanceOf(S3Exception.class);
  }

  @Test
  void deletesPrefixedObjectAndWrapsFailures() {
    S3Client client = mock(S3Client.class);
    when(client.deleteObject(any(DeleteObjectRequest.class)))
        .thenReturn(DeleteObjectResponse.builder().build());
    S3StorageProvider provider =
        new S3StorageProvider(client, mock(S3Presigner.class), s3Properties(), CLOCK);

    provider.delete(KEY);

    ArgumentCaptor<DeleteObjectRequest> captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
    verify(client).deleteObject(captor.capture());
    assertThat(captor.getValue().bucket()).isEqualTo(BUCKET);
    assertThat(captor.getValue().key()).isEqualTo("uploads/" + KEY);

    S3Client failingClient = mock(S3Client.class);
    when(failingClient.deleteObject(any(DeleteObjectRequest.class)))
        .thenThrow(S3Exception.builder().statusCode(500).build());
    S3StorageProvider failingProvider =
        new S3StorageProvider(failingClient, mock(S3Presigner.class), s3Properties(), CLOCK);

    assertThatThrownBy(() -> failingProvider.delete(KEY))
        .isInstanceOf(StorageException.class)
        .hasMessage("Stored object could not be deleted")
        .hasCauseInstanceOf(S3Exception.class);
  }

  @Test
  void readsPrefixedObjectPrefixWithRangeRequestAndWrapsFailures() {
    S3Client client = mock(S3Client.class);
    byte[] stored = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 1, 2};
    when(client.getObjectAsBytes(any(GetObjectRequest.class)))
        .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), stored));
    S3StorageProvider provider =
        new S3StorageProvider(client, mock(S3Presigner.class), s3Properties(), CLOCK);

    byte[] prefix = provider.readPrefix(KEY, 4).orElseThrow();

    assertThat(prefix).containsExactly((byte) 0x89, 0x50, 0x4E, 0x47);
    ArgumentCaptor<GetObjectRequest> captor = ArgumentCaptor.forClass(GetObjectRequest.class);
    verify(client).getObjectAsBytes(captor.capture());
    assertThat(captor.getValue().bucket()).isEqualTo(BUCKET);
    assertThat(captor.getValue().key()).isEqualTo("uploads/" + KEY);
    assertThat(captor.getValue().range()).isEqualTo("bytes=0-3");

    S3Client failingClient = mock(S3Client.class);
    when(failingClient.getObjectAsBytes(any(GetObjectRequest.class)))
        .thenThrow(S3Exception.builder().statusCode(403).message("secret-material").build());
    S3StorageProvider failingProvider =
        new S3StorageProvider(failingClient, mock(S3Presigner.class), s3Properties(), CLOCK);
    assertThatThrownBy(() -> failingProvider.readPrefix(KEY, 4))
        .isInstanceOf(StorageException.class)
        .hasMessage("Stored object could not be read")
        .hasMessageNotContaining("secret-material");

    assertThatThrownBy(() -> provider.readPrefix(KEY, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void wrapsPresignerFailuresWithoutLeakingCauseDetails() {
    S3Presigner presigner = mock(S3Presigner.class);
    when(presigner.presignPutObject(any(PutObjectPresignRequest.class)))
        .thenThrow(new IllegalStateException("Unable to load credentials for account-secret"));
    S3StorageProvider provider =
        new S3StorageProvider(mock(S3Client.class), presigner, s3Properties(), CLOCK);

    assertThatThrownBy(() -> provider.presign(request(KEY, "completion-token")))
        .isInstanceOf(StorageException.class)
        .hasMessage("The upload target could not be created")
        .hasMessageNotContaining("account-secret")
        .hasCauseInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectsNullPresignerResponse() {
    S3Presigner presigner = mock(S3Presigner.class);
    when(presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(null);
    S3StorageProvider provider =
        new S3StorageProvider(mock(S3Client.class), presigner, s3Properties(), CLOCK);

    assertThatThrownBy(() -> provider.presign(request(KEY, "completion-token")))
        .isInstanceOf(StorageException.class)
        .hasMessage("The upload target could not be created");
  }

  @Test
  void rejectsUnsafeKeysBeforeCallingStorage() {
    S3Client client = mock(S3Client.class);
    S3Presigner presigner = mock(S3Presigner.class);
    S3StorageProvider provider = new S3StorageProvider(client, presigner, s3Properties(), CLOCK);
    List<String> keys =
        List.of(
            "../escape.png",
            "/absolute.png",
            "a/../../b.png",
            "a\\b.png",
            "a//b.png",
            ".fileroute-meta/file.png",
            "a/./b.png",
            "a:b.png",
            "",
            " ");

    for (String key : keys) {
      assertThatThrownBy(() -> provider.stat(key)).isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> provider.delete(key)).isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> provider.presign(request(key, "token")))
          .isInstanceOf(IllegalArgumentException.class);
      assertThatThrownBy(() -> provider.presignDownload(key, Duration.ofMinutes(5)))
          .isInstanceOf(IllegalArgumentException.class);
    }
    verifyNoInteractions(client);
    verifyNoInteractions(presigner);
  }

  @Test
  void rejectsInvalidConfiguration() {
    assertConfigurationFailure(properties -> properties.setS3(null), "fileroute.s3 settings");
    assertConfigurationFailure(
        properties -> properties.getS3().setBucket(" "), "fileroute.s3.bucket");
    assertConfigurationFailure(
        properties -> properties.getS3().setRegion(""), "fileroute.s3.region");
    assertConfigurationFailure(
        properties -> properties.setUploadUrlTtl(null),
        "fileroute.upload-url-ttl must be greater than zero");
    assertConfigurationFailure(
        properties -> properties.setUploadUrlTtl(Duration.ZERO),
        "fileroute.upload-url-ttl must be greater than zero");
    assertConfigurationFailure(
        properties -> properties.setUploadUrlTtl(Duration.ofSeconds(-1)),
        "fileroute.upload-url-ttl must be greater than zero");

    for (String prefix :
        List.of("/uploads", "uploads//nested", "../uploads", "a\\b", "a?b", "a#b", "  ")) {
      assertConfigurationFailure(
          properties -> properties.getS3().setPrefix(prefix), "fileroute.s3.prefix");
    }
    for (String publicBaseUrl :
        List.of(
            "ftp://cdn.example.com",
            "https://cdn.example.com?query=1",
            "https://cdn.example.com#fragment",
            "https://user:password@cdn.example.com",
            "https://cdn.example.com/ ",
            "not a url")) {
      assertConfigurationFailure(
          properties -> properties.getS3().setPublicBaseUrl(publicBaseUrl),
          "fileroute.s3.public-base-url");
    }
  }

  private static void assertConfigurationFailure(
      java.util.function.Consumer<FileRouteProperties> customizer, String expectedError) {
    FileRouteProperties properties = s3Properties();
    customizer.accept(properties);
    assertThatThrownBy(
            () ->
                new S3StorageProvider(
                    mock(S3Client.class), mock(S3Presigner.class), properties, CLOCK))
        .isInstanceOf(FileRouteConfigurationException.class)
        .hasMessageContaining(expectedError);
  }

  private static FileRouteProperties s3Properties() {
    FileRouteProperties properties = new FileRouteProperties();
    properties.setProvider("s3");
    properties.setBasePath("/api/uploads");
    properties.setSigningSecret("0123456789abcdef0123456789abcdef");
    properties.setUploadUrlTtl(Duration.ofMinutes(15));
    properties.getS3().setBucket(BUCKET);
    properties.getS3().setRegion("us-east-1");
    properties.getS3().setEndpoint("http://localhost:9000");
    properties.getS3().setPathStyleAccess(true);
    properties.getS3().setPrefix("uploads/");
    return properties;
  }

  private static PresignRequest request(String key, String token) {
    return new PresignRequest(
        "user-avatar", "upload-1", key, 11L, "image/png", "avatar.png", token);
  }

  private static S3Presigner presigner() {
    return S3Presigner.builder()
        .region(Region.US_EAST_1)
        .credentialsProvider(
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create("test-access", "test-secret")))
        .endpointOverride(URI.create("http://localhost:9000"))
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
        .build();
  }
}
