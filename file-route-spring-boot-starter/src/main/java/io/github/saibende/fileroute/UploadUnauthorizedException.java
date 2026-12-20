package io.github.saibende.fileroute;

/**
 * Rejects a request that requires an authenticated principal.
 *
 * <p>The starter maps this exception to HTTP 401 with the {@code UNAUTHORIZED} error code.
 */
public final class UploadUnauthorizedException extends FileRouteException {

  private static final long serialVersionUID = 1L;

  /** Stable error code included in the HTTP error response. */
  public static final String CODE = "UNAUTHORIZED";

  /** Creates an exception with the default message. */
  public UploadUnauthorizedException() {
    this("Authentication is required to use this upload route");
  }

  /**
   * Creates an exception with a custom client-facing message.
   *
   * @param message safe client-facing message
   */
  public UploadUnauthorizedException(String message) {
    super(CODE, message);
  }

  /**
   * Creates an exception with a custom message and cause.
   *
   * @param message safe client-facing message
   * @param cause underlying cause
   */
  public UploadUnauthorizedException(String message, Throwable cause) {
    super(CODE, message, cause);
  }
}
