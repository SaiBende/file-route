package io.github.saibende.fileroute;

/**
 * Reports a storage operation that failed for an operational reason.
 *
 * <p>The starter maps this exception to HTTP 502 with the {@code STORAGE_ERROR} error code.
 * Messages must never include credentials, signed URLs, object contents, or internal filesystem
 * paths.
 */
public final class StorageException extends FileRouteException {

  private static final long serialVersionUID = 1L;

  /** Stable error code included in the HTTP error response. */
  public static final String CODE = "STORAGE_ERROR";

  /** Creates an exception with the default message. */
  public StorageException() {
    this("The storage operation failed");
  }

  /**
   * Creates an exception with a custom client-facing message.
   *
   * @param message safe client-facing message
   */
  public StorageException(String message) {
    super(CODE, message);
  }

  /**
   * Creates an exception with a custom message and cause.
   *
   * @param message safe client-facing message
   * @param cause underlying storage failure
   */
  public StorageException(String message, Throwable cause) {
    super(CODE, message, cause);
  }
}
