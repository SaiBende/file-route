package io.github.saibende.fileroute.spi;

import java.util.Objects;

/**
 * Verified contents of a completion token.
 *
 * <p>The claims are trusted only after the token signature, issuer, expiry, and expected route have
 * been verified. Metadata was deserialized into the route's declared metadata type.
 *
 * @param claims verified upload claims
 * @param metadata typed metadata produced by the route middleware during presign; may be {@code
 *     null}
 */
public record UploadToken(UploadTokenClaims claims, Object metadata) {

  /**
   * Creates a verified token result.
   *
   * @throws NullPointerException when {@code claims} is {@code null}
   */
  public UploadToken {
    Objects.requireNonNull(claims, "claims");
  }
}
