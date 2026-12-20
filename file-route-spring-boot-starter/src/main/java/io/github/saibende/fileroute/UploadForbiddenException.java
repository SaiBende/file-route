package io.github.saibende.fileroute;

/**
 * Rejects an authenticated request that is not allowed to use a route.
 *
 * <p>The starter maps this exception to HTTP 403 with the {@code FORBIDDEN} error code.
 */
public final class UploadForbiddenException extends FileRouteException {

  private static final long serialVersionUID = 1L;

  /** Stable error code included in the HTTP error response. */
  public static final String CODE = "FORBIDDEN";

  /** Creates an exception with the default message. */
  public UploadForbiddenException() {
    this("Access to this upload route is forbidden");
  }

  /**
   * Creates an exception with a custom client-facing message.
   *
   * @param message safe client-facing message
   */
  public UploadForbiddenException(String message) {
    super(CODE, message);
  }

  /**
   * Creates an exception with a custom message and cause.
   *
   * @param message safe client-facing message
   * @param cause underlying cause
   */
  public UploadForbiddenException(String message, Throwable cause) {
    super(CODE, message, cause);
  }
}
