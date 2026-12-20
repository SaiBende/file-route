package io.github.saibende.fileroute;

import java.util.Optional;

/**
 * Provider-neutral description of a verified stored file.
 *
 * <p>Instances are created by the starter after a successful storage HEAD/stat check and passed to
 * {@link UploadCompleteHandler}. The key is always available. A public URL is present only when the
 * provider is configured with a public base URL; private objects should be accessed through a
 * presigned download URL from the application's storage service.
 */
public final class StoredFile {

  private final String uploadId;
  private final String key;
  private final long size;
  private final String contentType;
  private final String originalFilename;
  private final String etag;
  private final String publicUrl;

  /**
   * Creates a stored file description.
   *
   * @param uploadId server-generated upload identifier
   * @param key storage object key
   * @param size verified size in bytes
   * @param contentType verified MIME type
   * @param originalFilename original filename captured during presign
   * @param etag storage entity tag, or {@code null} when unavailable
   * @param publicUrl public URL from the configured base URL, or {@code null} when unavailable
   * @throws IllegalArgumentException when the upload ID, key, content type, or filename is blank,
   *     or the size is not positive
   */
  public StoredFile(
      String uploadId,
      String key,
      long size,
      String contentType,
      String originalFilename,
      String etag,
      String publicUrl) {
    if (uploadId == null || uploadId.isBlank()) {
      throw new IllegalArgumentException("uploadId must not be blank");
    }
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("key must not be blank");
    }
    if (size <= 0) {
      throw new IllegalArgumentException("size must be greater than zero");
    }
    if (contentType == null || contentType.isBlank()) {
      throw new IllegalArgumentException("contentType must not be blank");
    }
    if (originalFilename == null || originalFilename.isBlank()) {
      throw new IllegalArgumentException("originalFilename must not be blank");
    }
    this.uploadId = uploadId;
    this.key = key;
    this.size = size;
    this.contentType = contentType;
    this.originalFilename = originalFilename;
    this.etag = etag;
    this.publicUrl = publicUrl == null || publicUrl.isBlank() ? null : publicUrl;
  }

  /**
   * Returns the server-generated upload identifier.
   *
   * @return the upload identifier
   */
  public String uploadId() {
    return uploadId;
  }

  /**
   * Returns the storage object key.
   *
   * @return the object key
   */
  public String key() {
    return key;
  }

  /**
   * Returns the verified size in bytes.
   *
   * @return the object size
   */
  public long size() {
    return size;
  }

  /**
   * Returns the verified MIME type.
   *
   * @return the content type
   */
  public String contentType() {
    return contentType;
  }

  /**
   * Returns the original filename captured during presign.
   *
   * @return the original filename
   */
  public String originalFilename() {
    return originalFilename;
  }

  /**
   * Returns the storage entity tag, when available.
   *
   * @return the entity tag, or {@code null}
   */
  public String etag() {
    return etag;
  }

  /**
   * Returns the public URL for the stored object, when configured.
   *
   * @return the public URL, or empty when the object is private or no public base URL is configured
   */
  public Optional<String> publicUrl() {
    return Optional.ofNullable(publicUrl);
  }
}
