package io.github.saibende.fileroute;

/**
 * Request-time middleware for a file route.
 *
 * <p>Middleware runs once for each presign batch after the basic route policy has been validated.
 * It may authenticate the request, narrow or reject the upload, and produce metadata that is
 * carried forward to the completion callback.
 *
 * <p>Metadata is serialized as a JSON object into the completion token and is therefore visible to
 * the browser. Keep it small (4 KB maximum) and never store passwords, access tokens, or sensitive
 * personal data in it. Store only identifiers and resolve confidential records from the application
 * database at completion.
 *
 * @param <M> metadata type passed to the completion handler
 */
@FunctionalInterface
public interface UploadMiddleware<M> {

  /**
   * Handles a presign batch.
   *
   * @param context the request context
   * @return metadata for the completion callback; may be {@code null} when no metadata is needed
   * @throws UploadUnauthorizedException to reject an unauthenticated request with HTTP 401
   * @throws UploadForbiddenException to reject an authenticated request with HTTP 403
   * @throws Exception to fail the request with a server error
   */
  M handle(UploadRequestContext context) throws Exception;
}
