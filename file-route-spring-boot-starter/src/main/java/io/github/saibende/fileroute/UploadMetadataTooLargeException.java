package io.github.saibende.fileroute;

/**
 * Rejects middleware metadata that cannot fit into a completion token.
 *
 * <p>Metadata is signed into the token and capped at 4 KB of serialized JSON. The starter maps this
 * exception to HTTP 400 with the {@code INVALID_UPLOAD_REQUEST} error code. Return identifiers from
 * the middleware and resolve larger records from application storage at completion time.
 */
public final class UploadMetadataTooLargeException extends FileRouteException {

  private static final long serialVersionUID = 1L;

  /** Stable error code included in the HTTP error response. */
  public static final String CODE = "INVALID_UPLOAD_REQUEST";

  /**
   * Creates an exception for metadata above the token limit.
   *
   * @param maxBytes maximum serialized metadata size in bytes
   */
  public UploadMetadataTooLargeException(int maxBytes) {
    super(CODE, "Upload metadata exceeds the " + maxBytes + " byte limit");
  }
}
