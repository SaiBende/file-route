package io.github.saibende.fileroute;

import java.util.Objects;

/**
 * Defines the request-time middleware and completion callback for a route.
 *
 * <p>The middleware runs once per presign batch. It receives the authenticated request context and
 * returns typed metadata that is carried to completion. The completion handler runs only after the
 * stored object has been verified by the starter.
 *
 * <p>The handler is created during application startup, not per request. Capture injected services
 * in the handler's lambdas rather than performing request-specific work in the route method itself.
 *
 * @param <M> metadata type produced by the middleware and passed to the completion handler
 * @param <R> result type returned to the frontend as {@code serverData}
 * @param middleware request-time middleware; must not be {@code null}
 * @param onUploadComplete completion callback; must not be {@code null}
 */
public record FileRouteHandler<M, R>(
    UploadMiddleware<M> middleware, UploadCompleteHandler<M, R> onUploadComplete) {

  /**
   * Creates a route handler.
   *
   * @param middleware request-time middleware
   * @param onUploadComplete completion callback
   * @throws NullPointerException when either argument is {@code null}
   */
  public FileRouteHandler {
    Objects.requireNonNull(middleware, "middleware");
    Objects.requireNonNull(onUploadComplete, "onUploadComplete");
  }

  /**
   * Creates a handler for a route that does not need middleware metadata.
   *
   * <p>The completion handler receives {@code null} metadata.
   *
   * @param onUploadComplete completion callback
   * @param <R> result type returned to the frontend as {@code serverData}
   * @return a route handler with {@link Void} metadata
   * @throws NullPointerException when {@code onUploadComplete} is {@code null}
   */
  public static <R> FileRouteHandler<Void, R> withoutMetadata(
      UploadCompleteHandler<Void, R> onUploadComplete) {
    Objects.requireNonNull(onUploadComplete, "onUploadComplete");
    return new FileRouteHandler<>(context -> null, onUploadComplete);
  }
}
