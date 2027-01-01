package io.github.saibende.fileroute.internal.token;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.saibende.fileroute.UploadMetadataTooLargeException;
import io.github.saibende.fileroute.UploadTokenExpiredException;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.UploadToken;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import io.github.saibende.fileroute.spi.UploadTokenService;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Default completion token service backed by an HS256-signed JWT.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API. Applications that need different token
 * semantics should register a custom {@link UploadTokenService} bean.
 */
public final class JwtUploadTokenService implements UploadTokenService {

  static final int MAX_METADATA_BYTES = 4096;
  static final int MIN_SECRET_BYTES = 32;

  private static final Logger log = LoggerFactory.getLogger(JwtUploadTokenService.class);

  private static final String ISSUER = "fileroute";
  private static final String CLAIM_ROUTE = "route";
  private static final String CLAIM_UPLOAD_ID = "uploadId";
  private static final String CLAIM_KEY = "key";
  private static final String CLAIM_SIZE = "size";
  private static final String CLAIM_TYPE = "type";
  private static final String CLAIM_NAME = "name";
  private static final String CLAIM_META = "meta";
  private static final int KEY_ID_BYTES = 8;

  private final byte[] secret;
  private final String keyId;
  private final Map<String, byte[]> verificationKeys;
  private final Duration completionTokenTtl;
  private final Clock clock;
  private final ObjectMapper objectMapper;

  /**
   * Creates the default token service from starter properties.
   *
   * @param properties starter configuration
   * @throws FileRouteConfigurationException when the signing secret or token TTL is invalid
   */
  public JwtUploadTokenService(FileRouteProperties properties) {
    this(properties, Clock.systemUTC(), JsonMapper.builder().build());
  }

  JwtUploadTokenService(FileRouteProperties properties, Clock clock) {
    this(properties, clock, JsonMapper.builder().build());
  }

  JwtUploadTokenService(FileRouteProperties properties, Clock clock, ObjectMapper objectMapper) {
    Objects.requireNonNull(properties, "properties");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");

    List<String> errors = new ArrayList<>();
    Duration ttl = properties.getCompletionTokenTtl();
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      errors.add("fileroute.completion-token-ttl must be greater than zero");
      this.completionTokenTtl = null;
    } else {
      this.completionTokenTtl = ttl;
    }

