package io.github.saibende.fileroute.config;

import io.github.saibende.fileroute.internal.storage.LocalStorageController;
import io.github.saibende.fileroute.internal.storage.LocalStorageProvider;
import io.github.saibende.fileroute.internal.storage.LocalTempFileCleaner;
import io.github.saibende.fileroute.spi.UploadTokenService;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Registers the local upload and file-serving controller when the local provider is active.
 *
 * <p>The controller backs off when cases use a custom {@code StorageProvider}, when {@code
 * fileroute.provider} is not local, or when the application defines its own {@link
 * LocalStorageController}.
 */
@AutoConfiguration(after = FileRouteAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(
    prefix = "fileroute",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@ConditionalOnBean(LocalStorageProvider.class)
@EnableConfigurationProperties(FileRouteProperties.class)
public class FileRouteLocalStorageAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean(LocalStorageController.class)
  LocalStorageController fileRouteLocalStorageController(
      LocalStorageProvider provider,
      UploadTokenService tokenService,
      FileRouteProperties properties) {
    return new LocalStorageController(provider, tokenService, properties.getLocal().isServeFiles());
  }

  @Bean
  @ConditionalOnMissingBean(LocalTempFileCleaner.class)
  @ConditionalOnProperty(prefix = "fileroute.cleanup", name = "enabled", havingValue = "true")
  LocalTempFileCleaner fileRouteLocalTempFileCleaner(
      LocalStorageProvider provider, FileRouteProperties properties) {
    FileRouteProperties.Cleanup cleanup = properties.getCleanup();
    return new LocalTempFileCleaner(provider, cleanup.getStaleTempAge(), cleanup.getInterval());
  }
}
