package io.github.saibende.fileroute.internal.web;

import io.github.saibende.fileroute.FileRouteException;
import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.StoredFile;
import io.github.saibende.fileroute.UploadFile;
import io.github.saibende.fileroute.UploadPrincipal;
import io.github.saibende.fileroute.UploadRequestContext;
import io.github.saibende.fileroute.UploadRoute;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.internal.registry.FileRouteRegistry;
import io.github.saibende.fileroute.internal.registry.RegisteredFileRoute;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import io.github.saibende.fileroute.spi.UploadToken;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import io.github.saibende.fileroute.spi.UploadTokenService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;

/**
 * HTTP endpoints for route configuration, batch presigning, and upload completion.
 *
 * <p>The controller validates declared file policy before running route middleware, issues one
 * signed completion token and storage target per file, and verifies the stored object before
 * invoking the completion callback.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API.
 */
@RestController
@RequestMapping("${fileroute.base-path:/api/uploads}")
public final class FileRouteController {

  private static final Logger log = LoggerFactory.getLogger(FileRouteController.class);

  private static final String BEARER_PREFIX = "Bearer ";
  private static final String DEFAULT_ERROR_DETAIL = "The upload request failed";
  private static final int MAX_EXTENSION_LENGTH = 16;

  private final FileRouteRegistry registry;
  private final StorageProvider storageProvider;
  private final UploadTokenService tokenService;
  private final boolean verifyFileSignatures;
  private final Clock clock;

  /**
   * Creates the upload controller with magic-byte validation enabled and the system UTC clock.
   *
   * @param registry validated route registry
   * @param storageProvider storage provider used for presign, stat, and delete
   * @param tokenService completion token service
   */
  public FileRouteController(
      FileRouteRegistry registry,
      StorageProvider storageProvider,
      UploadTokenService tokenService) {
    this(registry, storageProvider, tokenService, true, Clock.systemUTC());
  }

  /**
   * Creates the upload controller using the system UTC clock for key dates.
   *
   * @param registry validated route registry
   * @param storageProvider storage provider used for presign, stat, and delete
   * @param tokenService completion token service
   * @param verifyFileSignatures whether completion verifies magic bytes for known MIME types
   */
  public FileRouteController(
      FileRouteRegistry registry,
      StorageProvider storageProvider,
      UploadTokenService tokenService,
      boolean verifyFileSignatures) {
    this(registry, storageProvider, tokenService, verifyFileSignatures, Clock.systemUTC());
  }

  FileRouteController(
      FileRouteRegistry registry,
      StorageProvider storageProvider,
      UploadTokenService tokenService,
      Clock clock) {
    this(registry, storageProvider, tokenService, true, clock);
  }

  FileRouteController(
      FileRouteRegistry registry,
      StorageProvider storageProvider,
      UploadTokenService tokenService,
      boolean verifyFileSignatures,
      Clock clock) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.storageProvider = Objects.requireNonNull(storageProvider, "storageProvider");
    this.tokenService = Objects.requireNonNull(tokenService, "tokenService");
    this.verifyFileSignatures = verifyFileSignatures;
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /**
   * Returns public upload constraints for a route without running its middleware.
   *
   * @param slug route slug
   * @return the route's public configuration
   */
  @GetMapping("/{slug}/config")
  public UploadResponses.RouteConfig routeConfig(@PathVariable String slug) {
    return toRouteConfig(findRoute(slug).route());
  }

  /**
   * Validates a batch and issues one upload target and completion token per file.
   *
   * @param slug route slug
   * @param request batch presign request
   * @param httpRequest current servlet request for middleware context
   * @return presigned uploads in request order
   */
  @PostMapping("/{slug}/presign")
  public ResponseEntity<UploadResponses.Presign> presign(
      @PathVariable String slug,
      @RequestBody UploadRequests.PresignBatch request,
      HttpServletRequest httpRequest) {
    try {
      UploadResponses.Presign response = presignBatch(slug, request, httpRequest);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    } catch (UploadWebException exception) {
      throw exception;
    } catch (FileRouteException exception) {
      throw mapFileRouteException(exception, slug, null);
    } catch (Exception exception) {
      log.error("Unexpected failure while presigning upload route '{}'", slug, exception);
      throw UploadWebException.internal(slug, null);
    }
  }

