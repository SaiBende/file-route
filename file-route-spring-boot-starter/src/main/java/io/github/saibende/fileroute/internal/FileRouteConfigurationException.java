package io.github.saibende.fileroute.internal;

import java.util.List;
import java.util.Objects;

/**
 * Raised when the starter's configuration or route definitions fail startup validation.
 *
 * <p>This is an internal type. It is public so auto-configuration, route discovery, and tests can
 * use it across packages, but it is not part of the supported public API.
 */
public final class FileRouteConfigurationException extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  private final List<String> errors;

  /**
   * Creates a configuration failure from one or more validation errors.
   *
   * @param errors human-readable validation errors
   * @throws NullPointerException when {@code errors} is {@code null}
   */
  public FileRouteConfigurationException(List<String> errors) {
    super(buildMessage(Objects.requireNonNull(errors, "errors")));
    this.errors = List.copyOf(errors);
  }

  /**
   * Returns every validation error discovered during startup.
   *
   * @return immutable validation errors
   */
  public List<String> errors() {
    return errors;
  }

  private static String buildMessage(List<String> errors) {
    StringBuilder message = new StringBuilder("File Route startup validation failed:");
    for (String error : errors) {
      message.append(System.lineSeparator()).append(" - ").append(error);
    }
    return message.toString();
  }
}
