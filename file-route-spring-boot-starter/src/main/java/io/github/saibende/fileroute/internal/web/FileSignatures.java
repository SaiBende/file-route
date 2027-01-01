package io.github.saibende.fileroute.internal.web;

import java.util.Locale;
import java.util.Set;

/** Magic-byte checks for common declared MIME types. */
final class FileSignatures {

  /** Maximum number of leading bytes needed by any supported signature rule. */
  static final int PREFIX_LENGTH = 64;

  private static final Set<String> ZIP_TYPES =
      Set.of(
          "application/zip",
          "application/x-zip-compressed",
          "application/java-archive",
          "application/epub+zip",
          "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
          "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
          "application/vnd.openxmlformats-officedocument.presentationml.presentation",
          "application/vnd.oasis.opendocument.text",
          "application/vnd.oasis.opendocument.spreadsheet",
          "application/vnd.oasis.opendocument.presentation");

  private static final Set<String> ISO_BMFF_TYPES =
      Set.of("video/mp4", "audio/mp4", "image/avif", "image/heic", "image/heif");

  private FileSignatures() {}

  /**
   * Returns whether the declared MIME type has a known signature rule.
   *
   * @param contentType declared MIME type
   * @return {@code true} when stored bytes can be validated against the declared type
   */
  static boolean requiresInspection(String contentType) {
    String type = normalize(contentType);
    if (type == null) {
      return false;
    }
    return switch (type) {
      case "image/jpeg",
              "image/png",
              "image/gif",
              "image/webp",
              "image/bmp",
              "image/tiff",
              "image/x-icon",
              "image/vnd.microsoft.icon",
              "application/pdf",
              "application/gzip",
              "application/x-gzip",
              "audio/mpeg",
              "audio/wav",
              "audio/x-wav",
              "audio/wave",
              "audio/ogg",
              "video/ogg",
              "application/ogg",
              "audio/flac",
              "audio/webm",
              "video/webm",
              "video/x-matroska",
              "audio/x-matroska" ->
          true;
      default -> ZIP_TYPES.contains(type) || ISO_BMFF_TYPES.contains(type);
    };
  }

  /**
   * Checks leading object bytes against the signature rule for a declared MIME type.
   *
   * <p>Types without a known signature rule are not inspected and always match.
   *
   * @param contentType declared MIME type
   * @param prefix leading stored bytes
   * @return {@code true} when the bytes match or the type has no signature rule
   */
  static boolean matches(String contentType, byte[] prefix) {
    String type = normalize(contentType);
    if (type == null || prefix == null) {
      return false;
    }
    if (!requiresInspection(type)) {
      return true;
    }
    if (ZIP_TYPES.contains(type)) {
      return startsWith(prefix, 0x50, 0x4B, 0x03, 0x04)
          || startsWith(prefix, 0x50, 0x4B, 0x05, 0x06)
          || startsWith(prefix, 0x50, 0x4B, 0x07, 0x08);
    }
    if (ISO_BMFF_TYPES.contains(type)) {
      return ascii(prefix, 4, "ftyp");
    }
    return switch (type) {
      case "image/jpeg" -> startsWith(prefix, 0xFF, 0xD8, 0xFF);
      case "image/png" -> startsWith(prefix, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A);
      case "image/gif" -> ascii(prefix, 0, "GIF87a") || ascii(prefix, 0, "GIF89a");
      case "image/webp" -> ascii(prefix, 0, "RIFF") && ascii(prefix, 8, "WEBP");
      case "image/bmp" -> ascii(prefix, 0, "BM");
      case "image/tiff" ->
          startsWith(prefix, 0x49, 0x49, 0x2A, 0x00) || startsWith(prefix, 0x4D, 0x4D, 0x00, 0x2A);
      case "image/x-icon", "image/vnd.microsoft.icon" -> startsWith(prefix, 0x00, 0x00, 0x01, 0x00);
      case "application/pdf" -> ascii(prefix, 0, "%PDF-");
      case "application/gzip", "application/x-gzip" -> startsWith(prefix, 0x1F, 0x8B);
      case "audio/mpeg" ->
          ascii(prefix, 0, "ID3")
              || (prefix.length >= 2 && (prefix[0] & 0xFF) == 0xFF && (prefix[1] & 0xE0) == 0xE0);
      case "audio/wav", "audio/x-wav", "audio/wave" ->
          ascii(prefix, 0, "RIFF") && ascii(prefix, 8, "WAVE");
      case "audio/ogg", "video/ogg", "application/ogg" -> ascii(prefix, 0, "OggS");
      case "audio/flac" -> ascii(prefix, 0, "fLaC");
      case "audio/webm", "video/webm", "video/x-matroska", "audio/x-matroska" ->
          startsWith(prefix, 0x1A, 0x45, 0xDF, 0xA3);
      default -> true;
    };
  }

  private static String normalize(String contentType) {
    if (contentType == null || contentType.isBlank()) {
      return null;
    }
    String value = contentType.trim().toLowerCase(Locale.ROOT);
    int semicolon = value.indexOf(';');
    if (semicolon >= 0) {
      value = value.substring(0, semicolon).trim();
    }
    return value.isEmpty() ? null : value;
  }

  private static boolean startsWith(byte[] data, int... expected) {
    return matchesAt(data, 0, expected);
  }

  private static boolean ascii(byte[] data, int offset, String expected) {
    if (data == null || offset < 0 || data.length < offset + expected.length()) {
      return false;
    }
    for (int index = 0; index < expected.length(); index++) {
      if ((data[offset + index] & 0xFF) != expected.charAt(index)) {
        return false;
      }
    }
    return true;
  }

  private static boolean matchesAt(byte[] data, int offset, int... expected) {
    if (data == null || offset < 0 || data.length < offset + expected.length) {
      return false;
    }
    for (int index = 0; index < expected.length; index++) {
      if ((data[offset + index] & 0xFF) != (expected[index] & 0xFF)) {
        return false;
      }
    }
    return true;
  }
}