    byte[] resolvedSecret = resolveSecret(properties, errors);
    Map<String, byte[]> resolvedKeys = new LinkedHashMap<>();
    if (resolvedSecret != null) {
      resolvedKeys.put(deriveKeyId(resolvedSecret), resolvedSecret);
      List<String> previousSecrets = properties.getPreviousSigningSecrets();
      if (previousSecrets != null) {
        for (String previousSecret : previousSecrets) {
          if (previousSecret == null || previousSecret.isBlank()) {
            errors.add("fileroute.previous-signing-secrets must not contain blank values");
            continue;
          }
          byte[] previousBytes = previousSecret.getBytes(StandardCharsets.UTF_8);
          if (previousBytes.length < MIN_SECRET_BYTES) {
            errors.add(
                "fileroute.previous-signing-secrets entries must be at least "
                    + MIN_SECRET_BYTES
                    + " bytes");
            continue;
          }
          String previousKeyId = deriveKeyId(previousBytes);
          if (resolvedKeys.containsKey(previousKeyId)) {
            errors.add(
                "fileroute.previous-signing-secrets must not contain the active secret or"
                    + " duplicates");
            continue;
          }
          resolvedKeys.put(previousKeyId, previousBytes);
        }
      }
    }
    if (!errors.isEmpty()) {
      throw new FileRouteConfigurationException(errors);
    }
    this.secret = resolvedSecret;
    this.keyId = deriveKeyId(resolvedSecret);
    this.verificationKeys = Collections.unmodifiableMap(resolvedKeys);
  }

  @Override
  public String issue(UploadTokenClaims claims, Object metadata) {
    Objects.requireNonNull(claims, "claims");

    Instant issuedAt = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS);
    Instant expiresAt = issuedAt.plus(completionTokenTtl);

    JWTClaimsSet.Builder claimsBuilder =
        new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .claim(CLAIM_ROUTE, claims.route())
            .claim(CLAIM_UPLOAD_ID, claims.uploadId())
            .claim(CLAIM_KEY, claims.key())
            .claim(CLAIM_SIZE, claims.size())
            .claim(CLAIM_TYPE, claims.contentType())
            .claim(CLAIM_NAME, claims.originalFilename());
    if (claims.principalId() != null) {
      claimsBuilder.subject(claims.principalId());
    }

    Map<String, Object> metadataClaim = encodeMetadata(metadata);
    if (metadataClaim != null) {
      claimsBuilder.claim(CLAIM_META, metadataClaim);
    }

    JWSHeader header =
        new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).keyID(keyId).build();
    SignedJWT jwt = new SignedJWT(header, claimsBuilder.build());
    try {
      jwt.sign(new MACSigner(secret));
    } catch (JOSEException ex) {
      throw new IllegalStateException("Could not sign the completion token", ex);
    }
    return jwt.serialize();
  }

  @Override
  public UploadToken verify(String token, String expectedRoute, Type metadataType) {
    if (token == null || token.isBlank()) {
      throw new UploadTokenInvalidException("Completion token is missing");
    }
    if (expectedRoute == null || expectedRoute.isBlank()) {
      throw new IllegalArgumentException("expectedRoute must not be blank");
    }
    Objects.requireNonNull(metadataType, "metadataType");

    SignedJWT jwt = parse(token);
    JWSHeader header = jwt.getHeader();
    if (!JWSAlgorithm.HS256.equals(header.getAlgorithm())) {
      throw new UploadTokenInvalidException("Completion token uses an unsupported algorithm");
    }
    String tokenKeyId = header.getKeyID();
    byte[] verificationKey = tokenKeyId == null ? null : verificationKeys.get(tokenKeyId);
    if (verificationKey == null) {
      throw new UploadTokenInvalidException("Completion token was signed with an unknown key");
    }
    verifySignature(jwt, verificationKey);

    JWTClaimsSet claims = getClaims(jwt);
    if (!ISSUER.equals(claims.getIssuer())) {
      throw new UploadTokenInvalidException("Completion token has an invalid issuer");
    }

    Date expiresAt = claims.getExpirationTime();
    if (expiresAt == null) {
      throw new UploadTokenInvalidException("Completion token has no expiry");
    }
    if (!expiresAt.toInstant().isAfter(clock.instant())) {
      throw new UploadTokenExpiredException();
    }
    Date issuedAt = claims.getIssueTime();
    if (issuedAt == null || !expiresAt.toInstant().isAfter(issuedAt.toInstant())) {
      throw new UploadTokenInvalidException("Completion token has invalid timestamps");
    }

    String route = textClaim(claims, CLAIM_ROUTE);
    if (!expectedRoute.equals(route)) {
      throw new UploadTokenInvalidException("Completion token does not belong to this route");
    }

    String uploadId = textClaim(claims, CLAIM_UPLOAD_ID);
    String key = textClaim(claims, CLAIM_KEY);
    long size = sizeClaim(claims);
    String contentType = textClaim(claims, CLAIM_TYPE);
    String originalFilename = textClaim(claims, CLAIM_NAME);
    String principalId = claims.getSubject();
    if (principalId != null && principalId.isBlank()) {
      throw new UploadTokenInvalidException("Completion token has an invalid subject");
    }

    Object metadata = decodeMetadata(claims, metadataType);
    UploadTokenClaims tokenClaims =
        new UploadTokenClaims(
            route, uploadId, key, size, contentType, originalFilename, principalId);
    return new UploadToken(tokenClaims, metadata);
  }

  private static byte[] resolveSecret(FileRouteProperties properties, List<String> errors) {
    String configured = properties.getSigningSecret();
    if (configured == null || configured.isBlank()) {
      if (isLocalProvider(properties.getProvider())) {
        byte[] generated = new byte[MIN_SECRET_BYTES];
        new SecureRandom().nextBytes(generated);
        log.warn(
            "fileroute.signing-secret is not configured; generated an ephemeral local development"
                + " secret. Completion tokens will not survive an application restart.");
        return generated;
      }
      errors.add("fileroute.signing-secret is required when fileroute.provider is not local");
      return null;
    }

    byte[] secret = configured.getBytes(StandardCharsets.UTF_8);
    if (secret.length < MIN_SECRET_BYTES) {
      errors.add("fileroute.signing-secret must be at least " + MIN_SECRET_BYTES + " bytes");
      return null;
    }
    return secret;
  }

  private static boolean isLocalProvider(String provider) {
    return provider != null && provider.equalsIgnoreCase("local");
  }

  private static String deriveKeyId(byte[] secret) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret);
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(Arrays.copyOf(digest, KEY_ID_BYTES));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is not available", ex);
    }
  }

  private Map<String, Object> encodeMetadata(Object metadata) {
    if (metadata == null) {
      return null;
    }

    byte[] json;
    try {
      json = objectMapper.writeValueAsBytes(metadata);
    } catch (JacksonException | IllegalArgumentException ex) {
      throw new IllegalStateException("Upload metadata could not be serialized", ex);
    }
    if (json.length > MAX_METADATA_BYTES) {
      throw new UploadMetadataTooLargeException(MAX_METADATA_BYTES);
    }

    try {
      Map<String, Object> values =
          objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
      if (values == null) {
        throw new IllegalStateException("Upload metadata must serialize to a JSON object");
      }
      return values;
    } catch (JacksonException ex) {
      throw new IllegalStateException("Upload metadata must serialize to a JSON object", ex);
    }
  }

  private Object decodeMetadata(JWTClaimsSet claims, Type metadataType) {
    Object metadataClaim = claims.getClaim(CLAIM_META);
    if (metadataClaim == null
        || Void.class.equals(metadataType)
        || void.class.equals(metadataType)) {
      return null;
    }
    if (!(metadataClaim instanceof Map<?, ?>)) {
      throw new UploadTokenInvalidException("Completion token metadata is invalid");
    }

    try {
      byte[] json = objectMapper.writeValueAsBytes(metadataClaim);
      JavaType javaType = objectMapper.constructType(metadataType);
      return objectMapper.readValue(json, javaType);
    } catch (JacksonException | IllegalArgumentException ex) {
      throw new UploadTokenInvalidException(
          "Completion token metadata could not be read for this route", ex);
    }
  }

  private static SignedJWT parse(String token) {
    try {
      return SignedJWT.parse(token);
    } catch (ParseException ex) {
      throw new UploadTokenInvalidException("Completion token is malformed", ex);
    }
  }

  private void verifySignature(SignedJWT jwt, byte[] verificationKey) {
    try {
      if (!jwt.verify(new MACVerifier(verificationKey))) {
        throw new UploadTokenInvalidException("Completion token signature is invalid");
      }
    } catch (JOSEException ex) {
      throw new UploadTokenInvalidException("Completion token signature is invalid", ex);
    }
  }

  private static JWTClaimsSet getClaims(SignedJWT jwt) {
    try {
      return jwt.getJWTClaimsSet();
    } catch (ParseException ex) {
      throw new UploadTokenInvalidException("Completion token claims are malformed", ex);
    }
  }

  private static String textClaim(JWTClaimsSet claims, String name) {
    Object value = claims.getClaim(name);
    if (!(value instanceof String text) || text.isBlank()) {
      throw new UploadTokenInvalidException("Completion token is missing the '" + name + "' claim");
    }
    return text;
  }

  private static long sizeClaim(JWTClaimsSet claims) {
    Object value = claims.getClaim(CLAIM_SIZE);
    if (!(value instanceof Number number) || number.longValue() <= 0) {
      throw new UploadTokenInvalidException(
          "Completion token is missing the '" + CLAIM_SIZE + "' claim");
    }
    return number.longValue();
  }
}
