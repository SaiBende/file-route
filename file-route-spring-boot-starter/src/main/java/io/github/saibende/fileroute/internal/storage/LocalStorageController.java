package io.github.saibende.fileroute.internal.storage;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.UploadTokenExpiredException;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import io.github.saibende.fileroute.spi.UploadTokenService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Hosts local upload and file-serving endpoints.
 *
 * <p>Local mode does not provide direct-to-storage uploads. The presigned response points at {@code
 * PUT {basePath}/local/{route}/{uploadId}} and includes the completion token as a bearer header.
 * Uploaded bytes are streamed to the local provider, which enforces the exact size bound into the
 * token. Files can optionally be served from {@code GET {basePath}/files/{key}}, and time-limited
 * signed download links are served from {@code GET {basePath}/local/download/{key}}.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API.
 */
@RestController
@RequestMapping("${fileroute.base-path:/api/uploads}")
public final class LocalStorageController {

  private static final String BEARER_PREFIX = "Bearer ";

  private final LocalStorageProvider provider;
  private final UploadTokenService tokenService;
  private final boolean serveFiles;

  /**
   * Creates the local storage controller.
   *
   * @param provider local storage provider
   * @param tokenService completion token service
   * @param serveFiles whether uploaded files are served by the starter
   */
  public LocalStorageController(
      LocalStorageProvider provider, UploadTokenService tokenService, boolean serveFiles) {
    this.provider = provider;
    this.tokenService = tokenService;
    this.serveFiles = serveFiles;
  }

  /**
   * Accepts a local upload.
   *
   * @param route route slug from the presigned URL
   * @param uploadId upload identifier from the presigned URL
   * @param authorization bearer completion token
   * @param contentType declared request content type
   * @param request current request
   * @return 200 when the object has been stored
   * @throws IOException when the request body cannot be read
   */
  @PutMapping(path = "/local/{route}/{uploadId}", consumes = MediaType.ALL_VALUE)
  public ResponseEntity<Void> upload(
      @PathVariable String route,
      @PathVariable String uploadId,
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader(name = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
      HttpServletRequest request)
      throws IOException {
    UploadTokenClaims claims = verifyToken(authorization, route);
    if (!claims.uploadId().equals(uploadId)) {
      throw new UploadTokenInvalidException("Completion token does not belong to this upload");
    }

    MediaType expectedType = parseTokenContentType(claims.contentType());
    MediaType actualType = parseRequestContentType(contentType);
    if (actualType.isWildcardType()
        || actualType.isWildcardSubtype()
        || !expectedType.getType().equalsIgnoreCase(actualType.getType())
        || !expectedType.getSubtype().equalsIgnoreCase(actualType.getSubtype())) {
      throw new LocalContentTypeMismatchException(
          "Uploaded content type does not match the completion token");
    }

    long contentLength = request.getContentLengthLong();
    if (contentLength > claims.size()) {
      throw new LocalUploadTooLargeException(claims.size());
    }
    if (contentLength >= 0 && contentLength != claims.size()) {
      throw new LocalUploadSizeMismatchException(claims.size(), contentLength);
    }

    provider.store(
        claims.key(),
        claims.contentType(),
        claims.size(),
        claims.originalFilename(),
        request.getInputStream());
    return ResponseEntity.ok().build();
  }

  /**
   * Serves a locally stored file when local file serving is enabled.
   *
   * @param key storage key captured from the request path
   * @return the file, or 404 when serving is disabled or the object does not exist
   */
  @GetMapping("/files/{*key}")
  public ResponseEntity<Resource> serve(@PathVariable String key) {
    if (!serveFiles) {
      return ResponseEntity.notFound().build();
    }
    return loadStoredObject(stripLeadingSlash(key));
  }

  /**
   * Serves a locally stored file using a time-limited signed download link.
   *
   * @param key storage key captured from the request path
   * @param expires expiry as epoch seconds
   * @param signature HMAC signature for the key and expiry
   * @return the file, or 404 when the object does not exist
   * @throws LocalDownloadInvalidException when the link is malformed or the signature is invalid
   * @throws LocalDownloadExpiredException when the link has expired
   */
  @GetMapping("/local/download/{*key}")
  public ResponseEntity<Resource> download(
      @PathVariable String key,
      @RequestParam(name = "expires", required = false) String expires,
      @RequestParam(name = "signature", required = false) String signature) {
    String objectKey = provider.verifyDownload(stripLeadingSlash(key), expires, signature);
    return loadStoredObject(objectKey);
  }

  private ResponseEntity<Resource> loadStoredObject(String objectKey) {
    Optional<StorageObject> stored;
    try {
      stored = provider.stat(objectKey);
    } catch (IllegalArgumentException ex) {
      return ResponseEntity.notFound().build();
    }
    if (stored.isEmpty()) {
      return ResponseEntity.notFound().build();
    }

    StorageObject object = stored.get();
    Path path = provider.load(objectKey);
    MediaType mediaType = parseStoredContentType(object.contentType());
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.ok()
            .contentType(mediaType)
            .contentLength(object.size())
            .header("X-Content-Type-Options", "nosniff")
            .header(HttpHeaders.CACHE_CONTROL, "private, max-age=0");
    if (object.etag() != null) {
      builder.header(HttpHeaders.ETAG, object.etag());
    }
    if (isDangerous(mediaType)) {
      builder.header(HttpHeaders.CONTENT_DISPOSITION, "attachment");
    }
    return builder.body(new FileSystemResource(path));
  }

  private static String stripLeadingSlash(String key) {
    return key != null && key.startsWith("/") ? key.substring(1) : key;
  }

  @ExceptionHandler(LocalDownloadInvalidException.class)
  ResponseEntity<ProblemDetail> handleInvalidDownload(LocalDownloadInvalidException exception) {
    return problem(HttpStatus.FORBIDDEN, "DOWNLOAD_LINK_INVALID", exception.getMessage());
  }

  @ExceptionHandler(LocalDownloadExpiredException.class)
  ResponseEntity<ProblemDetail> handleExpiredDownload(LocalDownloadExpiredException exception) {
    return problem(HttpStatus.GONE, "DOWNLOAD_LINK_EXPIRED", exception.getMessage());
  }

  @ExceptionHandler(UploadTokenInvalidException.class)
  ResponseEntity<ProblemDetail> handleInvalidToken(UploadTokenInvalidException exception) {
    return problem(HttpStatus.UNAUTHORIZED, exception.code(), exception.getMessage());
  }

  @ExceptionHandler(UploadTokenExpiredException.class)
  ResponseEntity<ProblemDetail> handleExpiredToken(UploadTokenExpiredException exception) {
    return problem(HttpStatus.GONE, exception.code(), exception.getMessage());
  }

  @ExceptionHandler(LocalContentTypeMismatchException.class)
  ResponseEntity<ProblemDetail> handleContentTypeMismatch(
      LocalContentTypeMismatchException exception) {
    return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "TYPE_NOT_ALLOWED", exception.getMessage());
  }

