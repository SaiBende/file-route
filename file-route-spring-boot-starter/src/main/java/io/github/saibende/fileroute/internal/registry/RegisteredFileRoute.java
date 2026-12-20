package io.github.saibende.fileroute.internal.registry;

import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.StoredFile;
import io.github.saibende.fileroute.UploadCompleteHandler;
import io.github.saibende.fileroute.UploadMiddleware;
import io.github.saibende.fileroute.UploadRequestContext;
import io.github.saibende.fileroute.UploadRoute;
import java.lang.reflect.Method;
import java.util.Objects;
import org.springframework.core.ResolvableType;

/**
 * A validated route and its handler.
 *
 * <p>This is an internal type. It is public so the web and token layers can use it across packages,
 * but it is not part of the supported public API.
 *
 * @param <M> metadata type
 * @param <R> completion result type
 */
public final class RegisteredFileRoute<M, R> {

  private final UploadRoute route;
  private final FileRouteHandler<M, R> handler;
  private final ResolvableType metadataType;
  private final ResolvableType resultType;
  private final String beanName;
  private final Method method;

  /**
   * Creates a registered route.
   *
   * @param route effective route configuration
   * @param handler validated handler
   * @param metadataType resolved metadata type
   * @param resultType resolved completion result type
   * @param beanName router bean name
   * @param method route method
   */
  public RegisteredFileRoute(
      UploadRoute route,
      FileRouteHandler<M, R> handler,
      ResolvableType metadataType,
      ResolvableType resultType,
      String beanName,
      Method method) {
    this.route = Objects.requireNonNull(route, "route");
    this.handler = Objects.requireNonNull(handler, "handler");
    this.metadataType = Objects.requireNonNull(metadataType, "metadataType");
    this.resultType = Objects.requireNonNull(resultType, "resultType");
    this.beanName = Objects.requireNonNull(beanName, "beanName");
    this.method = Objects.requireNonNull(method, "method");
  }

  /** Returns the effective route configuration. */
  public UploadRoute route() {
    return route;
  }

  /** Returns the route slug. */
  public String slug() {
    return route.slug();
  }

  /** Returns the metadata type declared by the handler. */
  public ResolvableType metadataType() {
    return metadataType;
  }

  /** Returns the completion result type declared by the handler. */
  public ResolvableType resultType() {
    return resultType;
  }

  /** Returns the router bean name. */
  public String beanName() {
    return beanName;
  }

  /** Returns the route method. */
  public Method method() {
    return method;
  }

  /** Returns a human-readable route label for diagnostics. */
  public String label() {
    return method.getDeclaringClass().getName() + "#" + method.getName();
  }

  /**
   * Invokes the route middleware.
   *
   * @param context presign request context
   * @return the metadata object
   * @throws Exception when the middleware fails
   */
  public Object invokeMiddleware(UploadRequestContext context) throws Exception {
    UploadMiddleware<M> middleware = handler.middleware();
    return middleware.handle(context);
  }

  /**
   * Invokes the completion handler.
   *
   * @param file verified stored file
   * @param metadata metadata previously produced by the middleware
   * @return the completion result
   * @throws Exception when the callback fails
   */
  @SuppressWarnings("unchecked")
  public Object invokeComplete(StoredFile file, Object metadata) throws Exception {
    UploadCompleteHandler<M, R> complete = handler.onUploadComplete();
    return complete.handle(file, (M) metadata);
  }
}
