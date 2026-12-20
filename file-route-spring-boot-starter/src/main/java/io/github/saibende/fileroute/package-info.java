/**
 * Public API for declaring and handling direct-to-storage file uploads.
 *
 * <p>The main entry point is {@link io.github.saibende.fileroute.FileRouter}. Annotate a Spring
 * bean with it and declare one or more {@link io.github.saibende.fileroute.FileRoute} methods that
 * return a {@link io.github.saibende.fileroute.FileRouteHandler}. The starter discovers and
 * validates those routes at startup, then exposes the HTTP endpoints described in the project's
 * HTTP contract.
 *
 * <p>The supported public surface consists of this package and {@code
 * io.github.saibende.fileroute.spi}. Types in other packages may change without notice.
 */
package io.github.saibende.fileroute;
