package io.github.saibende.fileroute.internal.storage;

/**
 * Signalled when a local upload would exceed the exact size captured in its completion token.
 *
 * <p>This is an internal type used by the local provider to stop reading the request body early.
 */
public final class LocalUploadTooLargeException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final long expectedSize;

  /**
   * Creates the exception.
   *
   * @param expectedSize maximum accepted size in bytes
   */
  public LocalUploadTooLargeException(long expectedSize) {
    super("Upload exceeds the expected " + expectedSize + " bytes");
    this.expectedSize = expectedSize;
  }

  /** Returns the maximum accepted size in bytes. */
  public long expectedSize() {
    return expectedSize;
  }
}
