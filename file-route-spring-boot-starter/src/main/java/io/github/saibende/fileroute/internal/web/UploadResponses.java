package io.github.saibende.fileroute.internal.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/** JSON response payloads for the upload web endpoints. */
final class UploadResponses {

  private UploadResponses() {}

  /**
   * Public route configuration.
   *
   * @param slug route slug
   * @param description human-readable description
   * @param maxSize per-file byte limit
   * @param maxFiles batch file-count limit
   * @param allowedTypes allowed MIME types; empty means unrestricted
   */
  record RouteConfig(
      String slug, String description, long maxSize, int maxFiles, List<String> allowedTypes) {}

  /**
   * Route constraints echoed with a presign response.
   *
   * @param slug route slug
   * @param maxSize per-file byte limit
   * @param maxFiles batch file-count limit
   * @param allowedTypes allowed MIME types; empty means unrestricted
   */
  record RouteLimits(String slug, long maxSize, int maxFiles, List<String> allowedTypes) {}

  /**
   * Batch presign response.
   *
   * @param route route constraints
   * @param uploads upload targets in request order
   */
  record Presign(RouteLimits route, List<PresignedUpload> uploads) {}

  /**
   * One upload target.
   *
   * @param uploadId server-generated upload identifier
   * @param url target upload URL
   * @param method HTTP method to use
   * @param headers headers that must be sent exactly
   * @param expiresAt ISO-8601 UTC expiry timestamp
   * @param token completion token
   * @param fields form fields for a {@code POST} upload target; omitted for {@code PUT} targets
   */
  record PresignedUpload(
      String uploadId,
      String url,
      String method,
      Map<String, String> headers,
      String expiresAt,
      String token,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> fields) {}

  /**
   * Completion response.
   *
   * @param uploadId completed upload identifier
   * @param file verified stored-file description
   * @param serverData typed callback result; omitted when the callback returns {@code Void}
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Complete(String uploadId, StoredFile file, Object serverData) {}

  /**
   * Verified stored-file description.
   *
   * @param key storage object key
   * @param originalFilename original filename captured during presign
   * @param size verified size in bytes
   * @param contentType verified MIME type
   * @param etag storage entity tag; omitted when unavailable
   * @param publicUrl public URL; omitted when unavailable or private
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record StoredFile(
      String key,
      String originalFilename,
      long size,
      String contentType,
      String etag,
      String publicUrl) {}
}
