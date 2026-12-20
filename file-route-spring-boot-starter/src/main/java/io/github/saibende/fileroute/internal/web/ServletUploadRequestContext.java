package io.github.saibende.fileroute.internal.web;

import io.github.saibende.fileroute.UploadFile;
import io.github.saibende.fileroute.UploadPrincipal;
import io.github.saibende.fileroute.UploadRequestContext;
import io.github.saibende.fileroute.UploadRoute;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Servlet-backed request context passed to route middleware during presign. */
final class ServletUploadRequestContext implements UploadRequestContext {

  private final UploadRoute route;
  private final List<UploadFile> files;
  private final HttpServletRequest request;
  private final Optional<UploadPrincipal> principal;

  /**
   * Creates a request context.
   *
   * @param route effective route configuration
   * @param files validated declared files in request order
   * @param request current servlet request
   */
  ServletUploadRequestContext(
      UploadRoute route, List<UploadFile> files, HttpServletRequest request) {
    this.route = Objects.requireNonNull(route, "route");
    this.files = List.copyOf(Objects.requireNonNull(files, "files"));
    this.request = Objects.requireNonNull(request, "request");
    this.principal = resolvePrincipal(request);
  }

  @Override
  public UploadRoute route() {
    return route;
  }

  @Override
  public List<UploadFile> files() {
    return files;
  }

  @Override
  public Optional<UploadPrincipal> principal() {
    return principal;
  }

  @Override
  public HttpServletRequest request() {
    return request;
  }

  private static Optional<UploadPrincipal> resolvePrincipal(HttpServletRequest request) {
    Principal servletPrincipal = request.getUserPrincipal();
    if (servletPrincipal == null || isAnonymous(servletPrincipal)) {
      return Optional.empty();
    }
    String name = servletPrincipal.getName();
    if (name == null || name.isBlank()) {
      return Optional.empty();
    }
    return Optional.of(new UploadPrincipal(name, name));
  }

  /**
   * Detects Spring Security's anonymous authentication token without requiring Spring Security on
   * the classpath. Treating that token as an authenticated principal would make {@code
   * requirePrincipal()} ineffective in secured applications.
   */
  private static boolean isAnonymous(Principal principal) {
    for (Class<?> type = principal.getClass(); type != null; type = type.getSuperclass()) {
      if ("org.springframework.security.authentication.AnonymousAuthenticationToken"
          .equals(type.getName())) {
        return true;
      }
    }
    return false;
  }
}
