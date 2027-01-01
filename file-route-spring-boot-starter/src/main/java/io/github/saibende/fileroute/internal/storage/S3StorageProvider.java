package io.github.saibende.fileroute.internal.storage;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.util.UriUtils;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * S3-compatible storage provider for AWS S3, Cloudflare R2, and MinIO.
 *
 * <p>Uploads are presigned directly against the configured bucket using a single {@code PUT} by
 * default, or an opt-in presigned {@code POST} policy with an exact {@code content-length-range}.
 * The provider also issues presigned {@code GET} download URLs and reads short object prefixes for
 * magic-byte validation. It applies the configured key prefix to every object operation while
 * keeping the provider-neutral storage key unprefixed. Optional public URLs use the configured base
 * URL and the full prefixed object key. Signing secrets, tokens, presigned URLs, POST fields, and
 * credentials are never logged.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API.
 */
public final class S3StorageProvider implements StorageProvider {

  private static final Logger log = LoggerFactory.getLogger(S3StorageProvider.class);
  private static final DateTimeFormatter AMZ_DATE =
      DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
  private static final DateTimeFormatter DATE_STAMP =
      DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
  private static final String ALGORITHM = "AWS4-HMAC-SHA256";
  private static final Duration MAX_DOWNLOAD_TTL = Duration.ofDays(7);

  private final S3Client s3Client;
  private final S3Presigner s3Presigner;
  private final AwsCredentialsProvider credentialsProvider;
  private final String bucket;
  private final String region;
  private final String endpoint;
  private final boolean pathStyleAccess;
  private final String prefix;
  private final String publicBaseUrl;
  private final Duration uploadUrlTtl;
  private final boolean presignedPost;
  private final Clock clock;

  /**
   * Creates an S3-compatible provider from clients and starter properties.
   *
   * @param s3Client client used for HEAD verification, deletion, and prefix reads
   * @param s3Presigner presigner used to create direct upload and download targets
   * @param properties starter configuration
   * @throws FileRouteConfigurationException when required S3 settings or TTLs are invalid
   */
  public S3StorageProvider(
      S3Client s3Client, S3Presigner s3Presigner, FileRouteProperties properties) {
    this(s3Client, s3Presigner, DefaultCredentialsProvider.create(), properties, Clock.systemUTC());
  }

  /**
   * Creates an S3-compatible provider with credentials used for presigned POST policy signing.
   *
   * @param s3Client client used for HEAD verification, deletion, and prefix reads
   * @param s3Presigner presigner used to create direct upload and download targets
   * @param credentialsProvider credentials resolved when creating presigned POST targets
   * @param properties starter configuration
   * @throws FileRouteConfigurationException when required S3 settings or TTLs are invalid
   */
  public S3StorageProvider(
      S3Client s3Client,
      S3Presigner s3Presigner,
      AwsCredentialsProvider credentialsProvider,
      FileRouteProperties properties) {
    this(s3Client, s3Presigner, credentialsProvider, properties, Clock.systemUTC());
  }

  S3StorageProvider(
      S3Client s3Client, S3Presigner s3Presigner, FileRouteProperties properties, Clock clock) {
    this(s3Client, s3Presigner, DefaultCredentialsProvider.create(), properties, clock);
  }

  S3StorageProvider(
      S3Client s3Client,
      S3Presigner s3Presigner,
      AwsCredentialsProvider credentialsProvider,
      FileRouteProperties properties,
      Clock clock) {
    this.s3Client = Objects.requireNonNull(s3Client, "s3Client");
    this.s3Presigner = Objects.requireNonNull(s3Presigner, "s3Presigner");
    this.credentialsProvider = Objects.requireNonNull(credentialsProvider, "credentialsProvider");
    Objects.requireNonNull(properties, "properties");
    this.clock = Objects.requireNonNull(clock, "clock");

    FileRouteProperties.S3 s3 = properties.getS3();
    if (s3 == null) {
      throw configurationError(
          "fileroute.s3 settings must be configured when fileroute.provider is s3");
    }
    if (isBlank(s3.getBucket())) {
      throw configurationError("fileroute.s3.bucket is required when fileroute.provider is s3");
    }
    if (isBlank(s3.getRegion())) {
      throw configurationError("fileroute.s3.region is required when fileroute.provider is s3");
    }
    Duration ttl = properties.getUploadUrlTtl();
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      throw configurationError("fileroute.upload-url-ttl must be greater than zero");
    }