  @ExceptionHandler(LocalUploadTooLargeException.class)
  ResponseEntity<ProblemDetail> handleTooLarge(LocalUploadTooLargeException exception) {
    return problem(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", exception.getMessage());
  }

  @ExceptionHandler(LocalUploadSizeMismatchException.class)
  ResponseEntity<ProblemDetail> handleSizeMismatch(LocalUploadSizeMismatchException exception) {
    return problem(HttpStatus.UNPROCESSABLE_CONTENT, "SIZE_MISMATCH", exception.getMessage());
  }

  @ExceptionHandler(StorageException.class)
  ResponseEntity<ProblemDetail> handleStorageFailure(StorageException exception) {
    return problem(HttpStatus.BAD_GATEWAY, exception.code(), exception.getMessage());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<ProblemDetail> handleInvalidRequest(IllegalArgumentException exception) {
    return problem(
        HttpStatus.BAD_REQUEST, "INVALID_UPLOAD_REQUEST", "The upload request is invalid");
  }

  @ExceptionHandler(IOException.class)
  ResponseEntity<ProblemDetail> handleIoFailure(IOException exception) {
    return problem(HttpStatus.BAD_GATEWAY, "STORAGE_ERROR", "The upload body could not be read");
  }

  private UploadTokenClaims verifyToken(String authorization, String route) {
    if (authorization == null
        || !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      throw new UploadTokenInvalidException("Completion token is missing");
    }
    String token = authorization.substring(BEARER_PREFIX.length()).trim();
    if (token.isEmpty()) {
      throw new UploadTokenInvalidException("Completion token is missing");
    }
    return tokenService.verifyClaims(token, route);
  }

  private static MediaType parseTokenContentType(String value) {
    try {
      return MediaType.parseMediaType(value);
    } catch (InvalidMediaTypeException ex) {
      throw new LocalContentTypeMismatchException(
          "Completion token contains an invalid content type");
    }
  }

  private static MediaType parseRequestContentType(String value) {
    if (value == null || value.isBlank()) {
      throw new LocalContentTypeMismatchException("Content-Type header is required");
    }
    try {
      return MediaType.parseMediaType(value);
    } catch (InvalidMediaTypeException ex) {
      throw new LocalContentTypeMismatchException("Content-Type header is invalid");
    }
  }

  private static MediaType parseStoredContentType(String value) {
    try {
      return MediaType.parseMediaType(value);
    } catch (InvalidMediaTypeException ex) {
      return MediaType.APPLICATION_OCTET_STREAM;
    }
  }

  private static boolean isDangerous(MediaType mediaType) {
    String type = mediaType.getType();
    String subtype = mediaType.getSubtype();
    return (type.equalsIgnoreCase("text")
            && (subtype.equalsIgnoreCase("html") || subtype.equalsIgnoreCase("xml")))
        || (type.equalsIgnoreCase("image") && subtype.equalsIgnoreCase("svg+xml"))
        || (type.equalsIgnoreCase("application")
            && (subtype.equalsIgnoreCase("xhtml+xml")
                || subtype.equalsIgnoreCase("xml")
                || subtype.equalsIgnoreCase("javascript")
                || subtype.equalsIgnoreCase("x-javascript")));
  }

  private static ResponseEntity<ProblemDetail> problem(
      HttpStatus status, String code, String detail) {
    ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
    body.setProperty("code", code);
    return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
  }
}
