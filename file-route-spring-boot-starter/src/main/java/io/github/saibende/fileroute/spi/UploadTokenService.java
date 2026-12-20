package io.github.saibende.fileroute.spi;

import io.github.saibende.fileroute.UploadMetadataTooLargeException;
import io.github.saibende.fileroute.UploadTokenExpiredException;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import java.lang.reflect.Type;

/**
 * Signs and verifies stateless completion tokens.
 *
 * <p>The default implementation is a compact JWT signed with HS256. Applications can replace it by
 * registering their own bean of this type, for example to integrate an external key service. A
 * custom implementation must preserve the security properties of the contract: signatures must be
 * verified before claims are trusted, expiry must be enforced, and metadata must be deserialized
 * only after verification.
 */
public interface UploadTokenService {

  /**
   * Issues a completion token for one uploaded file.
   *
   * <p>The metadata must serialize to a JSON object and is embedded in the token. It is visible to
   * the browser and must not contain secrets or sensitive personal data. The serialized metadata
   * must not exceed 4 KB.
   *
   * @param claims upload claims to bind into the token
   * @param metadata typed middleware metadata, or {@code null} when the route has none
   * @return a compact serialized completion token
   * @throws UploadMetadataTooLargeException when serialized metadata exceeds the token limit
   */
  String issue(UploadTokenClaims claims, Object metadata);

  /**
   * Verifies a completion token and deserializes its metadata.
   *
   * @param token compact serialized completion token
   * @param expectedRoute route slug required by the current endpoint
   * @param metadataType metadata type declared by the route handler; use {@link Void} to verify the
   *     claims without deserializing metadata
   * @return verified claims and typed metadata
   * @throws UploadTokenInvalidException when the token is malformed, tampered with, or bound to a
   *     different route
   * @throws UploadTokenExpiredException when the token has expired
   */
  UploadToken verify(String token, String expectedRoute, Type metadataType);

  /**
   * Verifies a completion token without deserializing its metadata.
   *
   * <p>Use this method for endpoints that only need the signed key, size, type, and upload
   * identifier, such as a provider-hosted upload endpoint. The default implementation delegates to
   * {@link #verify(String, String, Type)} with {@link Void}.
   *
   * @param token compact serialized completion token
   * @param expectedRoute route slug required by the current endpoint
   * @return verified upload claims
   * @throws UploadTokenInvalidException when the token is malformed, tampered with, or bound to a
   *     different route
   * @throws UploadTokenExpiredException when the token has expired
   */
  default UploadTokenClaims verifyClaims(String token, String expectedRoute) {
    return verify(token, expectedRoute, Void.class).claims();
  }
}
