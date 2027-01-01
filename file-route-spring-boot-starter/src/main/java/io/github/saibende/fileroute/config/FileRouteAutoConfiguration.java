package io.github.saibende.fileroute.config;

import io.github.saibende.fileroute.FileRouteStorage;
import io.github.saibende.fileroute.internal.registry.FileRouteRegistry;
import io.github.saibende.fileroute.internal.storage.LocalStorageProvider;
import io.github.saibende.fileroute.internal.storage.S3StorageProvider;
import io.github.saibende.fileroute.internal.token.JwtUploadTokenService;
import io.github.saibende.fileroute.internal.web.FileRouteController;
import io.github.saibende.fileroute.spi.StorageProvider;
import io.github.saibende.fileroute.spi.UploadTokenService;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Auto-configuration for the File Route starter's servlet endpoints and defaults.
 *
 * <p>Activates for servlet web applications unless {@code fileroute.enabled=false}. User-defined
 * token, storage, registry, and controller beans take precedence over the starter defaults.
 */
@AutoConfiguration(after = {WebMvcAutoConfiguration.class, FileRouteS3AutoConfiguration.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(
    prefix = "fileroute",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@EnableConfigurationProperties(FileRouteProperties.class)
public class FileRouteAutoConfiguration {

  private static final Logger log = LoggerFactory.getLogger(FileRouteAutoConfiguration.class);

  private final FileRouteProperties properties;

  public FileRouteAutoConfiguration(FileRouteProperties properties) {
    this.properties = Objects.requireNonNull(properties, "properties");
    FileRoutePropertiesValidator.validate(properties);
    log.info(
        "FileRoute starter active [provider={}, basePath={}]",
        properties.getProvider(),
        properties.getBasePath());
    log.info(
        "FileRoute settings [uploadUrlTtl={}, completionTokenTtl={}, downloadUrlTtl={}, maxFileSize={},"
            + " corsOrigins={}]",
        properties.getUploadUrlTtl(),
        properties.getCompletionTokenTtl(),
        properties.getDownloadUrlTtl(),
        properties.getLimits().getMaxFileSize(),
        properties.getCors() == null || properties.getCors().getAllowedOrigins() == null
            ? 0
            : properties.getCors().getAllowedOrigins().size());
  }

  @Bean
  @ConditionalOnMissingBean(FileRouteRegistry.class)
  FileRouteRegistry fileRouteRegistry(
      ApplicationContext applicationContext, FileRouteProperties properties) {
    FileRouteRegistry registry = new FileRouteRegistry(applicationContext, properties);
    if (registry.isEmpty()) {
      log.warn(
          "FileRoute registry initialized with no routes; declare @FileRoute methods on"
              + " @FileRouter beans");
    } else {
      log.info(
          "FileRoute registry initialized [routes={}, slugs={}]",
          registry.size(),
          registry.routes().stream().map(route -> route.slug()).toList());
    }
    return registry;
  }

  @Bean
  @ConditionalOnMissingBean(UploadTokenService.class)
  UploadTokenService uploadTokenService(FileRouteProperties properties) {
    return new JwtUploadTokenService(properties);
  }

  @Bean
  @ConditionalOnMissingBean(FileRouteStorage.class)
  FileRouteStorage fileRouteStorage(
      StorageProvider storageProvider, FileRouteProperties properties) {
    return new FileRouteStorage(storageProvider, properties.getDownloadUrlTtl());
  }

  @Bean
  @ConditionalOnMissingBean(StorageProvider.class)
  @ConditionalOnProperty(
      prefix = "fileroute",
      name = "provider",
      havingValue = "local",
      matchIfMissing = true)
  LocalStorageProvider localStorageProvider(FileRouteProperties properties) {
    return new LocalStorageProvider(properties);
  }

  @Bean
  @ConditionalOnMissingBean(StorageProvider.class)
  @ConditionalOnProperty(prefix = "fileroute", name = "provider", havingValue = "s3")
  S3StorageProvider s3StorageProvider(
      S3Client s3Client,
      S3Presigner s3Presigner,
      AwsCredentialsProvider credentialsProvider,
      FileRouteProperties properties) {
    return new S3StorageProvider(s3Client, s3Presigner, credentialsProvider, properties);
  }

  @Bean
  @ConditionalOnMissingBean(FileRouteController.class)
  FileRouteController fileRouteController(
      FileRouteRegistry registry,
      StorageProvider storageProvider,
      UploadTokenService tokenService) {
    return new FileRouteController(
        registry,
        storageProvider,
        tokenService,
        properties.getValidation() == null || properties.getValidation().isVerifyFileSignatures());
  }

  @Bean
  WebMvcConfigurer fileRouteCorsConfigurer(FileRouteProperties properties) {
    List<String> allowedOrigins =
        properties.getCors() == null || properties.getCors().getAllowedOrigins() == null
            ? List.of()
            : List.copyOf(properties.getCors().getAllowedOrigins());
    if (allowedOrigins.isEmpty()) {
      return new WebMvcConfigurer() {};
    }
    String mapping =
        "/".equals(properties.getBasePath()) ? "/**" : properties.getBasePath() + "/**";
    return new WebMvcConfigurer() {
      @Override
      public void addCorsMappings(CorsRegistry registry) {
        registry
            .addMapping(mapping)
            .allowedOrigins(allowedOrigins.toArray(String[]::new))
            .allowedMethods("GET", "POST", "PUT", "OPTIONS")
            .allowedHeaders(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT)
            .maxAge(3600);
      }
    };
  }
}
