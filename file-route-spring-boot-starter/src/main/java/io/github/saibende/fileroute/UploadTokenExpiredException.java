package io.github.saibende.fileroute;

/**
 * Rejects a completion token whose expiry time has passed.
 *
 * <p>The starter maps this exception to HTTP 410 with the {@code TOKEN_EXPIRED} error code. The
 * client should request a new presigned upload instead of retrying completion.
 */
public final class UploadTokenExpiredException extends FileRouteException {

  private static final long serialVersionUID = 1L;

  /** Stable error code included in the HTTP error response. */
  public static final String CODE = "TOKEN_EXPIRED";

  /** Creates an exception with the default message. */
  public UploadTokenExpiredException() {
    this("Completion token has expired");
  }

  /**
   * Creates an exception with a custom client-facing message.
   *
   * @param message safe client-facing message; must not contain the token or a secret
   */
  public UploadTokenExpiredException(String message) {
    super(CODE, message);
  }
}
