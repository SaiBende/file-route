package io.github.saibende.fileroute.config;

import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.util.unit.DataSize;

/** Validates starter configuration at startup before any runtime beans are created. */
final class FileRoutePropertiesValidator {

  static final int MIN_SECRET_BYTES = 32;
  static final Duration MAX_DOWNLOAD_TTL = Duration.ofDays(7);

  private static final String INVALID_BASE_PATH =
      "fileroute.base-path must be a clean absolute path";
  private static final String INVALID_ORIGIN =
      "fileroute.cors.allowed-origins must contain only http or https origins without a path,"
          + " query, or fragment";
  private static final String INVALID_PUBLIC_BASE_URL =
      " must be an http or https URL without credentials, a query, or a fragment";

  private FileRoutePropertiesValidator() {}

  static void validate(FileRouteProperties properties) {
    Objects.requireNonNull(properties, "properties");
    List<String> errors = new ArrayList<>();

    validateBasePath(properties.getBasePath(), errors);
    validateProvider(properties.getProvider(), errors);
    validateSigningSecret(properties, errors);
    validateTtls(properties, errors);
    validateLimits(properties.getLimits(), errors);
    validateCors(properties.getCors(), errors);
    validateCleanup(properties.getCleanup(), properties.getProvider(), errors);

    if ("local".equals(properties.getProvider())) {
      validateLocal(properties.getLocal(), errors);
    } else if ("s3".equals(properties.getProvider())) {
      validateS3(properties.getS3(), errors);
    }

    if (!errors.isEmpty()) {
      throw new FileRouteConfigurationException(errors);
    }
  }

  private static void validateBasePath(String basePath, List<String> errors) {
    if (basePath == null || basePath.isBlank()) {
      errors.add("fileroute.base-path must not be blank");
      return;
    }
    if (!basePath.equals(basePath.trim())
        || !basePath.startsWith("/")
        || basePath.contains("//")
        || basePath.contains("..")
        || basePath.contains("?")
        || basePath.contains("#")
        || basePath.contains("\\")
        || basePath.equals("/.")
        || basePath.contains("/./")) {
      errors.add(INVALID_BASE_PATH);
      return;
    }
    if (basePath.length() > 1 && basePath.endsWith("/")) {
      errors.add("fileroute.base-path must not end with '/'");
    }
  }

  private static void validateProvider(String provider, List<String> errors) {
    if (provider == null || !(provider.equals("local") || provider.equals("s3"))) {
      errors.add("fileroute.provider must be one of: local, s3");
    }
  }

  private static void validateSigningSecret(FileRouteProperties properties, List<String> errors) {
    String secret = properties.getSigningSecret();
    boolean configured = secret != null && !secret.isBlank();
    if (configured && secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
      errors.add("fileroute.signing-secret must be at least " + MIN_SECRET_BYTES + " bytes");
    }
    if ("s3".equals(properties.getProvider()) && !configured) {
      errors.add("fileroute.signing-secret is required when fileroute.provider is not local");
    }
    List<String> previous = properties.getPreviousSigningSecrets();
    if (previous == null) {
      return;
    }
    List<String> seen = new ArrayList<>();
    if (configured) {
      seen.add(secret);
    }
    for (String previousSecret : previous) {
      if (previousSecret == null || previousSecret.isBlank()) {
        errors.add("fileroute.previous-signing-secrets must not contain blank values");
        continue;
      }
      if (previousSecret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
        errors.add(
            "fileroute.previous-signing-secrets entries must be at least "
                + MIN_SECRET_BYTES
                + " bytes");
      }
      if (seen.contains(previousSecret)) {
        errors.add(
            "fileroute.previous-signing-secrets must not contain the active secret or duplicates");
      } else {
        seen.add(previousSecret);
      }
    }
  }

  private static void validateTtls(FileRouteProperties properties, List<String> errors) {
    if (!isPositive(properties.getUploadUrlTtl())) {
      errors.add("fileroute.upload-url-ttl must be greater than zero");
    }
    if (!isPositive(properties.getCompletionTokenTtl())) {
      errors.add("fileroute.completion-token-ttl must be greater than zero");
    }
    Duration downloadUrlTtl = properties.getDownloadUrlTtl();
    if (!isPositive(downloadUrlTtl)) {
      errors.add("fileroute.download-url-ttl must be greater than zero");
    } else if (downloadUrlTtl.compareTo(MAX_DOWNLOAD_TTL) > 0) {
      errors.add("fileroute.download-url-ttl must not exceed 7 days");
    }
  }

  private static boolean isPositive(Duration duration) {
    return duration != null && !duration.isZero() && !duration.isNegative();
  }

