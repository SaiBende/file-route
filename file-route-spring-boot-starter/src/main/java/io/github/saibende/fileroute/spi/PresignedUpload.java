package io.github.saibende.fileroute.spi;

import java.net.URI;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Upload target returned by a {@link StorageProvider}.
 *
 * <p>The client must use the returned method and send the returned headers exactly. Header values
 * may sign the upload, so adding, removing, or changing one can invalidate the request.
 *
 * @param url upload endpoint
 * @param method HTTP method, normally {@code PUT}
 * @param headers headers the client must send with the upload
 * @param expiresAt instant after which the upload target is no longer valid
 */
public record PresignedUpload(
    URI url, String method, Map<String, String> headers, Instant expiresAt) {

  /**
   * Creates an upload target.
   *
   * @throws NullPointerException when a required value is {@code null}
   * @throws IllegalArgumentException when the method is blank
   */
  public PresignedUpload {
    Objects.requireNonNull(url, "url");
    if (method == null || method.isBlank()) {
      throw new IllegalArgumentException("method must not be blank");
    }
    Objects.requireNonNull(headers, "headers");
    headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  @Override
  public String toString() {
    return "PresignedUpload[url=<redacted>, method="
        + method
        + ", headers="
        + headers.keySet()
        + ", expiresAt="
        + expiresAt
        + "]";
  }
}
