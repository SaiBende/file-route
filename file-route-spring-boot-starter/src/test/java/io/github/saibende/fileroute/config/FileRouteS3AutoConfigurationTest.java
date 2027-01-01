package io.github.saibende.fileroute.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.internal.storage.LocalStorageController;
import io.github.saibende.fileroute.internal.storage.LocalStorageProvider;
import io.github.saibende.fileroute.internal.storage.S3StorageProvider;
import io.github.saibende.fileroute.internal.web.FileRouteController;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

class FileRouteS3AutoConfigurationTest {

  private static final String SECRET = "0123456789abcdef0123456789abcdef";
  private static final String PREFIX = "tenant/uploads/";

  private WebApplicationContextRunner s3Runner() {
    return new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                FileRouteS3AutoConfiguration.class, FileRouteAutoConfiguration.class))
        .withPropertyValues(
            "fileroute.provider=s3",
            "fileroute.signing-secret=" + SECRET,
            "fileroute.upload-url-ttl=15m",
            "fileroute.s3.bucket=uploads",
            "fileroute.s3.region=us-east-1",
            "fileroute.s3.endpoint=http://localhost:9000",
            "fileroute.s3.path-style-access=true",
            "fileroute.s3.prefix=" + PREFIX,
            "fileroute.s3.public-base-url=https://cdn.example.com/files/");
  }

  @Test
  void wiresDefaultS3ProviderWithCompatibleClientAndPresignerSettings() {
    s3Runner()
        .withSystemProperties(
            "aws.accessKeyId=test-access-key", "aws.secretAccessKey=test-secret-key")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context).hasSingleBean(S3StorageProvider.class);
              assertThat(context).hasSingleBean(S3Client.class);
              assertThat(context).hasSingleBean(S3Presigner.class);
              assertThat(context).hasSingleBean(AwsCredentialsProvider.class);
              assertThat(context).hasSingleBean(FileRouteController.class);
              assertThat(context).doesNotHaveBean(LocalStorageProvider.class);
              assertThat(context).doesNotHaveBean(LocalStorageController.class);
              assertThat(context.getBean(StorageProvider.class))
                  .isInstanceOf(S3StorageProvider.class);

              S3Client s3Client = context.getBean(S3Client.class);
              var clientConfiguration = s3Client.serviceClientConfiguration();
              assertThat(clientConfiguration.region()).isEqualTo(Region.US_EAST_1);
              assertThat(clientConfiguration.endpointOverride())
                  .contains(URI.create("http://localhost:9000"));
              assertThat(clientConfiguration.requestChecksumCalculation())
                  .isEqualTo(RequestChecksumCalculation.WHEN_REQUIRED);
              assertThat(clientConfiguration.responseChecksumValidation())
                  .isEqualTo(ResponseChecksumValidation.WHEN_REQUIRED);

              StorageProvider provider = context.getBean(StorageProvider.class);
              Instant before = Instant.now();
              PresignedUpload upload =
                  provider.presign(
                      new PresignRequest(
                          "user-avatar",
                          "upload-1",
                          "user-avatar/2026/12/upload-1.png",
                          11L,
                          "image/png",
                          "avatar.png",
                          "completion-token"));
              Instant after = Instant.now();

              assertThat(upload.url().getScheme()).isEqualTo("http");
              assertThat(upload.url().getHost()).isEqualTo("localhost");
              assertThat(upload.url().getPort()).isEqualTo(9000);
              assertThat(upload.url().getRawPath())
                  .isEqualTo("/uploads/" + PREFIX + "user-avatar/2026/12/upload-1.png");
              assertThat(upload.url().getRawQuery())
                  .contains("X-Amz-Expires=900")
                  .contains("X-Amz-SignedHeaders=content-type%3Bhost")
                  .doesNotContain("completion-token");
              assertThat(upload.method()).isEqualTo("PUT");
              assertThat(upload.headers())
                  .containsEntry(HttpHeaders.CONTENT_TYPE, "image/png")
                  .doesNotContainKeys(HttpHeaders.HOST, HttpHeaders.AUTHORIZATION);
              assertThat(upload.expiresAt())
                  .isBetween(
                      before.plus(Duration.ofMinutes(14)), after.plus(Duration.ofMinutes(16)));
            });
  }

  @Test
  void wiresPresignedPostTargetsUsingConfiguredCredentialsProvider() {
    s3Runner()
        .withPropertyValues("fileroute.s3.presigned-post=true")
        .withUserConfiguration(StaticCredentialsConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(AwsCredentialsProvider.class);
              StorageProvider provider = context.getBean(StorageProvider.class);

              PresignedUpload upload =
                  provider.presign(
                      new PresignRequest(
                          "user-avatar",
                          "upload-1",
                          "user-avatar/2026/12/upload-1.png",
                          11L,
                          "image/png",
                          "avatar.png",
                          "completion-token"));

              assertThat(upload.url()).isEqualTo(URI.create("http://localhost:9000/uploads/"));
              assertThat(upload.method()).isEqualTo("POST");
              assertThat(upload.headers()).isEmpty();
              assertThat(upload.fields())
                  .containsEntry("key", PREFIX + "user-avatar/2026/12/upload-1.png")
                  .containsEntry("Content-Type", "image/png")
                  .containsEntry("x-amz-algorithm", "AWS4-HMAC-SHA256")
                  .containsKeys("policy", "x-amz-signature");
              String amzDate = upload.fields().get("x-amz-date");
              assertThat(amzDate).matches("\\d{8}T\\d{6}Z");
              assertThat(upload.fields().get("x-amz-credential"))
                  .isEqualTo(
                      "post-test-access/" + amzDate.substring(0, 8) + "/us-east-1/s3/aws4_request");
            });
  }

  @Test
  void honorsUserSuppliedS3ClientAndBuildsDefaultPresigner() {
    s3Runner()
        .withUserConfiguration(CustomS3ClientConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context).hasSingleBean(S3Client.class);
              assertThat(context).hasSingleBean(S3Presigner.class);
              S3Client userClient = context.getBean("customS3Client", S3Client.class);
              assertThat(context.getBean(S3Client.class)).isSameAs(userClient);

              StorageProvider provider = context.getBean(StorageProvider.class);
              provider.delete("user-avatar/2026/12/upload-1.png");

              ArgumentCaptor<DeleteObjectRequest> captor =
                  ArgumentCaptor.forClass(DeleteObjectRequest.class);
              verify(userClient).deleteObject(captor.capture());
              assertThat(captor.getValue().bucket()).isEqualTo("uploads");
              assertThat(captor.getValue().key())
                  .isEqualTo(PREFIX + "user-avatar/2026/12/upload-1.png");
            });
  }

  @Test
  void honorsUserSuppliedS3PresignerAndBuildsDefaultClient() {
    s3Runner()
        .withUserConfiguration(CustomS3PresignerConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context).hasSingleBean(S3Client.class);
              assertThat(context).hasSingleBean(S3Presigner.class);
              S3Presigner userPresigner = context.getBean("customS3Presigner", S3Presigner.class);
              assertThat(context.getBean(S3Presigner.class)).isSameAs(userPresigner);

              S3Client defaultClient = context.getBean(S3Client.class);
              assertThat(defaultClient.serviceClientConfiguration().region())
                  .isEqualTo(Region.US_EAST_1);
              assertThat(defaultClient.serviceClientConfiguration().requestChecksumCalculation())
                  .isEqualTo(RequestChecksumCalculation.WHEN_REQUIRED);

              StorageProvider provider = context.getBean(StorageProvider.class);
              when(userPresigner.presignPutObject(any(PutObjectPresignRequest.class)))
                  .thenReturn(null);

              assertThatThrownBy(
                      () ->
                          provider.presign(
                              new PresignRequest(
                                  "user-avatar",
                                  "upload-1",
                                  "user-avatar/2026/12/upload-1.png",
                                  11L,
                                  "image/png",
                                  "avatar.png",
                                  "completion-token")))
                  .isInstanceOf(StorageException.class)
                  .hasMessage("The upload target could not be created");
              verify(userPresigner).presignPutObject(any(PutObjectPresignRequest.class));
            });
  }

  @Test
  void honorsUserSuppliedS3ClientAndPresignerTogether() {
    s3Runner()
        .withUserConfiguration(CustomS3ClientsConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBeansOfType(S3Client.class)).hasSize(1);
              assertThat(context.getBeansOfType(S3Presigner.class)).hasSize(1);
              assertThat(context.getBean(S3Client.class))
                  .isSameAs(context.getBean("customS3Client", S3Client.class));
              assertThat(context.getBean(S3Presigner.class))
                  .isSameAs(context.getBean("customS3Presigner", S3Presigner.class));
              assertThat(context.containsBean("fileRouteS3Client")).isFalse();
              assertThat(context.containsBean("fileRouteS3Presigner")).isFalse();
            });
  }

  @Test
  void backsOffS3DefaultsWhenApplicationProvidesCustomStorageProvider() {
    s3Runner()
        .withUserConfiguration(CustomStorageProviderConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context.getBean(StorageProvider.class))
                  .isSameAs(context.getBean("customStorageProvider"));
              assertThat(context).doesNotHaveBean(S3Client.class);
              assertThat(context).doesNotHaveBean(S3Presigner.class);
              assertThat(context).doesNotHaveBean(S3StorageProvider.class);
              assertThat(context).doesNotHaveBean(LocalStorageProvider.class);
              assertThat(context).hasSingleBean(FileRouteController.class);
            });
  }

  @Test
  void doesNotCreateS3BeansWhenStarterIsDisabled() {
    s3Runner()
        .withPropertyValues("fileroute.enabled=false")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(FileRouteProperties.class);
              assertThat(context).doesNotHaveBean(S3Client.class);
              assertThat(context).doesNotHaveBean(S3Presigner.class);
              assertThat(context).doesNotHaveBean(S3StorageProvider.class);
              assertThat(context).doesNotHaveBean(StorageProvider.class);
              assertThat(context).doesNotHaveBean(FileRouteController.class);
            });
  }

  @Test
  void validatesS3PropertiesBeforeBuildingDefaultClients() {
    s3Runner()
        .withPropertyValues(
            "fileroute.s3.region=",
            "fileroute.s3.endpoint=ftp://storage.example.com",
            "fileroute.s3.public-base-url=https://user:password@cdn.example.com")
        .run(
            context -> {
              assertThat(context).hasFailed();
              FileRouteConfigurationException failure =
                  findConfigurationFailure(context.getStartupFailure());
              assertThat(failure).isNotNull();
              assertThat(failure.getMessage())
                  .contains("fileroute.s3.region is required when fileroute.provider is s3")
                  .contains("fileroute.s3.endpoint")
                  .contains("fileroute.s3.public-base-url");
            });
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void logsS3StartupDiagnosticsWithoutSecretsTokensOrPresignedUrls(CapturedOutput output) {
    s3Runner()
        .withSystemProperties(
            "aws.accessKeyId=test-access-key", "aws.secretAccessKey=test-secret-key")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              PresignedUpload upload =
                  context
                      .getBean(StorageProvider.class)
                      .presign(
                          new PresignRequest(
                              "user-avatar",
                              "upload-1",
                              "user-avatar/2026/12/upload-1.png",
                              11L,
                              "image/png",
                              "avatar.png",
                              "completion-token"));

              assertThat(output.getAll())
                  .contains(
                      "S3-compatible file storage is active [bucket=uploads, region=us-east-1,"
                          + " endpointConfigured=true, pathStyleAccess=true,"
                          + " prefixConfigured=true, publicUrlConfigured=true,"
                          + " presignedPost=false]")
                  .doesNotContain(SECRET)
                  .doesNotContain("test-secret-key")
                  .doesNotContain("completion-token")
                  .doesNotContain("X-Amz-Signature")
                  .doesNotContain(upload.url().toString());
            });
  }

  private static FileRouteConfigurationException findConfigurationFailure(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof FileRouteConfigurationException configurationException) {
        return configurationException;
      }
      if (current.getCause() == current) {
        break;
      }
      current = current.getCause();
    }
    return null;
  }

  @Configuration(proxyBeanMethods = false)
  static class StaticCredentialsConfiguration {

    @Bean
    AwsCredentialsProvider testCredentialsProvider() {
      return StaticCredentialsProvider.create(
          AwsBasicCredentials.create("post-test-access", "post-test-secret"));
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomS3ClientConfiguration {

    @Bean
    S3Client customS3Client() {
      return mock(S3Client.class);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomS3PresignerConfiguration {

    @Bean
    S3Presigner customS3Presigner() {
      return mock(S3Presigner.class);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomS3ClientsConfiguration {

    @Bean
    S3Client customS3Client() {
      return mock(S3Client.class);
    }

    @Bean
    S3Presigner customS3Presigner() {
      return mock(S3Presigner.class);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomStorageProviderConfiguration {

    @Bean
    StorageProvider customStorageProvider() {
      return new StubStorageProvider();
    }
  }

  static final class StubStorageProvider implements StorageProvider {

    @Override
    public PresignedUpload presign(PresignRequest request) {
      throw new UnsupportedOperationException("Not used in auto-configuration tests");
    }

    @Override
    public Optional<StorageObject> stat(String key) {
      return Optional.empty();
    }

    @Override
    public void delete(String key) {
      // No-op test double.
    }
  }
}
