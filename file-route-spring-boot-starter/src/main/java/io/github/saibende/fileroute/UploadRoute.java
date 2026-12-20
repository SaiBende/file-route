package io.github.saibende.fileroute;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.util.unit.DataSize;

/**
 * Effective configuration of a registered upload route.
 *
 * <p>Values are resolved from {@link FileRoute} at startup. A route's effective size limit cannot
 * exceed the global limit configured through {@code fileroute.limits.max-file-size}.
 *
 * @param slug URL-safe route slug
 * @param description human-readable description; an empty string when omitted
 * @param maxSize maximum size of each uploaded file
 * @param maxFiles maximum number of files accepted in one presign batch
 * @param allowedTypes allowed MIME types; an empty set means no route-level type restriction
 */
public record UploadRoute(
    String slug, String description, DataSize maxSize, int maxFiles, Set<MediaType> allowedTypes) {

  /**
   * Creates a route configuration.
   *
   * @throws IllegalArgumentException when the slug is blank, the size limit is not positive, or the
   *     file count is less than one
   * @throws NullPointerException when {@code maxSize} is {@code null}
   */
  public UploadRoute {
    if (slug == null || slug.isBlank()) {
      throw new IllegalArgumentException("slug must not be blank");
    }
    description = description == null ? "" : description;
    Objects.requireNonNull(maxSize, "maxSize");
    if (maxSize.toBytes() <= 0) {
      throw new IllegalArgumentException("maxSize must be greater than zero");
    }
    if (maxFiles < 1) {
      throw new IllegalArgumentException("maxFiles must be at least one");
    }
    allowedTypes =
        allowedTypes == null
            ? Set.of()
            : Collections.unmodifiableSet(new LinkedHashSet<>(allowedTypes));
  }
}
