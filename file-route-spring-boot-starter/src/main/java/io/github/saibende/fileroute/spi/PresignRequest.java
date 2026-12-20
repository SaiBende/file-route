package io.github.saibende.fileroute.spi;

import java.util.Objects;

/**
 * Data required to create an upload target for one file.
 *
 * <p>The starter creates the route, upload identifier, and storage key server-side. The completion
 * token is included so providers that host the upload endpoint themselves can authenticate the
 * request without a second token format. Providers must never log or persist the token.
 *
 * @param route route slug that authorized the upload
 * @param uploadId server-generated upload identifier
 * @param key exact storage object key chosen during presign
 * @param size expected object size in bytes
 * @param contentType expected MIME type
 * @param originalFilename original filename supplied by the client
 * @param completionToken signed completion token for this upload
 */
public record PresignRequest(
    String route,
    String uploadId,
    String key,
    long size,
    String contentType,
    String originalFilename,
    String completionToken) {

  /**
   * Creates a presign request.
   *
   * @throws IllegalArgumentException when a required string is blank or the size is not positive
   */
  public PresignRequest {
    requireText(route, "route");
    requireText(uploadId, "uploadId");
    requireText(key, "key");
    if (size <= 0) {
      throw new IllegalArgumentException("size must be greater than zero");
    }
    requireText(contentType, "contentType");
    requireText(originalFilename, "originalFilename");
    requireText(completionToken, "completionToken");
  }

  private static void requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }

  @Override
  public String toString() {
    return "PresignRequest[route="
        + route
        + ", uploadId="
        + uploadId
        + ", key="
        + key
        + ", size="
        + size
        + ", contentType="
        + contentType
        + ", originalFilename="
        + originalFilename
        + ", completionToken=<redacted>]";
  }
}