  /**
   * Verifies a completion token and stored object, then invokes the route callback.
   *
   * @param slug route slug
   * @param authorization bearer completion token
   * @param request completion request containing the upload identifier
   * @return the stored file description and callback result
   */
  @PostMapping("/{slug}/complete")
  public ResponseEntity<UploadResponses.Complete> complete(
      @PathVariable String slug,
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestBody UploadRequests.Complete request,
      HttpServletRequest httpRequest) {
    String requestedUploadId = request == null ? null : request.uploadId();
    try {
      UploadResponses.Complete response = completeUpload(slug, requestedUploadId, authorization);
      return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    } catch (UploadWebException exception) {
      throw exception;
    } catch (FileRouteException exception) {
      throw mapFileRouteException(exception, slug, requestedUploadId);
    } catch (Exception exception) {
      log.error(
          "Unexpected failure while completing upload [route={}, uploadId={}]",
          slug,
          requestedUploadId,
          exception);
      throw UploadWebException.internal(slug, requestedUploadId);
    }
  }

  private UploadResponses.Presign presignBatch(
      String slug, UploadRequests.PresignBatch request, HttpServletRequest httpRequest) {
    RegisteredFileRoute<?, ?> registered = findRoute(slug);
    UploadRoute route = registered.route();
    List<UploadFile> files = validateFiles(slug, route, request);
    UploadRequestContext context = new ServletUploadRequestContext(route, files, httpRequest);
    Object metadata = invokeMiddleware(registered, context);
    String principalId = context.principal().map(UploadPrincipal::id).orElse(null);

    YearMonth month = YearMonth.now(clock.withZone(ZoneOffset.UTC));
    String datePath =
        String.format(Locale.ROOT, "%04d/%02d", month.getYear(), month.getMonthValue());
    List<UploadResponses.PresignedUpload> uploads = new ArrayList<>(files.size());
    for (UploadFile file : files) {
      uploads.add(createUpload(registered, file, metadata, principalId, datePath));
    }
    return new UploadResponses.Presign(toRouteLimits(route), List.copyOf(uploads));
  }

  private UploadResponses.PresignedUpload createUpload(
      RegisteredFileRoute<?, ?> registered,
      UploadFile file,
      Object metadata,
      String principalId,
      String datePath) {
    String slug = registered.slug();
    String uploadId = generateUploadId();
    String key = slug + "/" + datePath + "/" + uploadId + safeExtension(file.name());

    String token;
    try {
      UploadTokenClaims claims =
          new UploadTokenClaims(
              slug, uploadId, key, file.size(), file.contentType(), file.name(), principalId);
      token = tokenService.issue(claims, metadata);
    } catch (FileRouteException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      log.error(
          "Completion token could not be issued [route={}, uploadId={}]",
          slug,
          uploadId,
          exception);
      throw UploadWebException.internal(slug, uploadId);
    }

    PresignedUpload presigned;
    try {
      PresignRequest presignRequest =
          new PresignRequest(
              slug, uploadId, key, file.size(), file.contentType(), file.name(), token);
      presigned = storageProvider.presign(presignRequest);
      if (presigned == null) {
        throw new IllegalStateException("Storage provider returned a null presigned upload");
      }
    } catch (FileRouteException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      log.error(
          "Storage provider could not presign upload [route={}, uploadId={}]",
          slug,
          uploadId,
          exception);
      throw UploadWebException.internal(slug, uploadId);
    }

    Map<String, String> headers =
        Collections.unmodifiableMap(new LinkedHashMap<>(presigned.headers()));
    Map<String, String> fields =
        Collections.unmodifiableMap(new LinkedHashMap<>(presigned.fields()));
    return new UploadResponses.PresignedUpload(
        uploadId,
        presigned.url().toString(),
        presigned.method(),
        headers,
        presigned.expiresAt().toString(),
        token,
        fields);
  }

