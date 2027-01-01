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
 * <p>For a {@code POST} upload target (presigned POST), {@link #fields()} contains the form fields
 * that must be sent with the multipart request before the file part. The returned {@link
 * #headers()} is empty in that case because browsers must let the multipart encoder set the request
 * content type and length.
 *
 * @param url upload endpoint
 * @param method HTTP method, normally {@code PUT} or {@code POST}
 * @param headers headers the client must send with the upload
 * @param expiresAt instant after which the upload target is no longer valid
 * @param fields form fields the client must send for a {@code POST} upload; empty for {@code PUT}
 */
public record PresignedUpload(
    URI url,
    String method,
    Map<String, String> headers,
    Instant expiresAt,
    Map<String, String> fields) {

  /**
   * Creates an upload target without form fields, for example a {@code PUT} target.
   *
   * @throws NullPointerException when a required value is {@code null}
   * @throws IllegalArgumentException when the method is blank
   */
  public PresignedUpload(URI url, String method, Map<String, String> headers, Instant expiresAt) {
    this(url, method, headers, expiresAt, Map.of());
  }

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
    fields = fields == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(fields));
  }

  @Override
  public String toString() {
    return "PresignedUpload[url=<redacted>, method="
        + method
        + ", headers="
        + headers.keySet()
        + ", fields="
        + fields.keySet()
        + ", expiresAt="
        + expiresAt
        + "]";
  }
}
