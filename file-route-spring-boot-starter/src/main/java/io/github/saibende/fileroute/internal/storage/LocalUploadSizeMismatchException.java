package io.github.saibende.fileroute.internal.storage;

/**
 * Signalled when a local upload ends with a size different from its completion token.
 *
 * <p>This is an internal type used by the local provider to reject short uploads before any object
 * becomes visible.
 */
public final class LocalUploadSizeMismatchException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final long expectedSize;
  private final long actualSize;

  /**
   * Creates the exception.
   *
   * @param expectedSize expected size in bytes
   * @param actualSize actual size in bytes
   */
  public LocalUploadSizeMismatchException(long expectedSize, long actualSize) {
    super(
        "Upload size "
            + actualSize
            + " bytes does not match the expected "
            + expectedSize
            + " bytes");
    this.expectedSize = expectedSize;
    this.actualSize = actualSize;
  }

  /** Returns the expected size in bytes. */
  public long expectedSize() {
    return expectedSize;
  }

  /** Returns the actual size in bytes. */
  public long actualSize() {
    return actualSize;
  }
}
