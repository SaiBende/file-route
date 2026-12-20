package io.github.saibende.fileroute;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;

/**
 * Request context passed to route middleware during a presign request.
 *
 * <p>Instances are created by the starter and are valid only for the duration of the middleware
 * call. Do not retain the context or its request beyond that call.
 */
public interface UploadRequestContext {

  /**
   * Returns the effective route configuration, including resolved size and file-count limits.
   *
   * @return the route configuration; never {@code null}
   */
  UploadRoute route();

  /**
   * Returns the files declared by the client for this batch, in request order.
   *
   * @return an unmodifiable list of declared files; never {@code null}
   */
  List<UploadFile> files();

  /**
   * Returns the authenticated principal for this request, when one is available.
   *
   * <p>An empty optional means the request is not authenticated. Do not infer authentication from a
   * raw servlet principal, which may represent an anonymous token in applications using Spring
   * Security.
   *
   * @return the authenticated principal, or empty when unauthenticated
   */
  Optional<UploadPrincipal> principal();

  /**
   * Returns the underlying servlet request.
   *
   * <p>Prefer {@link #principal()}, {@link #files()}, and {@link #route()} for normal route logic.
   * The request is exposed for advanced integrations such as reading a custom header or tenant
   * identifier.
   *
   * @return the current servlet request; never {@code null}
   */
  HttpServletRequest request();

  /**
   * Returns the authenticated principal or rejects the request with an unauthorized error.
   *
   * @return the authenticated principal; never {@code null}
   * @throws UploadUnauthorizedException when no principal is available
   */
  default UploadPrincipal requirePrincipal() {
    return principal().orElseThrow(UploadUnauthorizedException::new);
  }
}
