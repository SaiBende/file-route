package io.github.saibende.fileroute;

/**
 * Authenticated subject associated with an upload request.
 *
 * <p>A principal is present only for authenticated requests. Use {@link
 * UploadRequestContext#principal()} to access it as an optional value, or {@link
 * UploadRequestContext#requirePrincipal()} to reject unauthenticated requests.
 *
 * <p>{@link #isAuthenticated()} is provided for framework integrations and explicit checks. Any
 * principal constructed with a non-blank identifier represents an authenticated subject.
 *
 * @param id stable unique identifier for the authenticated subject
 * @param name display name; defaults to {@link #id()} when omitted or blank
 */
public record UploadPrincipal(String id, String name) {

  /**
   * Creates a principal.
   *
   * @throws IllegalArgumentException when {@code id} is null or blank
   */
  public UploadPrincipal {
    if (id == null || id.isBlank()) {
      throw new IllegalArgumentException("id must not be blank");
    }
    if (name == null || name.isBlank()) {
      name = id;
    }
  }

  /**
   * Reports whether this principal represents an authenticated subject.
   *
   * @return {@code true}; instances cannot be created with a blank identifier
   */
  public boolean isAuthenticated() {
    return true;
  }
}
