package io.github.saibende.fileroute.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.saibende.fileroute.FileRouteStorage;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.internal.registry.FileRouteRegistry;
import io.github.saibende.fileroute.internal.storage.LocalStorageController;
import io.github.saibende.fileroute.internal.storage.LocalStorageProvider;
import io.github.saibende.fileroute.internal.storage.LocalTempFileCleaner;
import io.github.saibende.fileroute.internal.storage.S3StorageProvider;
import io.github.saibende.fileroute.internal.token.JwtUploadTokenService;
import io.github.saibende.fileroute.internal.web.FileRouteController;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import io.github.saibende.fileroute.spi.UploadToken;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import io.github.saibende.fileroute.spi.UploadTokenService;
import java.lang.reflect.Type;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

class FileRouteAutoConfigurationTest {

  private static final String SECRET = "0123456789abcdef0123456789abcdef";

  @TempDir Path tempDir;

  private WebApplicationContextRunner contextRunner() {
    return new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                FileRouteS3AutoConfiguration.class,
                FileRouteAutoConfiguration.class,
                FileRouteLocalStorageAutoConfiguration.class))
        .withPropertyValues("fileroute.local.root=" + tempDir.resolve("uploads").toAbsolutePath());
  }

  @Test
  void wiresLocalDefaultsWhenConfigurationIsOmitted() {
    contextRunner()
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(FileRouteProperties.class);
              assertThat(context).hasSingleBean(FileRouteRegistry.class);
              assertThat(context).hasSingleBean(LocalStorageProvider.class);
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context).hasSingleBean(UploadTokenService.class);
              assertThat(context).hasSingleBean(FileRouteStorage.class);
              assertThat(context).hasSingleBean(FileRouteController.class);
              assertThat(context).hasSingleBean(LocalStorageController.class);
              assertThat(context).doesNotHaveBean(LocalTempFileCleaner.class);
              assertThat(context).doesNotHaveBean(S3Client.class);
              assertThat(context).doesNotHaveBean(S3Presigner.class);
              assertThat(context).doesNotHaveBean(S3StorageProvider.class);

              FileRouteProperties properties = context.getBean(FileRouteProperties.class);
              assertThat(properties.isEnabled()).isTrue();
              assertThat(properties.getProvider()).isEqualTo("local");
              assertThat(properties.getBasePath()).isEqualTo("/api/uploads");
              assertThat(properties.getLocal().isServeFiles()).isTrue();
              assertThat(context.getBean(StorageProvider.class))
                  .isInstanceOf(LocalStorageProvider.class);
              assertThat(context.getBean(UploadTokenService.class))
                  .isInstanceOf(JwtUploadTokenService.class);
              assertThat(context.getBean(FileRouteStorage.class).defaultDownloadTtl())
                  .isEqualTo(Duration.ofMinutes(15));
            });
  }

  @Test
  void bindsStarterPropertiesAndWiresLocalControllerSettings() {
    contextRunner()
        .withPropertyValues(
            "fileroute.base-path=/files",
            "fileroute.provider=local",
            "fileroute.upload-url-ttl=5m",
            "fileroute.completion-token-ttl=30m",
            "fileroute.download-url-ttl=7m",
            "fileroute.limits.max-file-size=12MB",
            "fileroute.cors.allowed-origins=http://localhost:5173,https://app.example.com",
            "fileroute.local.serve-files=false",
            "fileroute.local.public-base-url=https://files.example.com")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              FileRouteProperties properties = context.getBean(FileRouteProperties.class);
              assertThat(properties.getBasePath()).isEqualTo("/files");
              assertThat(properties.getUploadUrlTtl()).isEqualTo(Duration.ofMinutes(5));
              assertThat(properties.getCompletionTokenTtl()).isEqualTo(Duration.ofMinutes(30));
              assertThat(properties.getDownloadUrlTtl()).isEqualTo(Duration.ofMinutes(7));
              assertThat(context.getBean(FileRouteStorage.class).defaultDownloadTtl())
                  .isEqualTo(Duration.ofMinutes(7));
              assertThat(properties.getLimits().getMaxFileSize())
                  .isEqualTo(DataSize.ofMegabytes(12));
              assertThat(properties.getCors().getAllowedOrigins())
                  .containsExactly("http://localhost:5173", "https://app.example.com");
              assertThat(properties.getLocal().isServeFiles()).isFalse();
              assertThat(properties.getLocal().getPublicBaseUrl())
                  .isEqualTo("https://files.example.com");
              assertThat(context).hasSingleBean(LocalStorageController.class);
            });
  }

  @Test
  void enablesLocalTempCleanerOnlyWhenConfigured() {
    contextRunner()
        .withPropertyValues(
            "fileroute.cleanup.enabled=true",
            "fileroute.cleanup.stale-temp-age=2h",
            "fileroute.cleanup.interval=15m")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(LocalTempFileCleaner.class);
              FileRouteProperties.Cleanup cleanup =
                  context.getBean(FileRouteProperties.class).getCleanup();
              assertThat(cleanup.isEnabled()).isTrue();
              assertThat(cleanup.getStaleTempAge()).isEqualTo(Duration.ofHours(2));
              assertThat(cleanup.getInterval()).isEqualTo(Duration.ofMinutes(15));
              assertThat(context.getBean(LocalTempFileCleaner.class).isRunning()).isTrue();
            });
  }

  @Test
  void disablesEntireAutoConfigurationWhenEnabledIsFalse() {
    contextRunner()
        .withPropertyValues(
            "fileroute.enabled=false",
            "fileroute.provider=invalid",
            "fileroute.base-path=not-a-path")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(FileRouteProperties.class);
              assertThat(context).doesNotHaveBean(FileRouteRegistry.class);
              assertThat(context).doesNotHaveBean(StorageProvider.class);
              assertThat(context).doesNotHaveBean(UploadTokenService.class);
              assertThat(context).doesNotHaveBean(FileRouteController.class);
              assertThat(context).doesNotHaveBean(LocalStorageController.class);
              assertThat(context).doesNotHaveBean(S3Client.class);
              assertThat(context).doesNotHaveBean(S3Presigner.class);
            });
  }

  @Test
  void skipsAutoConfigurationOutsideServletWebApplications() {
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                FileRouteS3AutoConfiguration.class,
                FileRouteAutoConfiguration.class,
                FileRouteLocalStorageAutoConfiguration.class))
        .withPropertyValues("fileroute.local.root=" + tempDir.resolve("uploads").toAbsolutePath())
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).doesNotHaveBean(FileRouteProperties.class);
              assertThat(context).doesNotHaveBean(FileRouteRegistry.class);
              assertThat(context).doesNotHaveBean(StorageProvider.class);
              assertThat(context).doesNotHaveBean(UploadTokenService.class);
              assertThat(context).doesNotHaveBean(FileRouteController.class);
              assertThat(context).doesNotHaveBean(LocalStorageController.class);
              assertThat(context).doesNotHaveBean(S3Client.class);
              assertThat(context).doesNotHaveBean(S3Presigner.class);
            });
  }

  @Test
  void backsOffDefaultBeansWhenApplicationProvidesItsOwn() {
    contextRunner()
        .withUserConfiguration(CustomBeansConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context).hasSingleBean(UploadTokenService.class);
              assertThat(context).hasSingleBean(FileRouteStorage.class);
              assertThat(context).hasSingleBean(FileRouteRegistry.class);
              assertThat(context).hasSingleBean(FileRouteController.class);
              assertThat(context).doesNotHaveBean(LocalStorageProvider.class);
              assertThat(context).doesNotHaveBean(LocalStorageController.class);
              assertThat(context).doesNotHaveBean(S3Client.class);
              assertThat(context).doesNotHaveBean(S3Presigner.class);
              assertThat(context).doesNotHaveBean(S3StorageProvider.class);

              assertThat(context.getBean(StorageProvider.class))
                  .isSameAs(context.getBean("customStorageProvider"));
              assertThat(context.getBean(UploadTokenService.class))
                  .isSameAs(context.getBean("customUploadTokenService"));
              assertThat(context.getBean(FileRouteStorage.class))
                  .isSameAs(context.getBean("customFileRouteStorage"));
              assertThat(context.getBean(FileRouteRegistry.class))
                  .isSameAs(context.getBean("customFileRouteRegistry"));
              assertThat(context.getBean(FileRouteController.class))
                  .isSameAs(context.getBean("customFileRouteController"));
            });
  }

  @Test
  void backsOffLocalControllerWhenApplicationDefinesOne() {
    contextRunner()
        .withUserConfiguration(CustomLocalControllerConfiguration.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(LocalStorageController.class);
              assertThat(context.getBean(LocalStorageController.class))
                  .isSameAs(context.getBean("customLocalStorageController"));
            });
  }

  @Test
  void rejectsInvalidBasePaths() {
    for (String basePath :
        List.of(
            "api/uploads",
            "/api/uploads/",
            "/api/../uploads",
            "/api//uploads",
            "/api/uploads?debug=true",
            "/api/uploads#fragment",
            "/api\\uploads")) {
      assertConfigurationFailure(
          contextRunner().withPropertyValues("fileroute.base-path=" + basePath),
          "fileroute.base-path");
    }
  }

  @Test
  void rejectsNonPositiveTtlsAndLimits() {
    assertConfigurationFailure(
        contextRunner()
            .withPropertyValues(
                "fileroute.upload-url-ttl=0s",
                "fileroute.completion-token-ttl=0s",
                "fileroute.download-url-ttl=0s",
                "fileroute.limits.max-file-size=0B"),
        "fileroute.upload-url-ttl must be greater than zero",
        "fileroute.completion-token-ttl must be greater than zero",
        "fileroute.download-url-ttl must be greater than zero",
        "fileroute.limits.max-file-size must be greater than zero");
  }

  @Test
  void rejectsDownloadUrlTtlLongerThanSevenDays() {
    assertConfigurationFailure(
        contextRunner().withPropertyValues("fileroute.download-url-ttl=8d"),
        "fileroute.download-url-ttl must not exceed 7 days");
  }

  @Test
  void rejectsNonPositiveCleanupDurations() {
    assertConfigurationFailure(
        contextRunner()
            .withPropertyValues(
                "fileroute.cleanup.stale-temp-age=0s", "fileroute.cleanup.interval=0s"),
        "fileroute.cleanup.stale-temp-age must be greater than zero",
        "fileroute.cleanup.interval must be greater than zero");
  }

  @Test
  void rejectsCleanupWhenProviderIsNotLocal() {
    assertConfigurationFailure(
        contextRunner()
            .withPropertyValues(
                "fileroute.provider=s3",
                "fileroute.signing-secret=" + SECRET,
                "fileroute.s3.bucket=uploads",
                "fileroute.s3.region=auto",
                "fileroute.cleanup.enabled=true"),
        "fileroute.cleanup.enabled is only supported when fileroute.provider is local");
  }

  @Test
  void rejectsShortSigningSecretInLocalMode() {
    assertConfigurationFailure(
        contextRunner().withPropertyValues("fileroute.signing-secret=too-short"),
        "fileroute.signing-secret must be at least 32 bytes");
  }

  @Test
  void rejectsUnknownProvider() {
    assertConfigurationFailure(
        contextRunner().withPropertyValues("fileroute.provider=custom"),
        "fileroute.provider must be one of: local, s3");
  }

  @Test
  void rejectsInvalidCorsOrigins() {
    for (String origin :
        List.of(
            "*",
            "http://localhost:5173/",
            "http://localhost:5173/path",
            "ftp://localhost:5173",
            "http://user:password@localhost:5173",
            "http://localhost:5173?debug=true")) {
      assertConfigurationFailure(
          contextRunner().withPropertyValues("fileroute.cors.allowed-origins[0]=" + origin),
          "fileroute.cors.allowed-origins");
    }
  }

  @Test
  void rejectsInvalidLocalSettings() {
    assertConfigurationFailure(
        contextRunner()
            .withPropertyValues(
                "fileroute.local.root=" + tempDir.resolve("src/uploads").toAbsolutePath(),
                "fileroute.local.public-base-url=ftp://example.com/files"),
        "fileroute.local.root must be outside any src directory",
        "fileroute.local.public-base-url");
  }

  @Test
  void rejectsIncompleteS3Configuration() {
    assertConfigurationFailure(
        contextRunner().withPropertyValues("fileroute.provider=s3"),
        "fileroute.signing-secret is required when fileroute.provider is not local",
        "fileroute.s3.bucket is required when fileroute.provider is s3",
        "fileroute.s3.region is required when fileroute.provider is s3");
  }

  @Test
  void rejectsInvalidS3OptionalSettings() {
    assertConfigurationFailure(
        contextRunner()
            .withPropertyValues(
                "fileroute.provider=s3",
                "fileroute.signing-secret=" + SECRET,
                "fileroute.s3.bucket=uploads",
                "fileroute.s3.region=auto",
                "fileroute.s3.endpoint=ftp://storage.example.com",
                "fileroute.s3.prefix=../outside",
                "fileroute.s3.public-base-url=not-a-url"),
        "fileroute.s3.endpoint",
        "fileroute.s3.prefix",
        "fileroute.s3.public-base-url");
  }

  @Test
  void usesCustomStorageProviderWhenS3IsSelected() {
    contextRunner()
        .withUserConfiguration(CustomStorageOnlyConfiguration.class)
        .withPropertyValues(
            "fileroute.provider=s3",
            "fileroute.signing-secret=" + SECRET,
            "fileroute.s3.bucket=uploads",
            "fileroute.s3.region=auto")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context).hasSingleBean(StorageProvider.class);
              assertThat(context.getBean(StorageProvider.class))
                  .isSameAs(context.getBean("customStorageProvider"));
              assertThat(context).doesNotHaveBean(LocalStorageProvider.class);
              assertThat(context).doesNotHaveBean(LocalStorageController.class);
              assertThat(context).hasSingleBean(FileRouteController.class);
            });
  }

  @Test
  void aggregatesEveryConfigurationErrorAtStartup() {
    assertConfigurationFailure(
        contextRunner()
            .withPropertyValues(
                "fileroute.base-path=relative",
                "fileroute.provider=unknown",
                "fileroute.upload-url-ttl=0s",
                "fileroute.completion-token-ttl=0s",
                "fileroute.limits.max-file-size=0B",
                "fileroute.signing-secret=short",
                "fileroute.cors.allowed-origins[0]=*"),
        "fileroute.base-path",
        "fileroute.provider must be one of: local, s3",
        "fileroute.upload-url-ttl must be greater than zero",
        "fileroute.completion-token-ttl must be greater than zero",
        "fileroute.limits.max-file-size must be greater than zero",
        "fileroute.signing-secret must be at least 32 bytes",
        "fileroute.cors.allowed-origins");
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void logsStartupDiagnosticsWithoutLeakingSecrets(CapturedOutput output) {
    contextRunner().run(context -> assertThat(context).hasNotFailed());

    assertThat(output.getAll())
        .contains("FileRoute starter active [provider=local, basePath=/api/uploads]")
        .contains("FileRoute settings [")
        .contains("FileRoute registry initialized with no routes")
        .contains(
            "fileroute.signing-secret is not configured; generated an ephemeral local development"
                + " secret")
        .contains("Local file storage is active");

    String configuredSecret = "configured-secret-0123456789abcdef";
    contextRunner()
        .withPropertyValues("fileroute.signing-secret=" + configuredSecret)
        .run(context -> assertThat(context).hasNotFailed());

    assertThat(output.getAll()).doesNotContain(configuredSecret);
  }

  private void assertConfigurationFailure(
      WebApplicationContextRunner runner, String... expectedErrors) {
    runner.run(
        context -> {
          assertThat(context).hasFailed();
          FileRouteConfigurationException exception =
              findConfigurationFailure(context.getStartupFailure());
          assertThat(exception)
              .as("expected FileRouteConfigurationException in failure chain: %s", context)
              .isNotNull();
          assertThat(exception.getMessage()).contains(expectedErrors);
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
  static class CustomBeansConfiguration {

    @Bean
    StorageProvider customStorageProvider() {
      return new StubStorageProvider();
    }

    @Bean
    UploadTokenService customUploadTokenService() {
      return new StubUploadTokenService();
    }

    @Bean
    FileRouteStorage customFileRouteStorage(StorageProvider storageProvider) {
      return new FileRouteStorage(storageProvider, Duration.ofMinutes(7));
    }

    @Bean
    FileRouteRegistry customFileRouteRegistry(
        ApplicationContext applicationContext, FileRouteProperties properties) {
      return new FileRouteRegistry(applicationContext, properties);
    }

    @Bean
    FileRouteController customFileRouteController(
        FileRouteRegistry registry,
        StorageProvider storageProvider,
        UploadTokenService tokenService) {
      return new FileRouteController(registry, storageProvider, tokenService);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomLocalControllerConfiguration {

    @Bean
    LocalStorageController customLocalStorageController(
        LocalStorageProvider provider, UploadTokenService tokenService) {
      return new LocalStorageController(provider, tokenService, false);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomStorageOnlyConfiguration {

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

  static final class StubUploadTokenService implements UploadTokenService {

    @Override
    public String issue(UploadTokenClaims claims, Object metadata) {
      return "stub-token";
    }

    @Override
    public UploadToken verify(String token, String expectedRoute, Type metadataType) {
      throw new UnsupportedOperationException("Not used in auto-configuration tests");
    }
  }
}
