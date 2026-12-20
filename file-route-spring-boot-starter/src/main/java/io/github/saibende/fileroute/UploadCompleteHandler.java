package io.github.saibende.fileroute;

/**
 * Completion callback for a file route.
 *
 * <p>The callback runs after the starter has verified that the uploaded object exists and matches
 * the expected size and content type. It is synchronous with the completion request, and its return
 * value is sent to the frontend as {@code serverData}.
 *
 * <p>Completion is <strong>at-least-once</strong>. Retries, restarts, and multiple application
 * instances can invoke the callback more than once for the same upload. Use {@link
 * StoredFile#uploadId()} as the idempotency key. Delegating to a transactional Spring service is
 * recommended; this callback itself is not transactional.
 *
 * @param <M> metadata type produced by {@link UploadMiddleware}
 * @param <R> result type returned to the frontend as {@code serverData}
 */
@FunctionalInterface
public interface UploadCompleteHandler<M, R> {

  /**
   * Handles a verified upload.
   *
   * @param file the verified stored file
   * @param metadata metadata produced by the middleware; may be {@code null}
   * @return data returned to the frontend as {@code serverData}; may be {@code null} to omit it
   * @throws Exception to fail the completion request so the client can retry
   */
  R handle(StoredFile file, M metadata) throws Exception;
}