  private UploadResponses.Complete completeUpload(
      String slug, String requestedUploadId, String authorization) {
    RegisteredFileRoute<?, ?> registered = findRoute(slug);
    String token = bearerToken(authorization);
    UploadToken verified = tokenService.verify(token, slug, registered.metadataType().getType());
    UploadTokenClaims claims = verified.claims();
    if (requestedUploadId == null || requestedUploadId.isBlank()) {
      throw new UploadWebException(
          HttpStatus.BAD_REQUEST, "INVALID_UPLOAD_REQUEST", "uploadId is required", slug, null);
    }
    if (!claims.uploadId().equals(requestedUploadId)) {
      throw new UploadTokenInvalidException("Completion token does not belong to this upload");
    }

    Optional<StorageObject> found = storageProvider.stat(claims.key());
    if (found.isEmpty()) {
      throw new UploadWebException(
          HttpStatus.CONFLICT,
          "UPLOAD_NOT_FOUND",
          "Uploaded object was not found in storage",
          slug,
          claims.uploadId());
    }
    StorageObject object = found.get();
    if (!claims.key().equals(object.key())) {
      throw new StorageException("Stored object metadata does not match the upload");
    }
    if (object.size() != claims.size()) {
      deleteRejected(registered, claims);
      throw new UploadWebException(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "SIZE_MISMATCH",
          "Uploaded file size does not match the declared size",
          slug,
          claims.uploadId());
    }
    if (!sameMediaType(claims.contentType(), object.contentType())) {
      deleteRejected(registered, claims);
      throw new UploadWebException(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "CONTENT_TYPE_MISMATCH",
          "Uploaded file type does not match the declared type",
          slug,
          claims.uploadId());
    }
    if (verifyFileSignatures && FileSignatures.requiresInspection(claims.contentType())) {
      Optional<byte[]> prefix =
          storageProvider.readPrefix(claims.key(), FileSignatures.PREFIX_LENGTH);
      if (prefix.isPresent() && !FileSignatures.matches(claims.contentType(), prefix.get())) {
        deleteRejected(registered, claims);
        throw new UploadWebException(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "CONTENT_TYPE_MISMATCH",
            "Uploaded file contents do not match the declared type",
            slug,
            claims.uploadId());
      }
    }

    StoredFile storedFile =
        new StoredFile(
            claims.uploadId(),
            claims.key(),
            object.size(),
            claims.contentType(),
            claims.originalFilename(),
            object.etag(),
            object.publicUrl());
    Object result = invokeCompletion(registered, storedFile, verified.metadata());
    UploadResponses.StoredFile file =
        new UploadResponses.StoredFile(
            storedFile.key(),
            storedFile.originalFilename(),
            storedFile.size(),
            storedFile.contentType(),
            storedFile.etag(),
            storedFile.publicUrl().orElse(null));
    return new UploadResponses.Complete(storedFile.uploadId(), file, result);
  }

  private static List<UploadFile> validateFiles(
      String slug, UploadRoute route, UploadRequests.PresignBatch request) {
    if (request == null || request.files() == null || request.files().isEmpty()) {
      throw invalidRequest(slug, "At least one file is required");
    }
    List<UploadRequests.DeclaredFile> declaredFiles = request.files();
    if (declaredFiles.size() > route.maxFiles()) {
      throw new UploadWebException(
          HttpStatus.BAD_REQUEST,
          "FILE_COUNT_EXCEEDED",
          "A batch may contain at most " + route.maxFiles() + " file(s)",
          slug,
          null);
    }

    // Validate every declared size before checking types so the batch follows the contract's
    // validation order: batch count, sizes, then allowed types, then middleware once.
    long maxBytes = route.maxSize().toBytes();
    List<String> names = new ArrayList<>(declaredFiles.size());
    List<Long> sizes = new ArrayList<>(declaredFiles.size());
    for (UploadRequests.DeclaredFile declared : declaredFiles) {
      if (declared == null) {
        throw invalidRequest(slug, "Each file must be a JSON object");
      }
      String name = declared.name();
      if (name == null || name.isBlank()) {
        throw invalidRequest(slug, "Each file must have a non-blank name");
      }
      Long size = declared.size();
      if (size == null || size <= 0) {
        throw invalidRequest(slug, "Each file must declare a positive size");
      }
      if (size > maxBytes) {
        throw new UploadWebException(
            HttpStatus.CONTENT_TOO_LARGE,
            "FILE_TOO_LARGE",
            name + " exceeds the " + maxBytes + " byte route limit",
            slug,
            null);
      }
      names.add(name);
      sizes.add(size);
    }

    List<UploadFile> files = new ArrayList<>(declaredFiles.size());
    for (int index = 0; index < declaredFiles.size(); index++) {
      UploadRequests.DeclaredFile declared = declaredFiles.get(index);
      MediaType declaredType = parseConcreteMediaType(slug, declared.type());
      if (!route.allowedTypes().isEmpty()
          && route.allowedTypes().stream().noneMatch(allowed -> allowed.includes(declaredType))) {
        throw new UploadWebException(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "TYPE_NOT_ALLOWED",
            "Content type '" + canonicalMediaType(declaredType) + "' is not allowed for this route",
            slug,
            null);
      }
      files.add(
          new UploadFile(names.get(index), sizes.get(index), canonicalMediaType(declaredType)));
    }
    return List.copyOf(files);
  }

