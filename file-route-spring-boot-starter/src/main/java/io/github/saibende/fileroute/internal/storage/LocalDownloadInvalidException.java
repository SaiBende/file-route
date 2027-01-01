package io.github.saibende.fileroute.internal.storage;

/**
 * Signalled when a local signed download link is malformed or its signature is invalid.
 *
 * <p>This is an internal type used by the local storage controller to return a safe error response.
 */
public final class LocalDownloadInvalidException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception with a default message. */
  public LocalDownloadInvalidException() {
    super("Download link is invalid");
  }
}
