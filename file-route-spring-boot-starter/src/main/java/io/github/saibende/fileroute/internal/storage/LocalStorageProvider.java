package io.github.saibende.fileroute.internal.storage;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.util.UriUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Local filesystem storage provider for development and tests.
 *
 * <p>Objects are streamed to hidden temporary files, size-checked while writing, and moved into
 * place atomically. Object keys are validated segment by segment and resolved beneath a fixed root;
 * path traversal, reserved hidden directories, backslashes, symbolic links, and other links that
 * escape the root are rejected.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API. Local storage is development-only and
 * does not provide direct-to-storage uploads.
 */
public final class LocalStorageProvider implements StorageProvider {

  private static final Logger log = LoggerFactory.getLogger(LocalStorageProvider.class);

  private static final String METADATA_DIRECTORY = ".fileroute-meta";
  private static final String TEMP_DIRECTORY = ".fileroute-tmp";
  private static final Pattern PATH_SEGMENT_PATTERN =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._~-]*");
  private static final int BUFFER_SIZE = 8192;
  private static final int MIN_SECRET_BYTES = 32;
  private static final Duration MAX_DOWNLOAD_TTL = Duration.ofDays(7);
  private static final String DOWNLOAD_PATH = "/local/download/";
  private static final String DOWNLOAD_KEY_CONTEXT = "fileroute-local-download-key-v1";
  private static final String DOWNLOAD_SIGNATURE_CONTEXT = "fileroute-local-download-v1";

  private final Path root;
  private final Path metadataRoot;
  private final Path tempRoot;
  private final String basePath;
  private final String publicBaseUrl;
  private final Duration uploadUrlTtl;
  private final byte[] downloadKey;
  private final Clock clock;
  private final ObjectMapper objectMapper;
  private final Set<Path> activeTempFiles = ConcurrentHashMap.newKeySet();

  /**
   * Creates a local provider from starter properties.
   *
   * @param properties starter configuration
   * @throws FileRouteConfigurationException when the local root, base path, public URL, or upload
   *     TTL is invalid
   */
  public LocalStorageProvider(FileRouteProperties properties) {
    this(properties, Clock.systemUTC());
  }

  LocalStorageProvider(FileRouteProperties properties, Clock clock) {
    Objects.requireNonNull(properties, "properties");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.objectMapper = JsonMapper.builder().build();

    FileRouteProperties.Local local = properties.getLocal();
    if (local == null || local.getRoot() == null) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.local.root must be configured when the local provider is active"));
    }

    this.basePath = normalizeBasePath(properties.getBasePath());
    this.publicBaseUrl = normalizePublicBaseUrl(local.getPublicBaseUrl());
    this.downloadKey = resolveDownloadKey(properties);

    Duration ttl = properties.getUploadUrlTtl();
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.upload-url-ttl must be greater than zero"));
    }
    this.uploadUrlTtl = ttl;

    Path configuredRoot = local.getRoot().toAbsolutePath().normalize();
    if (containsSourceDirectory(configuredRoot)) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.local.root must be outside any src directory"));
    }

    try {
      if (Files.isSymbolicLink(configuredRoot)) {
        throw new FileRouteConfigurationException(
            List.of("fileroute.local.root must not be a symbolic link"));
      }
      if (Files.exists(configuredRoot, LinkOption.NOFOLLOW_LINKS)
          && !Files.isDirectory(configuredRoot, LinkOption.NOFOLLOW_LINKS)) {
        throw new FileRouteConfigurationException(
            List.of("fileroute.local.root must be a directory"));
      }
      Files.createDirectories(configuredRoot);
      this.root = configuredRoot.toRealPath();
      this.metadataRoot = root.resolve(METADATA_DIRECTORY);
      this.tempRoot = root.resolve(TEMP_DIRECTORY);
      ensureDirectory(metadataRoot);
      ensureDirectory(tempRoot);
    } catch (IOException ex) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.local.root could not be created: " + ex.getMessage()));
    }

    log.warn(
        "Local file storage is active [root={}]. Local storage is for development only; use an"
            + " S3-compatible provider in production.",
        root);
  }

  @Override
  public PresignedUpload presign(PresignRequest request) {
    Objects.requireNonNull(request, "request");
    StorageKeys.requireKey(request.key());
    String route = requirePathSegment(request.route(), "route");
    String uploadId = requirePathSegment(request.uploadId(), "uploadId");

    URI url = URI.create(basePath + "/local/" + route + "/" + uploadId);
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put(HttpHeaders.CONTENT_TYPE, request.contentType());
    headers.put(HttpHeaders.AUTHORIZATION, "Bearer " + request.completionToken());
    return new PresignedUpload(url, "PUT", headers, Instant.now(clock).plus(uploadUrlTtl));
  }

  @Override
  public PresignedDownload presignDownload(String key, Duration ttl) {
    String safeKey = StorageKeys.requireKey(key);
    validateDownloadTtl(ttl);
    Instant expiresAt = Instant.ofEpochSecond(clock.instant().plus(ttl).getEpochSecond());
    long expiresEpochSeconds = expiresAt.getEpochSecond();
    String signature = signDownload(safeKey, expiresEpochSeconds);
    String uri =
        basePath
            + DOWNLOAD_PATH
            + UriUtils.encodePath(safeKey, StandardCharsets.UTF_8)
            + "?expires="
            + expiresEpochSeconds
            + "&signature="
            + signature;
    return new PresignedDownload(URI.create(uri), expiresAt);
  }

  String verifyDownload(String key, String expires, String signature) {
    if (key == null
        || expires == null
        || expires.isBlank()
        || signature == null
        || signature.isBlank()) {
      throw new LocalDownloadInvalidException();
    }
    long expiresEpochSeconds;
    try {
      expiresEpochSeconds = Long.parseLong(expires);
    } catch (NumberFormatException ex) {
      throw new LocalDownloadInvalidException();
    }
    byte[] providedSignature;
    try {
      providedSignature = Base64.getUrlDecoder().decode(signature);
    } catch (IllegalArgumentException ex) {
      throw new LocalDownloadInvalidException();
    }
    byte[] expectedSignature =
        hmacSha256(downloadKey, downloadSignaturePayload(key, expiresEpochSeconds));
    if (!MessageDigest.isEqual(expectedSignature, providedSignature)) {
      throw new LocalDownloadInvalidException();
    }
    if (!Instant.ofEpochSecond(expiresEpochSeconds).isAfter(clock.instant())) {
      throw new LocalDownloadExpiredException();
    }
    try {
      return StorageKeys.requireKey(key);
    } catch (IllegalArgumentException ex) {
      throw new LocalDownloadInvalidException();
    }
  }

  private static byte[] resolveDownloadKey(FileRouteProperties properties) {
    String configured = properties.getSigningSecret();
    byte[] secret;
    if (configured == null || configured.isBlank()) {
      secret = new byte[MIN_SECRET_BYTES];
      new SecureRandom().nextBytes(secret);
    } else {
      secret = configured.getBytes(StandardCharsets.UTF_8);
      if (secret.length < MIN_SECRET_BYTES) {
        throw new FileRouteConfigurationException(
            List.of("fileroute.signing-secret must be at least " + MIN_SECRET_BYTES + " bytes"));
      }
    }
    return hmacSha256(secret, DOWNLOAD_KEY_CONTEXT);
  }

  private String signDownload(String safeKey, long expiresEpochSeconds) {
    byte[] signature =
        hmacSha256(downloadKey, downloadSignaturePayload(safeKey, expiresEpochSeconds));
    return Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
  }

  private static String downloadSignaturePayload(String safeKey, long expiresEpochSeconds) {
    return DOWNLOAD_SIGNATURE_CONTEXT + "\n" + safeKey + "\n" + expiresEpochSeconds;
  }

  private static void validateDownloadTtl(Duration ttl) {
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      throw new IllegalArgumentException("ttl must be greater than zero");
    }
    if (ttl.compareTo(MAX_DOWNLOAD_TTL) > 0) {
      throw new IllegalArgumentException("ttl must not exceed 7 days");
    }
  }

  private static byte[] hmacSha256(byte[] key, String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("HmacSHA256 is not available", ex);
    }
  }

  @Override
  public Optional<StorageObject> stat(String key) {
    String safeKey = StorageKeys.requireKey(key);
    Path object = resolveObject(safeKey);
    if (!Files.exists(object, LinkOption.NOFOLLOW_LINKS)) {
      return Optional.empty();
    }
    if (!Files.isRegularFile(object, LinkOption.NOFOLLOW_LINKS)) {
      throw new StorageException("Stored object is not a regular file");
    }

    try {
      long size = Files.size(object);
      LocalObjectMetadata metadata = readMetadata(safeKey);
      String contentType =
          metadata == null || metadata.contentType() == null
              ? probeContentType(object)
              : metadata.contentType();
      String etag =
          metadata == null || metadata.etag() == null ? computeEtag(object) : metadata.etag();
      return Optional.of(new StorageObject(safeKey, size, contentType, etag, publicUrl(safeKey)));
    } catch (IOException ex) {
      throw new StorageException("Stored object could not be read", ex);
    }
  }

  @Override
  public void delete(String key) {
    String safeKey = StorageKeys.requireKey(key);
    Path object = resolveObject(safeKey);

    try {
      if (Files.exists(object, LinkOption.NOFOLLOW_LINKS)
          && !Files.isRegularFile(object, LinkOption.NOFOLLOW_LINKS)) {
        throw new StorageException("Stored object is not a regular file");
      }
      Files.deleteIfExists(object);
      Files.deleteIfExists(resolveMetadata(safeKey));
    } catch (IOException ex) {
      throw new StorageException("Stored object could not be deleted", ex);
    }
  }

  @Override
  public Optional<byte[]> readPrefix(String key, int maxBytes) {
    if (maxBytes <= 0) {
      throw new IllegalArgumentException("maxBytes must be greater than zero");
    }
    String safeKey = StorageKeys.requireKey(key);
    Path object = resolveObject(safeKey);
    if (!Files.isRegularFile(object, LinkOption.NOFOLLOW_LINKS)) {
      throw new StorageException("Stored object could not be read");
    }
    try (InputStream input = Files.newInputStream(object)) {
      return Optional.of(input.readNBytes(maxBytes));
    } catch (IOException ex) {
      throw new StorageException("Stored object could not be read", ex);
    }
  }

  /**
   * Streams an uploaded object to local storage.
   *
   * <p>The body must contain exactly {@code expectedSize} bytes. The object is written to a hidden
   * temporary file, size-checked while writing, and moved into its final location only after the
   * full body and its metadata are ready.
   *
   * @param key storage object key
   * @param contentType verified content type
   * @param expectedSize exact expected size in bytes
   * @param originalFilename original filename captured during presign
   * @param body request body
   * @throws LocalUploadTooLargeException when the body exceeds the expected size
   * @throws LocalUploadSizeMismatchException when the body is shorter than the expected size
   * @throws StorageException when the object cannot be written
   */
  public void store(
      String key,
      String contentType,
      long expectedSize,
      String originalFilename,
      InputStream body) {
    String safeKey = StorageKeys.requireKey(key);
    requireText(contentType, "contentType");
    if (expectedSize <= 0) {
      throw new IllegalArgumentException("expectedSize must be greater than zero");
    }
    Objects.requireNonNull(body, "body");

    Path target = resolveObject(safeKey);
    Path temporary = null;
    try {
      ensureDirectory(tempRoot);
      temporary = Files.createTempFile(tempRoot, "upload-", ".part");
      activeTempFiles.add(temporary);
      String etag;
      try (OutputStream output =
          new BufferedOutputStream(
              Files.newOutputStream(
                  temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING))) {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0;
        int read;
        while ((read = body.read(buffer)) != -1) {
          total += read;
          if (total > expectedSize) {
            throw new LocalUploadTooLargeException(expectedSize);
          }
          digest.update(buffer, 0, read);
          output.write(buffer, 0, read);
        }
        output.flush();
        if (total != expectedSize) {
          throw new LocalUploadSizeMismatchException(expectedSize, total);
        }
        etag = quote(HexFormat.of().formatHex(digest.digest()));
      }

      ensureSafeParent(target);
      moveAtomically(temporary, target);
      activeTempFiles.remove(temporary);
      temporary = null;
      writeMetadata(safeKey, new LocalObjectMetadata(contentType, etag, originalFilename));
    } catch (IOException ex) {
      throw new StorageException("Uploaded object could not be stored", ex);
    } finally {
      deleteQuietly(temporary);
      if (temporary != null) {
        activeTempFiles.remove(temporary);
      }
    }
  }

  /**
   * Resolves a stored object to a filesystem path for local file serving.
   *
   * @param key storage object key
   * @return the verified object path
   * @throws IllegalArgumentException when the key is not a safe relative key
   * @throws StorageException when the object is absent or is not a regular file
   */
  public Path load(String key) {
    Path object = resolveObject(StorageKeys.requireKey(key));
    if (!Files.isRegularFile(object, LinkOption.NOFOLLOW_LINKS)) {
      throw new StorageException("Stored object does not exist");
    }
    return object;
  }

  /** Returns the local storage root. */
  public Path root() {
    return root;
  }

  Path tempRoot() {
    return tempRoot;
  }

  boolean isTempFileActive(Path path) {
    return path != null && activeTempFiles.contains(path.toAbsolutePath().normalize());
  }

  private Path resolveObject(String key) {
    Path resolved = root.resolve(key).normalize();
    if (!resolved.startsWith(root) || resolved.equals(root)) {
      throw new IllegalArgumentException("key must resolve beneath the storage root");
    }
    verifyContained(resolved);
    return resolved;
  }

  private Path resolveMetadata(String key) {
    Path resolved = metadataRoot.resolve(key + ".json").normalize();
    if (!resolved.startsWith(metadataRoot) || resolved.equals(metadataRoot)) {
      throw new IllegalArgumentException("key must resolve beneath the metadata root");
    }
    verifyContained(resolved);
    return resolved;
  }

  private void verifyContained(Path resolved) {
    Path current = root;
    for (Path part : root.relativize(resolved)) {
      current = current.resolve(part);
      if (Files.isSymbolicLink(current)) {
        throw new StorageException("Storage paths must not contain symbolic links");
      }
    }

    Path existing = resolved;
    while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
      existing = existing.getParent();
    }
    if (existing == null) {
      throw new StorageException("Storage path could not be resolved");
    }
    try {
      if (!existing.toRealPath().startsWith(root)) {
        throw new StorageException("Storage path escapes the local root");
      }
    } catch (IOException ex) {
      throw new StorageException("Storage path could not be resolved", ex);
    }
  }

  private void ensureSafeParent(Path target) throws IOException {
    Path parent = target.getParent();
    if (parent == null || !parent.startsWith(root)) {
      throw new IOException("Storage target is outside the local root");
    }

    Path current = root;
    for (Path part : root.relativize(parent)) {
      current = current.resolve(part);
      if (Files.isSymbolicLink(current)) {
        throw new IOException("Storage paths must not contain symbolic links");
      }
      if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)
          && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("A storage path component is not a directory");
      }
      Files.createDirectories(current);
    }
  }

  private void writeMetadata(String key, LocalObjectMetadata metadata) {
    Path target = resolveMetadata(key);
    Path temporary = null;
    try {
      ensureSafeParent(target);
      ensureDirectory(tempRoot);
      temporary = Files.createTempFile(tempRoot, "metadata-", ".part");
      activeTempFiles.add(temporary);
      Files.write(temporary, objectMapper.writeValueAsBytes(metadata));
      moveAtomically(temporary, target);
      activeTempFiles.remove(temporary);
      temporary = null;
    } catch (IOException | JacksonException ex) {
      throw new StorageException("Uploaded object metadata could not be stored", ex);
    } finally {
      deleteQuietly(temporary);
      if (temporary != null) {
        activeTempFiles.remove(temporary);
      }
    }
  }

  private LocalObjectMetadata readMetadata(String key) {
    Path metadataPath = resolveMetadata(key);
    if (!Files.isRegularFile(metadataPath, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    try {
      return objectMapper.readValue(Files.readAllBytes(metadataPath), LocalObjectMetadata.class);
    } catch (IOException | JacksonException ex) {
      return null;
    }
  }

  private String publicUrl(String key) {
    if (publicBaseUrl == null) {
      return null;
    }
    return publicBaseUrl + "/" + UriUtils.encodePath(key, StandardCharsets.UTF_8);
  }

  private static String probeContentType(Path object) {
    try {
      String probed = Files.probeContentType(object);
      return probed == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : probed;
    } catch (IOException ex) {
      return MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }
  }

  private static String computeEtag(Path object) {
    try (InputStream input = Files.newInputStream(object)) {
      MessageDigest digest = sha256();
      byte[] buffer = new byte[BUFFER_SIZE];
      int read;
      while ((read = input.read(buffer)) != -1) {
        digest.update(buffer, 0, read);
      }
      return quote(HexFormat.of().formatHex(digest.digest()));
    } catch (IOException ex) {
      throw new StorageException("Stored object could not be read", ex);
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is not available", ex);
    }
  }

  private static String quote(String value) {
    return "\"" + value + "\"";
  }

  private static void moveAtomically(Path source, Path target) throws IOException {
    try {
      Files.move(
          source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException ex) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static void deleteQuietly(Path path) {
    if (path == null) {
      return;
    }
    try {
      Files.deleteIfExists(path);
    } catch (IOException ignored) {
      // Best-effort cleanup; the hidden temporary directory can be cleaned by the operator.
    }
  }

  private static void ensureDirectory(Path directory) throws IOException {
    if (Files.isSymbolicLink(directory)) {
      throw new IOException("Storage directory must not be a symbolic link");
    }
    if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
        && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Storage path is not a directory");
    }
    Files.createDirectories(directory);
  }

  private static String requirePathSegment(String value, String name) {
    requireText(value, name);
    if (!PATH_SEGMENT_PATTERN.matcher(value).matches()) {
      throw new IllegalArgumentException(name + " contains invalid characters");
    }
    return value;
  }

  private static void requireText(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }

  private static boolean containsSourceDirectory(Path path) {
    for (Path part : path) {
      if ("src".equals(part.toString())) {
        return true;
      }
    }
    return false;
  }

  private static String normalizeBasePath(String basePath) {
    if (basePath == null || basePath.isBlank()) {
      throw new FileRouteConfigurationException(List.of("fileroute.base-path must not be blank"));
    }
    String value = basePath.trim();
    if (!value.startsWith("/")
        || value.contains("..")
        || value.contains("?")
        || value.contains("#")
        || value.contains("\\")
        || value.contains("//")) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.base-path must be a clean absolute path"));
    }
    while (value.length() > 1 && value.endsWith("/")) {
      value = value.substring(0, value.length() - 1);
    }
    return value.equals("/") ? "" : value;
  }

  private static String normalizePublicBaseUrl(String publicBaseUrl) {
    if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
      return null;
    }
    String value = publicBaseUrl.trim();
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException ex) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.local.public-base-url must be a valid absolute URL"));
    }
    String scheme = uri.getScheme();
    if (!uri.isAbsolute()
        || scheme == null
        || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
        || uri.getHost() == null
        || uri.getHost().isBlank()
        || uri.getUserInfo() != null
        || uri.getQuery() != null
        || uri.getFragment() != null) {
      throw new FileRouteConfigurationException(
          List.of(
              "fileroute.local.public-base-url must be an http or https URL without credentials, a"
                  + " query, or a fragment"));
    }
    while (value.endsWith("/")) {
      value = value.substring(0, value.length() - 1);
    }
    return value;
  }

  record LocalObjectMetadata(String contentType, String etag, String originalFilename) {}
}
