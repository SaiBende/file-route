package io.github.saibende.fileroute;

/**
 * Base class for client-facing exceptions raised by the starter, route middleware, or completion
 * handlers.
 *
 * <p>Each exception carries a stable machine-readable code that is included in the starter's RFC
 * 9457 error responses. Built-in subclasses map to specific HTTP statuses; application code should
 * throw those types rather than constructing generic server errors.
 */
public abstract class FileRouteException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String code;

  /**
   * Creates an exception with a stable error code.
   *
   * @param code machine-readable error code
   * @param message safe client-facing message
   * @throws IllegalArgumentException when {@code code} is blank
   */
  protected FileRouteException(String code, String message) {
    super(message);
    this.code = requireCode(code);
  }

  /**
   * Creates an exception with a stable error code and a cause.
   *
   * @param code machine-readable error code
   * @param message safe client-facing message
   * @param cause underlying cause
   * @throws IllegalArgumentException when {@code code} is blank
   */
  protected FileRouteException(String code, String message, Throwable cause) {
    super(message, cause);
    this.code = requireCode(code);
  }

  /**
   * Returns the stable machine-readable error code.
   *
   * @return the error code
   */
  public final String code() {
    return code;
  }

  private static String requireCode(String code) {
    if (code == null || code.isBlank()) {
      throw new IllegalArgumentException("code must not be blank");
    }
    return code;
  }
}
