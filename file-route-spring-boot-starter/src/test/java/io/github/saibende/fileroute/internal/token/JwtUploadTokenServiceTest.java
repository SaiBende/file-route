package io.github.saibende.fileroute.internal.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.saibende.fileroute.UploadMetadataTooLargeException;
import io.github.saibende.fileroute.UploadTokenExpiredException;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.UploadToken;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JwtUploadTokenServiceTest {

  private static final String SECRET = "0123456789abcdef0123456789abcdef";
  private static final String OTHER_SECRET = "fedcba9876543210fedcba9876543210";
  private static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");

  @Test
  void issuesAndVerifiesTokenWithTypedMetadata() throws Exception {
    JwtUploadTokenService service = service(SECRET, NOW);

    String token = service.issue(claims(), new AvatarMeta("user-1", 512, true));

    SignedJWT jwt = SignedJWT.parse(token);
    assertEquals(JWSAlgorithm.HS256, jwt.getHeader().getAlgorithm());
    assertEquals(JOSEObjectType.JWT, jwt.getHeader().getType());
    assertFalse(jwt.getHeader().getKeyID() == null || jwt.getHeader().getKeyID().isBlank());

    JWTClaimsSet jwtClaims = jwt.getJWTClaimsSet();
    assertEquals("fileroute", jwtClaims.getIssuer());
    assertEquals("user-1", jwtClaims.getSubject());
    assertEquals("user-avatar", jwtClaims.getClaim("route"));
    assertEquals("upload-1", jwtClaims.getClaim("uploadId"));
    assertEquals("uploads/user-avatar/upload-1.png", jwtClaims.getClaim("key"));
    assertEquals(Long.valueOf(128L), jwtClaims.getLongClaim("size"));
    assertEquals("image/png", jwtClaims.getClaim("type"));
    assertEquals("avatar.png", jwtClaims.getClaim("name"));
    assertEquals(NOW, jwtClaims.getIssueTime().toInstant());
    assertEquals(NOW.plus(Duration.ofHours(1)), jwtClaims.getExpirationTime().toInstant());
    assertTrue(jwtClaims.getClaim("meta") instanceof Map<?, ?>);

    UploadToken verified = service.verify(token, "user-avatar", AvatarMeta.class);
    assertEquals(claims(), verified.claims());
    assertEquals(new AvatarMeta("user-1", 512, true), verified.metadata());
  }

  @Test
  void omitsMetadataAndSubjectForAnonymousUpload() throws Exception {
    JwtUploadTokenService service = service(SECRET, NOW);
    UploadTokenClaims anonymous =
        new UploadTokenClaims(
            "document",
            "upload-2",
            "uploads/document/upload-2.pdf",
            2048,
            "application/pdf",
            "report.pdf",
            null);

    String token = service.issue(anonymous, null);

    JWTClaimsSet jwtClaims = SignedJWT.parse(token).getJWTClaimsSet();
    assertNull(jwtClaims.getSubject());
    assertNull(jwtClaims.getClaim("meta"));

    UploadToken verified = service.verify(token, "document", Void.class);
    assertEquals(anonymous, verified.claims());
    assertNull(verified.metadata());
  }

  @Test
  void rejectsTamperedToken() {
    JwtUploadTokenService service = service(SECRET, NOW);
    String token = service.issue(claims(), null);
    char last = token.charAt(token.length() - 1);
    String tampered = token.substring(0, token.length() - 1) + (last == 'A' ? 'B' : 'A');

    UploadTokenInvalidException exception =
        assertThrows(
            UploadTokenInvalidException.class,
            () -> service.verify(tampered, "user-avatar", AvatarMeta.class));
    assertEquals(UploadTokenInvalidException.CODE, exception.code());
  }

  @Test
  void rejectsTokenSignedWithAnotherSecret() {
    JwtUploadTokenService issuer = service(SECRET, NOW);
    JwtUploadTokenService verifier = service(OTHER_SECRET, NOW);
    String token = issuer.issue(claims(), null);

    UploadTokenInvalidException exception =
        assertThrows(
            UploadTokenInvalidException.class,
            () -> verifier.verify(token, "user-avatar", AvatarMeta.class));
    assertEquals(UploadTokenInvalidException.CODE, exception.code());
  }

  @Test
  void rejectsExpiredToken() {
    JwtUploadTokenService issuer = service(SECRET, NOW);
    String token = issuer.issue(claims(), null);
    JwtUploadTokenService verifier = service(SECRET, NOW.plus(Duration.ofHours(1)));

    UploadTokenExpiredException exception =
        assertThrows(
            UploadTokenExpiredException.class,
            () -> verifier.verify(token, "user-avatar", AvatarMeta.class));
    assertEquals(UploadTokenExpiredException.CODE, exception.code());
  }

  @Test
  void rejectsTokenForAnotherRoute() {
    JwtUploadTokenService service = service(SECRET, NOW);
    String token = service.issue(claims(), null);

    UploadTokenInvalidException exception =
        assertThrows(
            UploadTokenInvalidException.class,
            () -> service.verify(token, "document", AvatarMeta.class));
    assertEquals(UploadTokenInvalidException.CODE, exception.code());
  }

  @Test
  void rejectsTokenWithModifiedStorageKey() {
    JwtUploadTokenService service = service(SECRET, NOW);
    String token = service.issue(claims(), null);
    String[] parts = token.split("\\.");
    String payload = new Base64URL(parts[1]).decodeToString();
    String modifiedPayload =
        payload.replace("uploads/user-avatar/upload-1.png", "uploads/user-avatar/upload-9.png");
    assertNotEquals(payload, modifiedPayload);
    String modifiedToken = parts[0] + "." + Base64URL.encode(modifiedPayload) + "." + parts[2];

    assertThrows(
        UploadTokenInvalidException.class,
        () -> service.verify(modifiedToken, "user-avatar", AvatarMeta.class));
  }

  @Test
  void rejectsMetadataReadAsIncompatibleType() {
    JwtUploadTokenService service = service(SECRET, NOW);
    String token = service.issue(claims(), new AvatarMeta("user-1", 512, true));

    assertThrows(
        UploadTokenInvalidException.class,
        () -> service.verify(token, "user-avatar", String.class));
  }

  @Test
  void rejectsOversizedMetadata() {
    JwtUploadTokenService service = service(SECRET, NOW);
    BigMeta metadata = new BigMeta("x".repeat(JwtUploadTokenService.MAX_METADATA_BYTES));

    UploadMetadataTooLargeException exception =
        assertThrows(
            UploadMetadataTooLargeException.class, () -> service.issue(claims(), metadata));
    assertEquals(UploadMetadataTooLargeException.CODE, exception.code());
    assertTrue(exception.getMessage().contains("4096"));
  }

  @Test
  void allowsEphemeralSecretInLocalMode() {
    FileRouteProperties properties = properties(null);
    JwtUploadTokenService first = new JwtUploadTokenService(properties, fixedClock(NOW));
    JwtUploadTokenService second = new JwtUploadTokenService(properties, fixedClock(NOW));

    String token = first.issue(claims(), null);
    UploadToken verified = first.verify(token, "user-avatar", AvatarMeta.class);
    assertEquals(claims(), verified.claims());

    assertThrows(
        UploadTokenInvalidException.class,
        () -> second.verify(token, "user-avatar", AvatarMeta.class));
  }

  @Test
  void requiresSecretOutsideLocalMode() {
    FileRouteProperties properties = properties(null);
    properties.setProvider("s3");

    FileRouteConfigurationException exception =
        assertThrows(
            FileRouteConfigurationException.class,
            () -> new JwtUploadTokenService(properties, fixedClock(NOW)));
    assertTrue(exception.getMessage().contains("fileroute.signing-secret is required"));
  }

  @Test
  void rejectsShortSecret() {
    FileRouteProperties properties = properties("too-short");

    FileRouteConfigurationException exception =
        assertThrows(
            FileRouteConfigurationException.class,
            () -> new JwtUploadTokenService(properties, fixedClock(NOW)));
    assertTrue(exception.getMessage().contains("at least 32 bytes"));
  }

  @Test
  void rejectsNonPositiveCompletionTokenTtl() {
    FileRouteProperties properties = properties(SECRET);
    properties.setCompletionTokenTtl(Duration.ZERO);

    FileRouteConfigurationException exception =
        assertThrows(
            FileRouteConfigurationException.class,
            () -> new JwtUploadTokenService(properties, fixedClock(NOW)));
    assertTrue(exception.getMessage().contains("completion-token-ttl"));
  }

  @Test
  void rejectsMalformedAndMissingTokens() {
    JwtUploadTokenService service = service(SECRET, NOW);

    assertThrows(
        UploadTokenInvalidException.class,
        () -> service.verify("not-a-token", "user-avatar", AvatarMeta.class));
    assertThrows(
        UploadTokenInvalidException.class,
        () -> service.verify("", "user-avatar", AvatarMeta.class));
    assertThrows(
        UploadTokenInvalidException.class,
        () -> service.verify(null, "user-avatar", AvatarMeta.class));
  }

  @Test
  void verifiesTokensSignedWithPreviousSecretDuringKeyRotation() throws Exception {
    JwtUploadTokenService oldService = service(SECRET, NOW);
    String oldToken = oldService.issue(claims(), new AvatarMeta("user-1", 512, true));
    String oldKeyId = SignedJWT.parse(oldToken).getHeader().getKeyID();

    FileRouteProperties rotationProperties = properties(OTHER_SECRET);
    rotationProperties.setPreviousSigningSecrets(List.of(SECRET));
    JwtUploadTokenService rotated =
        new JwtUploadTokenService(
            rotationProperties, fixedClock(NOW.plus(Duration.ofMinutes(10))));

    UploadToken verified = rotated.verify(oldToken, "user-avatar", AvatarMeta.class);
    assertEquals(claims(), verified.claims());
    assertEquals(new AvatarMeta("user-1", 512, true), verified.metadata());

    String newToken = rotated.issue(claims(), null);
    String newKeyId = SignedJWT.parse(newToken).getHeader().getKeyID();
    assertNotEquals(oldKeyId, newKeyId);
    assertEquals(
        claims(), rotated.verify(newToken, "user-avatar", AvatarMeta.class).claims());

    JwtUploadTokenService retired = service(OTHER_SECRET, NOW.plus(Duration.ofMinutes(11)));
    assertThrows(
        UploadTokenInvalidException.class,
        () -> retired.verify(oldToken, "user-avatar", AvatarMeta.class));
  }

  @Test
  void rejectsInvalidPreviousSigningSecrets() {
    List<List<String>> invalidPreviousSecrets =
        List.of(
            List.of("too-short"),
            List.of(SECRET),
            List.of(OTHER_SECRET, OTHER_SECRET),
            List.of(" "));

    for (List<String> previous : invalidPreviousSecrets) {
      FileRouteProperties invalid = properties(SECRET);
      invalid.setPreviousSigningSecrets(previous);

      FileRouteConfigurationException exception =
          assertThrows(
              FileRouteConfigurationException.class,
              () -> new JwtUploadTokenService(invalid, fixedClock(NOW)),
              previous.toString());
      assertTrue(exception.getMessage().contains("previous-signing-secrets"));
    }
  }

  private static JwtUploadTokenService service(String secret, Instant now) {
    return new JwtUploadTokenService(properties(secret), fixedClock(now));
  }

  private static FileRouteProperties properties(String secret) {
    FileRouteProperties properties = new FileRouteProperties();
    properties.setSigningSecret(secret);
    properties.setCompletionTokenTtl(Duration.ofHours(1));
    return properties;
  }

  private static Clock fixedClock(Instant instant) {
    return Clock.fixed(instant, ZoneOffset.UTC);
  }

  private static UploadTokenClaims claims() {
    return new UploadTokenClaims(
        "user-avatar",
        "upload-1",
        "uploads/user-avatar/upload-1.png",
        128,
        "image/png",
        "avatar.png",
        "user-1");
  }

  public record AvatarMeta(String userId, int width, boolean active) {}

  public record BigMeta(String value) {}
}
