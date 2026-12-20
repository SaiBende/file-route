package io.github.saibende.fileroute.spi;

import java.util.Objects;

/**
 * Claims bound to a single upload by a completion token.
 *
 * <p>Instances are created during presign and signed into the token. The route, upload identifier,
 * storage key, size, content type, and original filename are later used to verify the stored object
 * before the completion callback runs. None of these values should be trusted from the client; the
 * signed token is the source of truth.
 *
 * @param route route slug that issued the upload
 * @param uploadId server-generated upload identifier
 * @param key exact storage object key chosen during presign
 * @param size expected object size in bytes
 * @param contentType expected MIME type
 * @param originalFilename original filename supplied by the client
 * @param principalId authenticated subject identifier, or {@code null} for anonymous uploads
 */
public record UploadTokenClaims(
    String route,
    String uploadId,
    String key,
    long size,
    String contentType,
    String originalFilename,
    String principalId) {

  /**
   * Creates upload token claims.
   *
   * @throws IllegalArgumentException when a required string is blank or the size is not positive
   */
  public UploadTokenClaims {
    requireText(route, "route");
    requireText(uploadId, "uploadId");
    requireText(key, "key");
    if (size <= 0) {
      throw new IllegalArgumentException("size must be greater than zero");
    }
    requireText(contentType, "contentType");
    requireText(originalFilename, "originalFilename");
    principalId = principalId == null || principalId.isBlank() ? null : principalId;
  }

  private static void requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }
}
