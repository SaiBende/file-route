package io.github.saibende.fileroute;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares an upload route on a method of a {@link FileRouter} bean.
 *
 * <p>The annotated method is invoked once during startup and must return a {@link
 * FileRouteHandler}. The handler separates the request-time middleware from the post-upload
 * completion callback. Route methods must be public and non-static.
 *
 * <p>Example:
 *
 * <pre>{@code
 * @FileRoute(
 *     slug = "user-avatar",
 *     description = "User profile avatar",
 *     maxSize = "5MB",
 *     maxFiles = 1,
 *     allowedTypes = {"image/jpeg", "image/png", "image/webp"})
 * public FileRouteHandler<AvatarMeta, AvatarResult> avatarUpload() {
 *   return new FileRouteHandler<>(
 *       context -> new AvatarMeta(context.requirePrincipal().id()),
 *       (file, metadata) -> new AvatarResult(file.publicUrl().orElse(null)));
 * }
 * }</pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface FileRoute {

  /**
   * URL-safe route slug, for example {@code user-avatar}.
   *
   * <p>The slug must match {@code [a-z0-9](?:[a-z0-9-]*[a-z0-9])?} and must be unique across all
   * routers in the application.
   *
   * @return the route slug
   */
  String slug();

  /**
   * Human-readable route description exposed by the route configuration endpoint.
   *
   * @return the description, or an empty string when omitted
   */
  String description() default "";

  /**
   * Maximum size of each uploaded file.
   *
   * <p>Values use Spring's {@link org.springframework.util.unit.DataSize} syntax, for example
   * {@code 512KB}, {@code 5MB}, or {@code 1GB}. When empty, the global {@code
   * fileroute.limits.max-file-size} setting applies.
   *
   * @return the maximum file size expression, or an empty string to use the global limit
   */
  String maxSize() default "";

  /**
   * Maximum number of files accepted in a single presign batch.
   *
   * @return the maximum file count; must be at least one
   */
  int maxFiles() default 1;

  /**
   * Allowed MIME types for the route.
   *
   * <p>Exact types such as {@code image/png} and wildcards such as {@code image/*} are supported.
   * An empty array means that the route applies no additional type restriction beyond storage and
   * global validation.
   *
   * @return the allowed MIME types, or an empty array for no route-level restriction
   */
  String[] allowedTypes() default {};
}
