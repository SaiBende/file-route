package io.github.saibende.fileroute;

/**
 * Rejects a completion token that is malformed, tampered with, or bound to a different route.
 *
 * <p>The starter maps this exception to HTTP 401 with the {@code TOKEN_INVALID} error code.
 * Messages must never include the token itself or any signing secret.
 */
public final class UploadTokenInvalidException extends FileRouteException {

  private static final long serialVersionUID = 1L;

  /** Stable error code included in the HTTP error response. */
  public static final String CODE = "TOKEN_INVALID";

  /** Creates an exception with the default message. */
  public UploadTokenInvalidException() {
    this("Completion token is invalid");
  }

  /**
   * Creates an exception with a custom client-facing message.
   *
   * @param message safe client-facing message; must not contain the token or a secret
   */
  public UploadTokenInvalidException(String message) {
    super(CODE, message);
  }

  /**
   * Creates an exception with a custom message and cause.
   *
   * @param message safe client-facing message; must not contain the token or a secret
   * @param cause underlying JOSE parsing or verification failure
   */
  public UploadTokenInvalidException(String message, Throwable cause) {
    super(CODE, message, cause);
  }
}
