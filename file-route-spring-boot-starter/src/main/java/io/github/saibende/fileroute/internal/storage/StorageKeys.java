package io.github.saibende.fileroute.internal.storage;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** Shared validation for provider-neutral storage object keys. */
final class StorageKeys {

  private static final Pattern KEY_SEGMENT_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

  private StorageKeys() {}

  /**
   * Validates that a storage object key is a safe relative slash-separated path.
   *
   * @param key storage object key
   * @return the validated key
   * @throws IllegalArgumentException when the key is blank, absolute, or contains unsafe segments
   */
  static String requireKey(String key) {
    requireText(key, "key");
    if (key.indexOf('\\') >= 0 || key.startsWith("/") || key.endsWith("/") || key.contains("//")) {
      throw new IllegalArgumentException("key must be a relative slash-separated path");
    }
    try {
      Path.of(key);
    } catch (InvalidPathException ex) {
      throw new IllegalArgumentException("key is not a valid path", ex);
    }
    for (String segment : key.split("/", -1)) {
      if (!KEY_SEGMENT_PATTERN.matcher(segment).matches()) {
        throw new IllegalArgumentException("key contains an invalid path segment");
      }
    }
    return key;
  }

  private static void requireText(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }
}
