package io.github.saibende.fileroute.internal.storage;

/**
 * Signalled when a local upload does not carry the content type bound into its token.
 *
 * <p>This is an internal type used by the local provider to reject content-type spoofing before any
 * bytes are written.
 */
public final class LocalContentTypeMismatchException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message safe client-facing message
   */
  public LocalContentTypeMismatchException(String message) {
    super(message);
  }
}
