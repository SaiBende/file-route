package io.github.saibende.fileroute.internal.web;

import io.github.saibende.fileroute.FileRouteException;
import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.UploadForbiddenException;
import io.github.saibende.fileroute.UploadMetadataTooLargeException;
import io.github.saibende.fileroute.UploadTokenExpiredException;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.UploadUnauthorizedException;
import java.util.Objects;
import org.springframework.http.HttpStatus;

/**
 * Internal exception carrying the HTTP status, stable code, and correlation fields for a web error.
 *
 * <p>Messages are safe to return to clients and never contain completion tokens, presigned URLs,
 * signing secrets, or storage credentials.
 */
final class UploadWebException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final HttpStatus status;
  private final String code;
  private final String route;
  private final String uploadId;

  /**
   * Creates a web-layer failure.
   *
   * @param status HTTP status
   * @param code stable machine-readable error code
   * @param detail safe client-facing detail
   * @param route route slug for correlation, when known
   * @param uploadId upload identifier for correlation, when known
   */
  UploadWebException(HttpStatus status, String code, String detail, String route, String uploadId) {
    super(Objects.requireNonNull(detail, "detail"));
    this.status = Objects.requireNonNull(status, "status");
    this.code = requireText(code, "code");
    this.route = route;
    this.uploadId = uploadId;
  }

  /** Returns the HTTP status to send. */
  HttpStatus status() {
    return status;
  }

  /** Returns the stable error code. */
  String code() {
    return code;
  }

  /** Returns the safe client-facing detail. */
  String detail() {
    return getMessage();
  }

  /** Returns the route slug, or {@code null} when unknown. */
  String route() {
    return route;
  }

  /** Returns the upload identifier, or {@code null} when unknown. */
  String uploadId() {
    return uploadId;
  }

  /** Creates an internal-error response without exposing the underlying failure. */
  static UploadWebException internal(String route, String uploadId) {
    return new UploadWebException(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "INTERNAL_ERROR",
        "An unexpected error occurred while processing the upload",
        route,
        uploadId);
  }

  /**
   * Maps a built-in starter exception to the frozen HTTP error contract.
   *
   * @param exception exception thrown by middleware, token verification, storage, or a callback
   * @param route route slug for correlation
   * @param uploadId upload identifier for correlation
   * @return the mapped failure, or {@code null} when the exception type has no frozen mapping
   */
  static UploadWebException from(FileRouteException exception, String route, String uploadId) {
    Objects.requireNonNull(exception, "exception");
    HttpStatus status;
    if (exception instanceof UploadUnauthorizedException) {
      status = HttpStatus.UNAUTHORIZED;
    } else if (exception instanceof UploadForbiddenException) {
      status = HttpStatus.FORBIDDEN;
    } else if (exception instanceof UploadMetadataTooLargeException) {
      status = HttpStatus.BAD_REQUEST;
    } else if (exception instanceof UploadTokenInvalidException) {
      status = HttpStatus.UNAUTHORIZED;
    } else if (exception instanceof UploadTokenExpiredException) {
      status = HttpStatus.GONE;
    } else if (exception instanceof StorageException) {
      status = HttpStatus.BAD_GATEWAY;
    } else {
      return null;
    }
    String message = exception.getMessage();
    String detail = message == null || message.isBlank() ? "The upload request failed" : message;
    return new UploadWebException(status, exception.code(), detail, route, uploadId);
  }

  private static String requireText(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
    return value;
  }
}