  private static MediaType parseConcreteMediaType(String slug, String rawType) {
    if (rawType == null || rawType.isBlank()) {
      throw invalidRequest(slug, "Each file must declare a content type");
    }
    MediaType mediaType;
    try {
      mediaType = MediaType.parseMediaType(rawType.trim());
    } catch (InvalidMediaTypeException exception) {
      throw invalidRequest(slug, "Each file must declare a valid content type");
    }
    if (mediaType.isWildcardType()
        || mediaType.isWildcardSubtype()
        || !mediaType.getParameters().isEmpty()) {
      throw invalidRequest(
          slug, "Each file must declare a concrete content type without parameters");
    }
    return mediaType;
  }

  private static String canonicalMediaType(MediaType mediaType) {
    return mediaType.getType().toLowerCase(Locale.ROOT)
        + "/"
        + mediaType.getSubtype().toLowerCase(Locale.ROOT);
  }

  private Object invokeMiddleware(
      RegisteredFileRoute<?, ?> registered, UploadRequestContext context) {
    try {
      return registered.invokeMiddleware(context);
    } catch (FileRouteException exception) {
      throw exception;
    } catch (Exception exception) {
      log.error("Upload middleware failed for route '{}'", registered.slug(), exception);
      throw UploadWebException.internal(registered.slug(), null);
    }
  }

  private Object invokeCompletion(
      RegisteredFileRoute<?, ?> registered, StoredFile storedFile, Object metadata) {
    try {
      return registered.invokeComplete(storedFile, metadata);
    } catch (FileRouteException exception) {
      throw exception;
    } catch (Exception exception) {
      log.error(
          "Completion handler failed [route={}, uploadId={}]",
          registered.slug(),
          storedFile.uploadId(),
          exception);
      throw UploadWebException.internal(registered.slug(), storedFile.uploadId());
    }
  }

  private void deleteRejected(RegisteredFileRoute<?, ?> registered, UploadTokenClaims claims) {
    try {
      storageProvider.delete(claims.key());
    } catch (RuntimeException exception) {
      log.warn(
          "Rejected upload could not be deleted [route={}, uploadId={}, error={}]",
          registered.slug(),
          claims.uploadId(),
          exception.getClass().getSimpleName());
    }
  }

  private RegisteredFileRoute<?, ?> findRoute(String slug) {
    return registry
        .find(slug)
        .orElseThrow(
            () ->
                new UploadWebException(
                    HttpStatus.NOT_FOUND,
                    "ROUTE_NOT_FOUND",
                    "Upload route '" + slug + "' was not found",
                    slug,
                    null));
  }

  private UploadWebException mapFileRouteException(
      FileRouteException exception, String route, String uploadId) {
    UploadWebException mapped = UploadWebException.from(exception, route, uploadId);
    if (mapped != null) {
      if (mapped.status().is5xxServerError()) {
        log.warn(
            "Upload request failed [route={}, uploadId={}, code={}]: {}",
            route,
            uploadId,
            mapped.code(),
            mapped.detail());
      }
      return mapped;
    }
    log.error("Upload operation failed [route={}, uploadId={}]", route, uploadId, exception);
    return UploadWebException.internal(route, uploadId);
  }

  private static String bearerToken(String authorization) {
    if (authorization == null
        || !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      throw new UploadTokenInvalidException("Completion token is missing");
    }
    String token = authorization.substring(BEARER_PREFIX.length()).trim();
    if (token.isEmpty()) {
      throw new UploadTokenInvalidException("Completion token is missing");
    }
    return token;
  }

  private static boolean sameMediaType(String expected, String actual) {
    if (actual == null || actual.isBlank()) {
      return false;
    }
    try {
      MediaType expectedType = MediaType.parseMediaType(expected);
      MediaType actualType = MediaType.parseMediaType(actual);
      return expectedType.getType().equalsIgnoreCase(actualType.getType())
          && expectedType.getSubtype().equalsIgnoreCase(actualType.getSubtype());
    } catch (InvalidMediaTypeException exception) {
      return false;
    }
  }

  private static UploadResponses.RouteConfig toRouteConfig(UploadRoute route) {
    return new UploadResponses.RouteConfig(
        route.slug(),
        route.description(),
        route.maxSize().toBytes(),
        route.maxFiles(),
        allowedTypes(route));
  }

  private static UploadResponses.RouteLimits toRouteLimits(UploadRoute route) {
    return new UploadResponses.RouteLimits(
        route.slug(), route.maxSize().toBytes(), route.maxFiles(), allowedTypes(route));
  }

  private static List<String> allowedTypes(UploadRoute route) {
    return route.allowedTypes().stream().map(FileRouteController::canonicalMediaType).toList();
  }

