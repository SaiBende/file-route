package io.github.saibende.fileroute;

import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.time.Duration;
import java.util.Objects;

/**
 * Issues time-limited download URLs for stored objects.
 *
 * <p>The starter registers a bean of this type backed by the configured {@link StorageProvider}.
 * Callers are responsible for authorizing access to the object key before issuing a URL. The URL
 * itself is a bearer capability until it expires; never log it or send it to analytics.
 *
 * <p>Download URLs are available for the local and S3-compatible providers. Custom providers must
 * override {@link StorageProvider#presignDownload(String, Duration)} to support them.
 */
public final class FileRouteStorage {

  private static final Duration MAX_DOWNLOAD_TTL = Duration.ofDays(7);

  private final StorageProvider storageProvider;
  private final Duration defaultDownloadTtl;

  /**
   * Creates the download URL service.
   *
   * @param storageProvider storage provider used to sign download targets
   * @param defaultDownloadTtl default lifetime used when no explicit TTL is supplied
   * @throws NullPointerException when {@code storageProvider} is {@code null}
   * @throws IllegalArgumentException when the default TTL is not positive or exceeds 7 days
   */
  public FileRouteStorage(StorageProvider storageProvider, Duration defaultDownloadTtl) {
    this.storageProvider = Objects.requireNonNull(storageProvider, "storageProvider");
    this.defaultDownloadTtl = requireValidTtl(defaultDownloadTtl, "defaultDownloadTtl");
  }

  /**
   * Returns the default download URL lifetime.
   *
   * @return the default TTL
   */
  public Duration defaultDownloadTtl() {
    return defaultDownloadTtl;
  }

  /**
   * Creates a download URL using the configured default lifetime.
   *
   * @param key storage object key
   * @return the download URL and its expiry
   * @throws IllegalArgumentException when the key is not a safe relative key
   * @throws StorageException when the provider does not support download URLs or signing fails
   */
  public PresignedDownload presignDownload(String key) {
    return presignDownload(key, defaultDownloadTtl);
  }

  /**
   * Creates a download URL with an explicit lifetime.
   *
   * @param key storage object key
   * @param ttl how long the download URL remains valid; must be positive and at most 7 days
   * @return the download URL and its expiry
   * @throws IllegalArgumentException when the key is not a safe relative key or the TTL is invalid
   * @throws StorageException when the provider does not support download URLs or signing fails
   */
  public PresignedDownload presignDownload(String key, Duration ttl) {
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("key must not be blank");
    }
    Duration resolvedTtl = requireValidTtl(ttl, "ttl");
    PresignedDownload download = storageProvider.presignDownload(key, resolvedTtl);
    if (download == null) {
      throw new StorageException("Download URL could not be created");
    }
    return download;
  }

  private static Duration requireValidTtl(Duration ttl, String name) {
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      throw new IllegalArgumentException(name + " must be greater than zero");
    }
    if (ttl.compareTo(MAX_DOWNLOAD_TTL) > 0) {
      throw new IllegalArgumentException(name + " must not exceed 7 days");
    }
    return ttl;
  }
}
