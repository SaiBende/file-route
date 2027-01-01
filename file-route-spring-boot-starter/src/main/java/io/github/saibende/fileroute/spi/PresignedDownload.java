package io.github.saibende.fileroute.spi;

import java.net.URI;
import java.time.Instant;
import java.util.Objects;

/**
 * Time-limited download target for a stored object.
 *
 * <p>Download URLs are bearer capabilities: anyone who obtains a valid URL can read the object
 * until it expires. Applications should authorize access to the object before issuing a URL and
 * must not log the URL or send it to analytics.
 *
 * @param url download URL; local links are relative to the API origin
 * @param expiresAt instant after which the download URL is no longer valid
 */
public record PresignedDownload(URI url, Instant expiresAt) {

  /**
   * Creates a presigned download target.
   *
   * @throws NullPointerException when the URL or expiry is {@code null}
   */
  public PresignedDownload {
    Objects.requireNonNull(url, "url");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  @Override
  public String toString() {
    return "PresignedDownload[url=<redacted>, expiresAt=" + expiresAt + "]";
  }
}
