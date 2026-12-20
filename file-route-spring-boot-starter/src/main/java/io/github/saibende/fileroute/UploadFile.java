package io.github.saibende.fileroute;

/**
 * A file declared by the client in a presign request.
 *
 * <p>The values are client-supplied and must not be trusted until the uploaded object has been
 * verified at completion. In particular, {@link #name()} is not a storage key and must never be
 * used directly as a filesystem path.
 *
 * @param name original filename supplied by the client
 * @param size declared size in bytes
 * @param contentType declared MIME type
 */
public record UploadFile(String name, long size, String contentType) {

  /**
   * Creates a declared file description.
   *
   * @throws IllegalArgumentException when the name or content type is blank, or the size is not
   *     positive
   */
  public UploadFile {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    if (size <= 0) {
      throw new IllegalArgumentException("size must be greater than zero");
    }
    if (contentType == null || contentType.isBlank()) {
      throw new IllegalArgumentException("contentType must not be blank");
    }
  }
}