  private static String generateUploadId() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  private static String safeExtension(String filename) {
    int lastSeparator = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
    String basename = filename.substring(lastSeparator + 1);
    int dot = basename.lastIndexOf('.');
    if (dot <= 0 || dot == basename.length() - 1) {
      return "";
    }
    String extension = basename.substring(dot + 1);
    if (extension.length() > MAX_EXTENSION_LENGTH) {
      return "";
    }
    for (int index = 0; index < extension.length(); index++) {
      char character = extension.charAt(index);
      boolean alphanumeric =
          (character >= 'a' && character <= 'z')
              || (character >= 'A' && character <= 'Z')
              || (character >= '0' && character <= '9');
      if (!alphanumeric) {
        return "";
      }
    }
    return "." + extension.toLowerCase(Locale.ROOT);
  }

  private static UploadWebException invalidRequest(String route, String detail) {
    return new UploadWebException(
        HttpStatus.BAD_REQUEST, "INVALID_UPLOAD_REQUEST", detail, route, null);
  }

  @ExceptionHandler(UploadWebException.class)
  ResponseEntity<ProblemDetail> handleUploadWebException(
      UploadWebException exception, HttpServletRequest request) {
    return problem(
        exception.status(),
        exception.code(),
        exception.detail(),
        exception.route(),
        exception.uploadId(),
        request);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ProblemDetail> handleUnreadableRequest(
      HttpMessageNotReadableException exception, HttpServletRequest request) {
    return problem(
        HttpStatus.BAD_REQUEST,
        "INVALID_UPLOAD_REQUEST",
        "Request body is missing or is not valid JSON",
        routeFromRequest(request),
        null,
        request);
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<ProblemDetail> handleUnsupportedMediaType(
      HttpMediaTypeNotSupportedException exception, HttpServletRequest request) {
    return problem(
        HttpStatus.BAD_REQUEST,
        "INVALID_UPLOAD_REQUEST",
        "Content-Type must be application/json",
        routeFromRequest(request),
        null,
        request);
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handleUnexpectedException(
      Exception exception, HttpServletRequest request) {
    log.error("Unexpected upload endpoint failure", exception);
    return problem(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "INTERNAL_ERROR",
        "An unexpected error occurred while processing the upload",
        routeFromRequest(request),
        null,
        request);
  }

  private static ResponseEntity<ProblemDetail> problem(
      HttpStatus status,
      String code,
      String detail,
      String route,
      String uploadId,
      HttpServletRequest request) {
    String safeDetail = detail == null || detail.isBlank() ? DEFAULT_ERROR_DETAIL : detail;
    ProblemDetail body = ProblemDetail.forStatusAndDetail(status, safeDetail);
    body.setType(URI.create("about:blank"));
    body.setTitle(titleFor(code));
    String requestUri = request.getRequestURI();
    if (requestUri != null && !requestUri.isBlank()) {
      try {
        body.setInstance(URI.create(requestUri));
      } catch (IllegalArgumentException ignored) {
        // The status and stable code remain valid even if the container reports a non-URI path.
      }
    }
    body.setProperty("code", code);
    body.setProperty("route", route);
    body.setProperty("uploadId", uploadId);
    return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
  }

  private static String titleFor(String code) {
    return switch (code) {
      case "ROUTE_NOT_FOUND" -> "Route not found";
      case "UNAUTHORIZED" -> "Unauthorized";
      case "FORBIDDEN" -> "Forbidden";
      case "INVALID_UPLOAD_REQUEST" -> "Invalid upload request";
      case "FILE_COUNT_EXCEEDED" -> "Too many files";
      case "FILE_TOO_LARGE" -> "File too large";
      case "TYPE_NOT_ALLOWED" -> "File type not allowed";
      case "TOKEN_INVALID" -> "Invalid completion token";
      case "TOKEN_EXPIRED" -> "Completion token expired";
      case "UPLOAD_NOT_FOUND" -> "Upload not found";
      case "SIZE_MISMATCH" -> "File size mismatch";
      case "CONTENT_TYPE_MISMATCH" -> "File type mismatch";
      case "STORAGE_ERROR" -> "Storage error";
      case "INTERNAL_ERROR" -> "Internal server error";
      default -> "Upload error";
    };
  }

  private static String routeFromRequest(HttpServletRequest request) {
    Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
    if (variables instanceof Map<?, ?> map) {
      Object slug = map.get("slug");
      if (slug instanceof String text) {
        return text;
      }
    }
    return null;
  }
}
