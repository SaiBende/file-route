package io.github.saibende.fileroute.internal.storage;

/**
 * Signalled when a local signed download link is valid but has expired.
 *
 * <p>This is an internal type used by the local storage controller to return a safe error response.
 */
public final class LocalDownloadExpiredException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** Creates the exception with a default message. */
  public LocalDownloadExpiredException() {
    super("Download link has expired");
  }
}
