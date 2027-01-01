package io.github.saibende.fileroute.internal.web;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FileSignaturesTest {

  @Test
  void matchesCommonFileSignatures() {
    assertSignature("image/png", bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), true);
    assertSignature("image/jpeg", bytes(0xFF, 0xD8, 0xFF, 0xE0), true);
    assertSignature("image/gif", "GIF89a".getBytes(StandardCharsets.US_ASCII), true);
    assertSignature("image/webp", "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.US_ASCII), true);
    assertSignature("application/pdf", "%PDF-1.7".getBytes(StandardCharsets.US_ASCII), true);
    assertSignature("application/zip", bytes(0x50, 0x4B, 0x03, 0x04), true);
    assertSignature("audio/mpeg", "ID3".getBytes(StandardCharsets.US_ASCII), true);
    assertSignature("video/mp4", "....ftypisom".getBytes(StandardCharsets.US_ASCII), true);
    assertSignature("audio/wav", "RIFF\0\0\0\0WAVE".getBytes(StandardCharsets.US_ASCII), true);
  }

  @Test
  void rejectsContentThatDoesNotMatchDeclaredType() {
    assertSignature(
        "image/png", "<html>not a png</html>".getBytes(StandardCharsets.US_ASCII), false);
    assertSignature("image/jpeg", bytes(0x89, 0x50, 0x4E, 0x47), false);
    assertSignature("image/webp", "RIFF\0\0\0\0AVI ".getBytes(StandardCharsets.US_ASCII), false);
    assertSignature("application/pdf", "plain text".getBytes(StandardCharsets.US_ASCII), false);
    assertSignature("video/mp4", "1234567890".getBytes(StandardCharsets.US_ASCII), false);
    assertSignature("image/png", new byte[0], false);
  }

  @Test
  void skipsInspectionForTypesWithoutKnownSignatureRules() {
    assertFalse(FileSignatures.requiresInspection("text/plain"));
    assertFalse(FileSignatures.requiresInspection("application/octet-stream"));
    assertFalse(FileSignatures.requiresInspection("application/json"));
    assertTrue(FileSignatures.requiresInspection("image/png; charset=binary"));
    assertTrue(FileSignatures.requiresInspection("IMAGE/PNG"));
    assertTrue(FileSignatures.matches("text/plain", "anything".getBytes(StandardCharsets.UTF_8)));
  }

  private static void assertSignature(String contentType, byte[] prefix, boolean expected) {
    assertTrue(FileSignatures.requiresInspection(contentType), contentType);
    org.junit.jupiter.api.Assertions.assertEquals(
        expected, FileSignatures.matches(contentType, prefix), contentType);
  }

  private static byte[] bytes(int... values) {
    byte[] result = new byte[values.length];
    for (int index = 0; index < values.length; index++) {
      result[index] = (byte) values[index];
    }
    return result;
  }
}
