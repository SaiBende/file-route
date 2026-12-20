package com.example.demo;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.Principal;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Development-only header authentication for the sample application.
 *
 * <p>The browser demo sends a {@code X-Dev-User} header when requesting a presigned upload. A valid
 * value is exposed to the starter as the servlet principal, which turns it into an {@link
 * io.github.saibende.fileroute.UploadPrincipal} for route middleware. Requests without a valid
 * header remain unauthenticated.
 *
 * <p>This filter is only intended for local demos. Replace it with Spring Security or another
 * identity integration in production.
 */
@Component
public class DevAuthFilter extends OncePerRequestFilter {

  /** Header carrying the development-only user identifier. */
  public static final String DEV_USER_HEADER = "X-Dev-User";

  private static final Pattern USER_ID_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String header = request.getHeader(DEV_USER_HEADER);
    if (header != null) {
      String candidate = header.trim();
      if (USER_ID_PATTERN.matcher(candidate).matches()) {
        Principal principal = () -> candidate;
        filterChain.doFilter(new DevUserRequest(request, principal), response);
        return;
      }
    }
    filterChain.doFilter(request, response);
  }

  private static final class DevUserRequest extends HttpServletRequestWrapper {

    private final Principal principal;

    private DevUserRequest(HttpServletRequest request, Principal principal) {
      super(request);
      this.principal = principal;
    }

    @Override
    public Principal getUserPrincipal() {
      return principal;
    }
  }
}