    this.bucket = s3.getBucket().trim();
    this.region = s3.getRegion().trim();
    this.endpoint = isBlank(s3.getEndpoint()) ? null : trimTrailingSlashes(s3.getEndpoint().trim());
    this.pathStyleAccess = s3.isPathStyleAccess();
    this.uploadUrlTtl = ttl;
    this.presignedPost = s3.isPresignedPost();
    this.prefix = normalizePrefix(s3.getPrefix());
    this.publicBaseUrl = normalizePublicBaseUrl(s3.getPublicBaseUrl());

    log.info(
        "S3-compatible file storage is active [bucket={}, region={}, endpointConfigured={},"
            + " pathStyleAccess={}, prefixConfigured={}, publicUrlConfigured={},"
            + " presignedPost={}]",
        bucket,
        s3.getRegion().trim(),
        !isBlank(s3.getEndpoint()),
        s3.isPathStyleAccess(),
        !prefix.isEmpty(),
        publicBaseUrl != null,
        presignedPost);
  }

  @Override
  public PresignedUpload presign(PresignRequest request) {
    Objects.requireNonNull(request, "request");
    String safeKey = StorageKeys.requireKey(request.key());
    if (presignedPost) {
      return presignPost(request, safeKey);
    }
    String objectKey = objectKey(safeKey);
    try {
      PutObjectRequest putObjectRequest =
          PutObjectRequest.builder()
              .bucket(bucket)
              .key(objectKey)
              .contentType(request.contentType())
              .build();
      PutObjectPresignRequest presignRequest =
          PutObjectPresignRequest.builder()
              .signatureDuration(uploadUrlTtl)
              .putObjectRequest(putObjectRequest)
              .build();
      PresignedPutObjectRequest presigned = s3Presigner.presignPutObject(presignRequest);
      if (presigned == null) {
        throw new StorageException("The upload target could not be created");
      }
      URI url = URI.create(presigned.url().toString());
      SdkHttpRequest httpRequest = presigned.httpRequest();
      if (httpRequest == null || httpRequest.method() == null) {
        throw new StorageException("The upload target could not be created");
      }
      Map<String, String> headers = requiredHeaders(presigned, request.contentType());
      return new PresignedUpload(
          url, httpRequest.method().name(), headers, clock.instant().plus(uploadUrlTtl));
    } catch (StorageException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new StorageException("The upload target could not be created", ex);
    }
  }

  private PresignedUpload presignPost(PresignRequest request, String safeKey) {
    try {
      Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
      Instant expiresAt = now.plus(uploadUrlTtl).truncatedTo(ChronoUnit.SECONDS);
      AwsCredentials credentials = credentialsProvider.resolveCredentials();
      if (credentials == null
          || isBlank(credentials.accessKeyId())
          || isBlank(credentials.secretAccessKey())) {
        throw new StorageException("The upload target could not be created");
      }
      String accessKeyId = credentials.accessKeyId();
      String secretAccessKey = credentials.secretAccessKey();
      String sessionToken =
          credentials instanceof AwsSessionCredentials session && !isBlank(session.sessionToken())
              ? session.sessionToken()
              : null;

      String amzDate = AMZ_DATE.format(now);
      String dateStamp = DATE_STAMP.format(now);
      String scope = dateStamp + "/" + region + "/s3/aws4_request";
      String credential = accessKeyId + "/" + scope;
      String objectKey = objectKey(safeKey);

      Map<String, String> fields = new LinkedHashMap<>();
      fields.put("key", objectKey);
      fields.put("Content-Type", request.contentType());
      fields.put("x-amz-algorithm", ALGORITHM);
      fields.put("x-amz-credential", credential);
      fields.put("x-amz-date", amzDate);
      if (sessionToken != null) {
        fields.put("x-amz-security-token", sessionToken);
      }
      String policy =
          buildPostPolicy(
              objectKey,
              request.contentType(),
              request.size(),
              expiresAt,
              credential,
              amzDate,
              sessionToken);
      fields.put("policy", policy);
      fields.put(
          "x-amz-signature",
          signPostPolicy(policy, secretAccessKey, dateStamp, region, scope, amzDate));
      return new PresignedUpload(postEndpoint(), "POST", Map.of(), expiresAt, fields);
    } catch (StorageException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new StorageException("The upload target could not be created", ex);
    }
  }

  private String buildPostPolicy(
      String objectKey,
      String contentType,
      long size,
      Instant expiresAt,
      String credential,
      String amzDate,
      String sessionToken) {
    List<String> conditions = new ArrayList<>();
    conditions.add("{\"bucket\":" + jsonString(bucket) + "}");
    conditions.add("{\"key\":" + jsonString(objectKey) + "}");
    conditions.add("{\"Content-Type\":" + jsonString(contentType) + "}");
    // Completion verifies the exact declared size, so enforce the same bounds at the bucket.
    conditions.add("[\"content-length-range\"," + size + "," + size + "]");
    conditions.add("{\"x-amz-algorithm\":" + jsonString(ALGORITHM) + "}");
    conditions.add("{\"x-amz-credential\":" + jsonString(credential) + "}");
    conditions.add("{\"x-amz-date\":" + jsonString(amzDate) + "}");
    if (sessionToken != null) {
      conditions.add("{\"x-amz-security-token\":" + jsonString(sessionToken) + "}");
    }
    String policy =
        "{\"expiration\":"
            + jsonString(DateTimeFormatter.ISO_INSTANT.format(expiresAt))
            + ",\"conditions\":["
            + String.join(",", conditions)
            + "]}";
    return Base64.getEncoder().encodeToString(policy.getBytes(StandardCharsets.UTF_8));
  }

  private static String signPostPolicy(
      String policy,
      String secretAccessKey,
      String dateStamp,
      String region,
      String scope,
      String amzDate) {
    String stringToSign =
        ALGORITHM + "\n" + amzDate + "\n" + scope + "\n" + HexFormat.of().formatHex(sha256(policy));
    byte[] dateKey =
        hmacSha256(("AWS4" + secretAccessKey).getBytes(StandardCharsets.UTF_8), dateStamp);
    byte[] regionKey = hmacSha256(dateKey, region);
    byte[] serviceKey = hmacSha256(regionKey, "s3");
    byte[] signingKey = hmacSha256(serviceKey, "aws4_request");
    return HexFormat.of().formatHex(hmacSha256(signingKey, stringToSign));
  }

  private URI postEndpoint() {
    if (endpoint != null) {
      URI base = URI.create(endpoint);
      if (pathStyleAccess) {
        return URI.create(endpoint + "/" + bucket + "/");
      }
      return virtualHostEndpoint(base);
    }
    if (pathStyleAccess) {
      return URI.create("https://s3." + region + ".amazonaws.com/" + bucket + "/");
    }
    return URI.create("https://" + bucket + ".s3." + region + ".amazonaws.com/");
  }

  private URI virtualHostEndpoint(URI base) {
    String host = bucket + "." + base.getHost();
    StringBuilder url = new StringBuilder();
    url.append(base.getScheme()).append("://").append(host);
    if (base.getPort() != -1) {
      url.append(':').append(base.getPort());
    }
    String path = base.getRawPath();
    if (path != null && !path.isEmpty() && !"/".equals(path)) {
      url.append(trimTrailingSlashes(path));
    }
    url.append('/');
    return URI.create(url.toString());
  }

  private static String trimTrailingSlashes(String value) {
    String result = value;
    while (result.endsWith("/")) {
      result = result.substring(0, result.length() - 1);
    }
    return result;
  }

  private static String jsonString(String value) {
    StringBuilder escaped = new StringBuilder(value.length() + 2);
    escaped.append('"');
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      switch (character) {
        case '"' -> escaped.append("\\\"");
        case '\\' -> escaped.append("\\\\");
        case '\b' -> escaped.append("\\b");
        case '\f' -> escaped.append("\\f");
        case '\n' -> escaped.append("\\n");
        case '\r' -> escaped.append("\\r");
        case '\t' -> escaped.append("\\t");
        default -> {
          if (character < 0x20) {
            escaped.append(String.format("\\u%04x", (int) character));
          } else {
            escaped.append(character);
          }
        }
      }
    }
    return escaped.append('"').toString();
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is not available", ex);
    }
  }

  private static byte[] hmacSha256(byte[] key, String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    } catch (Exception ex) {
      throw new IllegalStateException("HmacSHA256 is not available", ex);
    }
  }

  @Override
  public PresignedDownload presignDownload(String key, Duration ttl) {
    String safeKey = StorageKeys.requireKey(key);
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      throw new IllegalArgumentException("ttl must be greater than zero");
    }
    if (ttl.compareTo(MAX_DOWNLOAD_TTL) > 0) {
      throw new IllegalArgumentException("ttl must not exceed 7 days");
    }
    try {
      GetObjectRequest getObjectRequest =
          GetObjectRequest.builder().bucket(bucket).key(objectKey(safeKey)).build();
      GetObjectPresignRequest presignRequest =
          GetObjectPresignRequest.builder()
              .signatureDuration(ttl)
              .getObjectRequest(getObjectRequest)
              .build();
      PresignedGetObjectRequest presigned = s3Presigner.presignGetObject(presignRequest);
      if (presigned == null || presigned.url() == null) {
        throw new StorageException("The download target could not be created");
      }
      return new PresignedDownload(
          URI.create(presigned.url().toString()), clock.instant().plus(ttl));
    } catch (StorageException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new StorageException("The download target could not be created", ex);
    }
  }

  @Override
  public Optional<StorageObject> stat(String key) {
    String safeKey = StorageKeys.requireKey(key);
    HeadObjectResponse response;
    try {
      response =
          s3Client.headObject(
              HeadObjectRequest.builder().bucket(bucket).key(objectKey(safeKey)).build());
    } catch (NoSuchKeyException ex) {
      return Optional.empty();
    } catch (S3Exception ex) {
      if (ex.statusCode() == 404) {
        return Optional.empty();
      }
      throw new StorageException("Stored object metadata could not be read", ex);
    } catch (RuntimeException ex) {
      throw new StorageException("Stored object metadata could not be read", ex);
    }
    if (response == null) {
      throw new StorageException("Stored object metadata could not be read");
    }
    long size = response.contentLength() == null ? 0L : response.contentLength();
    String contentType = response.contentType();
    if (contentType == null || contentType.isBlank()) {
      contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }
    return Optional.of(
        new StorageObject(safeKey, size, contentType, response.eTag(), publicUrl(safeKey)));
  }

  @Override
  public void delete(String key) {
    String safeKey = StorageKeys.requireKey(key);
    try {
      s3Client.deleteObject(
          DeleteObjectRequest.builder().bucket(bucket).key(objectKey(safeKey)).build());
    } catch (RuntimeException ex) {
      throw new StorageException("Stored object could not be deleted", ex);
    }
  }

  @Override
  public Optional<byte[]> readPrefix(String key, int maxBytes) {
    if (maxBytes <= 0) {
      throw new IllegalArgumentException("maxBytes must be greater than zero");
    }
    String safeKey = StorageKeys.requireKey(key);
    try {
      GetObjectRequest request =
          GetObjectRequest.builder()
              .bucket(bucket)
              .key(objectKey(safeKey))
              .range("bytes=0-" + (maxBytes - 1))
              .build();
      ResponseBytes<GetObjectResponse> response = s3Client.getObjectAsBytes(request);
      if (response == null) {
        throw new StorageException("Stored object could not be read");
      }
      byte[] bytes = response.asByteArray();
      if (bytes.length > maxBytes) {
        bytes = Arrays.copyOf(bytes, maxBytes);
      }
      return Optional.of(bytes);
    } catch (StorageException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new StorageException("Stored object could not be read", ex);
    }
  }

  private String objectKey(String safeKey) {
    return prefix + safeKey;
  }

  private String publicUrl(String safeKey) {
    if (publicBaseUrl == null) {
      return null;
    }
    return publicBaseUrl + "/" + UriUtils.encodePath(objectKey(safeKey), StandardCharsets.UTF_8);
  }

  private static Map<String, String> requiredHeaders(
      PresignedPutObjectRequest presigned, String contentType) {
    Map<String, String> headers = new LinkedHashMap<>();
    Map<String, List<String>> signedHeaders = presigned.signedHeaders();
    if (signedHeaders != null) {
      for (Map.Entry<String, List<String>> entry : signedHeaders.entrySet()) {
        String name = entry.getKey();
        if (name == null || isExcludedUploadHeader(name)) {
          continue;
        }
        List<String> values = entry.getValue();
        if (values == null || values.isEmpty()) {
          continue;
        }
        String headerName =
            name.equalsIgnoreCase(HttpHeaders.CONTENT_TYPE) ? HttpHeaders.CONTENT_TYPE : name;
        headers.put(headerName, String.join(",", values));
      }
    }
    headers.putIfAbsent(HttpHeaders.CONTENT_TYPE, contentType);
    return headers;
  }

  private static boolean isExcludedUploadHeader(String name) {
    // Browsers set Host and Content-Length automatically and forbid JavaScript from setting them.
    return name.equalsIgnoreCase(HttpHeaders.HOST)
        || name.equalsIgnoreCase(HttpHeaders.CONTENT_LENGTH);
  }

  private static String normalizePrefix(String prefix) {
    if (prefix == null || prefix.isEmpty()) {
      return "";
    }
    if (isInvalidPrefix(prefix)) {
      throw configurationError("fileroute.s3.prefix must be a relative object key prefix");
    }
    int end = prefix.length();
    while (end > 0 && prefix.charAt(end - 1) == '/') {
      end--;
    }
    if (end == 0) {
      throw configurationError("fileroute.s3.prefix must be a relative object key prefix");
    }
    return prefix.substring(0, end) + "/";
  }

  private static boolean isInvalidPrefix(String prefix) {
    if (prefix.isBlank()
        || prefix.startsWith("/")
        || prefix.contains("//")
        || prefix.contains("\\")
        || prefix.contains("?")
        || prefix.contains("#")) {
      return true;
    }
    for (String segment : prefix.split("/", -1)) {
      if (segment.equals(".") || segment.equals("..")) {
        return true;
      }
    }
    return false;
  }

  private static String normalizePublicBaseUrl(String publicBaseUrl) {
    if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
      return null;
    }
    if (!publicBaseUrl.equals(publicBaseUrl.trim())) {
      throw configurationError(
          "fileroute.s3.public-base-url must be an http or https URL without credentials, a query,"
              + " or a fragment");
    }
    URI uri;
    try {
      uri = URI.create(publicBaseUrl);
    } catch (IllegalArgumentException ex) {
      throw configurationError(
          "fileroute.s3.public-base-url must be an http or https URL without credentials, a query,"
              + " or a fragment");
    }
    String scheme = uri.getScheme();
    boolean httpScheme =
        scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
    String host = uri.getHost();
    if (!uri.isAbsolute()
        || !httpScheme
        || host == null
        || host.isBlank()
        || uri.getRawUserInfo() != null
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      throw configurationError(
          "fileroute.s3.public-base-url must be an http or https URL without credentials, a query,"
              + " or a fragment");
    }
    String value = publicBaseUrl;
    while (value.endsWith("/")) {
      value = value.substring(0, value.length() - 1);
    }
    return value;
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  private static FileRouteConfigurationException configurationError(String error) {
    return new FileRouteConfigurationException(List.of(error));
  }
}