  private static void validateLimits(FileRouteProperties.Limits limits, List<String> errors) {
    DataSize maxFileSize = limits == null ? null : limits.getMaxFileSize();
    if (maxFileSize == null || maxFileSize.toBytes() <= 0) {
      errors.add("fileroute.limits.max-file-size must be greater than zero");
    }
  }

  private static void validateCors(FileRouteProperties.Cors cors, List<String> errors) {
    List<String> origins = cors == null ? null : cors.getAllowedOrigins();
    if (origins == null) {
      return;
    }
    for (String origin : origins) {
      if (isInvalidHttpUri(origin, false)) {
        errors.add(INVALID_ORIGIN);
        return;
      }
    }
  }

  private static void validateCleanup(
      FileRouteProperties.Cleanup cleanup, String provider, List<String> errors) {
    if (cleanup == null) {
      errors.add("fileroute.cleanup settings must be configured");
      return;
    }
    if (cleanup.isEnabled() && !"local".equals(provider)) {
      errors.add("fileroute.cleanup.enabled is only supported when fileroute.provider is local");
    }
    if (!isPositive(cleanup.getStaleTempAge())) {
      errors.add("fileroute.cleanup.stale-temp-age must be greater than zero");
    }
    if (!isPositive(cleanup.getInterval())) {
      errors.add("fileroute.cleanup.interval must be greater than zero");
    }
  }

  private static void validateLocal(FileRouteProperties.Local local, List<String> errors) {
    if (local == null) {
      errors.add("fileroute.local settings must be configured when the local provider is active");
      return;
    }
    Path root = local.getRoot();
    if (root == null) {
      errors.add("fileroute.local.root must be configured when the local provider is active");
    } else if (containsSourceDirectory(root.toAbsolutePath().normalize())) {
      errors.add("fileroute.local.root must be outside any src directory");
    }
    String publicBaseUrl = local.getPublicBaseUrl();
    if (publicBaseUrl != null
        && !publicBaseUrl.isBlank()
        && isInvalidHttpUri(publicBaseUrl, true)) {
      errors.add("fileroute.local.public-base-url" + INVALID_PUBLIC_BASE_URL);
    }
  }

  private static void validateS3(FileRouteProperties.S3 s3, List<String> errors) {
    if (s3 == null) {
      errors.add("fileroute.s3 settings must be configured when fileroute.provider is s3");
      return;
    }
    if (isBlank(s3.getBucket())) {
      errors.add("fileroute.s3.bucket is required when fileroute.provider is s3");
    }
    if (isBlank(s3.getRegion())) {
      errors.add("fileroute.s3.region is required when fileroute.provider is s3");
    }
    String endpoint = s3.getEndpoint();
    if (endpoint != null && !endpoint.isBlank() && isInvalidHttpUri(endpoint, true)) {
      errors.add("fileroute.s3.endpoint" + INVALID_PUBLIC_BASE_URL);
    }
    String publicBaseUrl = s3.getPublicBaseUrl();
    if (publicBaseUrl != null
        && !publicBaseUrl.isBlank()
        && isInvalidHttpUri(publicBaseUrl, true)) {
      errors.add("fileroute.s3.public-base-url" + INVALID_PUBLIC_BASE_URL);
    }
    String prefix = s3.getPrefix();
    if (prefix != null && !prefix.isEmpty() && isInvalidPrefix(prefix)) {
      errors.add("fileroute.s3.prefix must be a relative object key prefix");
    }
  }

  private static boolean isInvalidPrefix(String prefix) {
    if (prefix.isBlank()
        || prefix.startsWith("/")
        || prefix.contains("//")
        || prefix.contains("\\")
        || prefix.contains("?")
        || prefix.contains("#")) {
      return true;
    }
    for (String segment : prefix.split("/")) {
      if (segment.equals(".") || segment.equals("..")) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsSourceDirectory(Path path) {
    for (Path part : path) {
      if ("src".equals(part.toString())) {
        return true;
      }
    }
    return false;
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  private static boolean isInvalidHttpUri(String value, boolean allowPath) {
    if (value == null || value.isBlank() || !value.equals(value.trim())) {
      return true;
    }
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException exception) {
      return true;
    }
    String scheme = uri.getScheme();
    boolean httpScheme =
        scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
    String host = uri.getHost();
    if (!uri.isAbsolute()
        || !httpScheme
        || host == null
        || host.isBlank()
        || uri.getRawUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      return true;
    }
    String path = uri.getRawPath();
    return !allowPath && path != null && !path.isEmpty();
  }
}
