package io.github.saibende.fileroute.internal.storage;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.util.UriUtils;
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
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * S3-compatible storage provider for AWS S3, Cloudflare R2, and MinIO.
 *
 * <p>Uploads are presigned directly against the configured bucket using a single {@code PUT}. The
 * provider applies the configured key prefix to every object operation while keeping the
 * provider-neutral storage key unprefixed. Optional public URLs use the configured base URL and the
 * full prefixed object key. Signing secrets, tokens, presigned URLs, and credentials are never
 * logged.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API.
 */
public final class S3StorageProvider implements StorageProvider {

  private static final Logger log = LoggerFactory.getLogger(S3StorageProvider.class);

  private final S3Client s3Client;
  private final S3Presigner s3Presigner;
  private final String bucket;
  private final String prefix;
  private final String publicBaseUrl;
  private final Duration uploadUrlTtl;
  private final Clock clock;

  /**
   * Creates an S3-compatible provider from clients and starter properties.
   *
   * @param s3Client client used for HEAD verification and deletion
   * @param s3Presigner presigner used to create direct upload URLs
   * @param properties starter configuration
   * @throws FileRouteConfigurationException when required S3 settings or TTLs are invalid
   */
  public S3StorageProvider(
      S3Client s3Client, S3Presigner s3Presigner, FileRouteProperties properties) {
    this(s3Client, s3Presigner, properties, Clock.systemUTC());
  }

  S3StorageProvider(
      S3Client s3Client, S3Presigner s3Presigner, FileRouteProperties properties, Clock clock) {
    this.s3Client = Objects.requireNonNull(s3Client, "s3Client");
    this.s3Presigner = Objects.requireNonNull(s3Presigner, "s3Presigner");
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
    this.uploadUrlTtl = ttl;
    this.prefix = normalizePrefix(s3.getPrefix());
    this.publicBaseUrl = normalizePublicBaseUrl(s3.getPublicBaseUrl());

    log.info(
        "S3-compatible file storage is active [bucket={}, region={}, endpointConfigured={},"
            + " pathStyleAccess={}, prefixConfigured={}, publicUrlConfigured={}]",
        bucket,
        s3.getRegion().trim(),
        !isBlank(s3.getEndpoint()),
        s3.isPathStyleAccess(),
        !prefix.isEmpty(),
        publicBaseUrl != null);
  }

  @Override
  public PresignedUpload presign(PresignRequest request) {
    Objects.requireNonNull(request, "request");
    String safeKey = StorageKeys.requireKey(request.key());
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
