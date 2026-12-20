package io.github.saibende.fileroute.spi;

/**
 * Provider-neutral metadata for a stored object.
 *
 * <p>{@link #size()} and {@link #contentType()} are read from the storage backend and are used to
 * verify an upload before the completion callback runs. A public URL is present only when the
 * provider is configured with a public base URL or CDN.
 *
 * @param key storage object key
 * @param size verified object size in bytes
 * @param contentType verified MIME type
 * @param etag storage entity tag, or {@code null} when unavailable
 * @param publicUrl public URL, or {@code null} when the object is private or no base URL is
 *     configured
 */
public record StorageObject(
    String key, long size, String contentType, String etag, String publicUrl) {

  /**
   * Creates stored object metadata.
   *
   * @throws IllegalArgumentException when the key or content type is blank, or the size is negative
   */
  public StorageObject {
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("key must not be blank");
    }
    if (size < 0) {
      throw new IllegalArgumentException("size must not be negative");
    }
    if (contentType == null || contentType.isBlank()) {
      throw new IllegalArgumentException("contentType must not be blank");
    }
    etag = etag == null || etag.isBlank() ? null : etag;
    publicUrl = publicUrl == null || publicUrl.isBlank() ? null : publicUrl;
  }
}
