package io.github.saibende.fileroute.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.internal.storage.S3StorageProvider;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exercises the S3-compatible provider and the completion flow against a real MinIO container.
 *
 * <p>The container image can be overridden with the {@code fileroute.test.minio.image} system
 * property. Tests are skipped when Docker or a usable MinIO image is unavailable.
 */
@SpringBootTest(
    classes = S3MinioIntegrationTest.TestApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class S3MinioIntegrationTest {

  private static final String MINIO_IMAGE_PROPERTY = "fileroute.test.minio.image";
  private static final String MINIO_USER = "fileroute-test";
  private static final String MINIO_PASSWORD = "fileroute-test-secret";
  private static final String BUCKET = "uploads";
  private static final String PREFIX = "tenant/uploads/";
  private static final String PUBLIC_BASE_URL = "https://cdn.example.com/files";
  private static final String SECRET = "0123456789abcdef0123456789abcdef";
  private static final String BASE_PATH = "/api/uploads";

  private static final MinIOContainer MINIO = startMinio();

  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(10))
          .build();

  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @Autowired MockMvc mockMvc;

  @Autowired ApplicationContext applicationContext;

  @Autowired StorageProvider storageProvider;

  @Autowired S3Client s3Client;

  @DynamicPropertySource
  static void minioProperties(DynamicPropertyRegistry registry) {
    registry.add("fileroute.provider", () -> "s3");
    registry.add("fileroute.base-path", () -> BASE_PATH);
    registry.add("fileroute.signing-secret", () -> SECRET);
    registry.add("fileroute.upload-url-ttl", () -> "15m");
    registry.add("fileroute.completion-token-ttl", () -> "1h");
    registry.add("fileroute.s3.bucket", () -> BUCKET);
    registry.add("fileroute.s3.region", () -> "us-east-1");
    registry.add("fileroute.s3.endpoint", S3MinioIntegrationTest::s3Endpoint);
    registry.add("fileroute.s3.path-style-access", () -> "true");
    registry.add("fileroute.s3.prefix", () -> PREFIX);
    registry.add("fileroute.s3.public-base-url", () -> PUBLIC_BASE_URL);
  }

  @BeforeEach
  void requireMinioAndCreateBucket() {
    Assumptions.assumeTrue(
        MINIO != null, "Docker with a usable MinIO image is required for S3 integration tests");
    try {
      s3Client.createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
    } catch (S3Exception exception) {
      if (exception.statusCode() != 409) {
        throw exception;
      }
    }
  }

  @AfterAll
  static void stopMinio() {
    if (MINIO != null) {
      MINIO.stop();
    }
  }

  @Test
  void usesApplicationProvidedS3Beans() {
    assertThat(applicationContext.getBean(S3Client.class))
        .isSameAs(applicationContext.getBean("minioS3Client"));
    assertThat(applicationContext.getBean(S3Presigner.class))
        .isSameAs(applicationContext.getBean("minioS3Presigner"));
    assertThat(applicationContext.getBean(StorageProvider.class))
        .isInstanceOf(S3StorageProvider.class);
  }

  @Test
  void presignsUploadsVerifiesAndDeletesPrefixedObjectsAgainstMinio() throws Exception {
    String key = "user-avatar/2026/12/minio-provider-flow.png";
    byte[] bytes = pngBytes("minio-provider-flow".getBytes(StandardCharsets.UTF_8));

    PresignedUpload upload =
        storageProvider.presign(
            new PresignRequest(
                "user-avatar",
                "upload-direct",
                key,
                bytes.length,
                "image/png",
                "avatar.png",
                "token"));

    assertThat(upload.method()).isEqualTo("PUT");
    assertThat(upload.url().getRawPath()).isEqualTo("/" + BUCKET + "/" + PREFIX + key);
    assertThat(upload.url().getRawQuery()).contains("X-Amz-Expires=900").doesNotContain("token");
    assertThat(upload.headers())
        .containsEntry(HttpHeaders.CONTENT_TYPE, "image/png")
        .doesNotContainKeys(HttpHeaders.HOST, HttpHeaders.AUTHORIZATION);

    HttpResponse<String> response = upload(upload.url(), upload.method(), upload.headers(), bytes);
    assertThat(response.statusCode()).isEqualTo(200);

    StorageObject stored = storageProvider.stat(key).orElseThrow();
    assertThat(stored.key()).isEqualTo(key);
    assertThat(stored.size()).isEqualTo(bytes.length);
    assertThat(stored.contentType()).isEqualTo("image/png");
    assertThat(stored.etag()).isNotBlank();
    assertThat(stored.publicUrl()).isEqualTo(PUBLIC_BASE_URL + "/" + PREFIX + key);

    assertThat(
            s3Client
                .headObject(HeadObjectRequest.builder().bucket(BUCKET).key(PREFIX + key).build())
                .contentLength())
        .isEqualTo(bytes.length);
    assertThat(storageProvider.stat("user-avatar/2026/12/missing.png")).isEmpty();

    storageProvider.delete(key);
    assertThat(storageProvider.stat(key)).isEmpty();
    storageProvider.delete(key);
  }

  @Test
  void completesARealMinioUploadThroughTheController() throws Exception {
    byte[] bytes = pngBytes("minio-controller-flow".getBytes(StandardCharsets.UTF_8));
    Map<String, Object> upload = presign(bytes.length);
    String uploadId = (String) upload.get("uploadId");
    String token = (String) upload.get("token");
    URI uploadUrl = URI.create((String) upload.get("url"));
    String key = objectKeyFrom(uploadUrl);

    assertThat(upload.get("method")).isEqualTo("PUT");
    assertThat(uploadUrl.toString()).doesNotContain(token);
    assertThat(uploadUrl.getRawPath()).isEqualTo("/" + BUCKET + "/" + PREFIX + key);

    HttpResponse<String> response =
        upload(uploadUrl, (String) upload.get("method"), map(upload.get("headers")), bytes);
    assertThat(response.statusCode()).isEqualTo(200);

    try {
      MvcResult completeResult =
          mockMvc
              .perform(
                  post(BASE_PATH + "/user-avatar/complete")
                      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content("{\"uploadId\":\"" + uploadId + "\"}"))
              .andExpect(status().isOk())
              .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
              .andExpect(jsonPath("$.uploadId").value(uploadId))
              .andExpect(jsonPath("$.file.key").value(key))
              .andExpect(jsonPath("$.file.originalFilename").value("avatar.png"))
              .andExpect(jsonPath("$.file.size").value(bytes.length))
              .andExpect(jsonPath("$.file.contentType").value("image/png"))
              .andExpect(jsonPath("$.serverData.note").value("minio-flow"))
              .andExpect(jsonPath("$.serverData.key").value(key))
              .andReturn();

      Map<String, Object> complete = readJson(completeResult);
      Map<String, Object> file = map(complete.get("file"));
      Map<String, Object> serverData = map(complete.get("serverData"));
      assertThat(file.get("publicUrl")).isEqualTo(PUBLIC_BASE_URL + "/" + PREFIX + key);
      assertThat(serverData.get("publicUrl")).isEqualTo(file.get("publicUrl"));
      assertThat(storageProvider.stat(key)).isPresent();
      assertThat(
              s3Client
                  .headObject(HeadObjectRequest.builder().bucket(BUCKET).key(PREFIX + key).build())
                  .contentLength())
          .isEqualTo(bytes.length);
    } finally {
      storageProvider.delete(key);
    }
    assertThat(storageProvider.stat(key)).isEmpty();
  }

  @Test
  void rejectsSizeMismatchAndDeletesTheRejectedMinioObject() throws Exception {
    byte[] bytes = "short".getBytes(StandardCharsets.UTF_8);
    long declaredSize = bytes.length + 5L;
    Map<String, Object> upload = presign(declaredSize);
    String uploadId = (String) upload.get("uploadId");
    String token = (String) upload.get("token");
    URI uploadUrl = URI.create((String) upload.get("url"));
    String key = objectKeyFrom(uploadUrl);

    HttpResponse<String> response =
        upload(uploadUrl, (String) upload.get("method"), map(upload.get("headers")), bytes);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(storageProvider.stat(key)).isPresent();

    mockMvc
        .perform(
            post(BASE_PATH + "/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"" + uploadId + "\"}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("SIZE_MISMATCH"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(uploadId));

    assertThat(storageProvider.stat(key)).isEmpty();
  }

  private Map<String, Object> presign(long size) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post(BASE_PATH + "/user-avatar/presign")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"files\":[{\"name\":\"avatar.png\",\"size\":"
                            + size
                            + ",\"type\":\"image/png\"}]}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.uploads.length()").value(1))
            .andReturn();
    Map<String, Object> response = readJson(result);
    return map(list(response.get("uploads")).get(0));
  }

  private Map<String, Object> readJson(MvcResult result) throws Exception {
    return jsonMapper.readValue(
        result.getResponse().getContentAsByteArray(), new TypeReference<Map<String, Object>>() {});
  }

  private static String objectKeyFrom(URI uploadUrl) {
    String objectPath = "/" + BUCKET + "/" + PREFIX;
    assertThat(uploadUrl.getRawPath()).startsWith(objectPath);
    return uploadUrl.getRawPath().substring(objectPath.length());
  }

  private static HttpResponse<String> upload(
      URI url, String method, Map<?, ?> headers, byte[] bytes)
      throws IOException, InterruptedException {
    HttpRequest.Builder request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(30));
    headers.forEach((name, value) -> request.header(String.valueOf(name), String.valueOf(value)));
    request.method(method, HttpRequest.BodyPublishers.ofByteArray(bytes));
    return HTTP_CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static byte[] pngBytes(byte[] body) {
    byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    byte[] combined = new byte[png.length + body.length];
    System.arraycopy(png, 0, combined, 0, png.length);
    System.arraycopy(body, 0, combined, png.length, body.length);
    return combined;
  }

  private static String s3Endpoint() {
    return MINIO == null ? "http://localhost:9000" : MINIO.getS3URL();
  }

  private static MinIOContainer startMinio() {
    try {
      if (!DockerClientFactory.instance().isDockerAvailable()) {
        return null;
      }
    } catch (RuntimeException exception) {
      return null;
    }

    List<String> images = new ArrayList<>();
    String override = System.getProperty(MINIO_IMAGE_PROPERTY);
    if (override != null && !override.isBlank()) {
      images.add(override.trim());
    } else {
      // MinIO's community image is no longer published in the minio/minio Docker Hub repository.
      images.add("pgsty/minio:RELEASE.2026-08-04T00-00-00Z");
      images.add("minio/minio:RELEASE.2025-04-22T22-12-26Z");
    }

    RuntimeException lastFailure = null;
    for (String image : images) {
      MinIOContainer container = null;
      try {
        DockerImageName imageName =
            DockerImageName.parse(image).asCompatibleSubstituteFor("minio/minio");
        container =
            new MinIOContainer(imageName).withUserName(MINIO_USER).withPassword(MINIO_PASSWORD);
        container.start();
        return container;
      } catch (RuntimeException exception) {
        lastFailure = exception;
        if (container != null) {
          try {
            container.stop();
          } catch (RuntimeException ignored) {
            // Best-effort cleanup before trying the next image.
          }
        }
      }
    }

    System.err.println(
        "MinIO Testcontainer is unavailable; S3 integration tests will be skipped: " + lastFailure);
    return null;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object value) {
    return (List<Object>) value;
  }

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({TestRouter.class, MinioClientsConfiguration.class})
  static class TestApplication {}

  @TestConfiguration(proxyBeanMethods = false)
  static class MinioClientsConfiguration {

    @Bean
    S3Client minioS3Client() {
      return S3Client.builder()
          .region(Region.US_EAST_1)
          .endpointOverride(URI.create(s3Endpoint()))
          .credentialsProvider(credentials())
          .forcePathStyle(true)
          .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
          .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
          .build();
    }

    @Bean
    S3Presigner minioS3Presigner() {
      return S3Presigner.builder()
          .region(Region.US_EAST_1)
          .endpointOverride(URI.create(s3Endpoint()))
          .credentialsProvider(credentials())
          .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
          .build();
    }

    private static StaticCredentialsProvider credentials() {
      return StaticCredentialsProvider.create(
          AwsBasicCredentials.create(MINIO_USER, MINIO_PASSWORD));
    }
  }

  @FileRouter
  static class TestRouter {

    @FileRoute(
        slug = "user-avatar",
        description = "User profile avatar",
        maxSize = "1MB",
        maxFiles = 1,
        allowedTypes = {"image/png"})
    public FileRouteHandler<UploadMeta, UploadResult> avatarUpload() {
      return new FileRouteHandler<>(
          context -> new UploadMeta("minio-flow"),
          (file, metadata) ->
              new UploadResult(
                  file.key(), file.size(), metadata.note(), file.publicUrl().orElse(null)));
    }
  }

  record UploadMeta(String note) {}

  record UploadResult(String key, long size, String note, String publicUrl) {}
}
