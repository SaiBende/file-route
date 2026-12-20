package io.github.saibende.fileroute;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.stereotype.Component;

/**
 * Marks a Spring bean that declares file upload routes.
 *
 * <p>A router is a regular Spring component with public, non-static methods annotated with {@link
 * FileRoute}. Each route method must return a {@link FileRouteHandler}; the starter reads the
 * generic metadata and result types from that return type at startup. Classes that need to be
 * proxied must not be final.
 *
 * <p>Because this annotation is meta-annotated with {@link Component}, component scanning discovers
 * annotated classes without additional configuration. When the bean is proxied, the starter
 * resolves the user class behind the proxy before inspecting route methods.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Component
public @interface FileRouter {}
