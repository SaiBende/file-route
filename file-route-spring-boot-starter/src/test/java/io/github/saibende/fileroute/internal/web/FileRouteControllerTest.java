package io.github.saibende.fileroute.internal.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.StoredFile;
import io.github.saibende.fileroute.UploadFile;
import io.github.saibende.fileroute.UploadForbiddenException;
import io.github.saibende.fileroute.UploadMetadataTooLargeException;
import io.github.saibende.fileroute.UploadPrincipal;
import io.github.saibende.fileroute.UploadRoute;
import io.github.saibende.fileroute.UploadTokenExpiredException;
import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.UploadUnauthorizedException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.registry.FileRouteRegistry;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import io.github.saibende.fileroute.spi.UploadToken;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import io.github.saibende.fileroute.spi.UploadTokenService;
import java.lang.reflect.Type;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class FileRouteControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String SECRET = "0123456789abcdef0123456789abcdef";

  private AnnotationConfigApplicationContext context;
  private FileRouteRegistry registry;
  private TestRouter router;
  private FakeTokenService tokenService;
  private FakeStorageProvider storageProvider;
  private MockMvc mockMvc;
  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @BeforeEach
  void setUp() {
    context = new AnnotationConfigApplicationContext(TestRouter.class);
    router = context.getBean(TestRouter.class);
    FileRouteProperties properties = new FileRouteProperties();
    properties.setBasePath("/api/uploads");
    properties.setProvider("local");
    properties.setSigningSecret(SECRET);
    properties.getLimits().setMaxFileSize(DataSize.ofMegabytes(10));

    registry = new FileRouteRegistry(context, properties);
    tokenService = new FakeTokenService();
    storageProvider = new FakeStorageProvider();
    FileRouteController controller =
        new FileRouteController(registry, storageProvider, tokenService, CLOCK);
    mockMvc =
        MockMvcBuilders.standaloneSetup(controller)
            .addPlaceholderValue("fileroute.base-path", "/api/uploads")
            .build();
  }

  @AfterEach
  void tearDown() {
    context.close();
  }

  @Test
  void returnsPublicRouteConfigurationWithoutRunningMiddleware() throws Exception {
    mockMvc
        .perform(get("/api/uploads/user-avatar/config"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.slug").value("user-avatar"))
        .andExpect(jsonPath("$.description").value("User profile avatar"))
        .andExpect(jsonPath("$.maxSize").value(5_242_880L))
        .andExpect(jsonPath("$.maxFiles").value(2))
        .andExpect(jsonPath("$.allowedTypes.length()").value(3))
        .andExpect(jsonPath("$.allowedTypes[0]").value("image/jpeg"))
        .andExpect(jsonPath("$.allowedTypes[1]").value("image/png"))
        .andExpect(jsonPath("$.allowedTypes[2]").value("image/webp"));
    assertEquals(0, router.middlewareCalls.get());

    mockMvc
        .perform(get("/api/uploads/document/config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.slug").value("document"))
        .andExpect(jsonPath("$.description").value(""))
        .andExpect(jsonPath("$.maxSize").value(10_485_760L))
        .andExpect(jsonPath("$.maxFiles").value(1))
        .andExpect(jsonPath("$.allowedTypes").isEmpty());
  }

  @Test
  void returnsProblemDetailForUnknownRouteConfig() throws Exception {
    mockMvc
        .perform(get("/api/uploads/missing/config"))
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.title").value("Route not found"))
        .andExpect(jsonPath("$.code").value("ROUTE_NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("Upload route 'missing' was not found"))
        .andExpect(jsonPath("$.route").value("missing"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()))
        .andExpect(jsonPath("$.instance").value("/api/uploads/missing/config"));
  }

  @Test
  void presignsFileWithValidatedMiddlewareContextAndSignedClaims() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/presign")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Test", "request-header")
                    .principal(() -> "user-1")
                    .content(
                        "{\"files\":[{\"name\":\"Avatar.PNG\",\"size\":128,\"type\":\"IMAGE/PNG\"}]}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.route.slug").value("user-avatar"))
            .andExpect(jsonPath("$.route.maxSize").value(5_242_880L))
            .andExpect(jsonPath("$.route.maxFiles").value(2))
            .andExpect(jsonPath("$.route.allowedTypes.length()").value(3))
            .andExpect(jsonPath("$.uploads.length()").value(1))
            .andExpect(jsonPath("$.uploads[0].method").value("PUT"))
            .andExpect(jsonPath("$.uploads[0].expiresAt").value("2026-12-11T10:15:00Z"))
            .andExpect(jsonPath("$.uploads[0].token").value("token-1"))
            .andExpect(jsonPath("$.uploads[0].fields").doesNotExist())
            .andReturn();

    Map<String, Object> upload = firstUpload(readJson(result));
    String uploadId = (String) upload.get("uploadId");
    assertNotNull(uploadId);
    assertEquals("https://storage.test/upload/" + uploadId, upload.get("url"));
    Map<String, Object> headers = map(upload.get("headers"));
    assertEquals("image/png", headers.get("Content-Type"));
    assertEquals("signed-value", headers.get("X-Signed-Header"));

    assertEquals(1, router.middlewareCalls.get());
    assertEquals(List.of(new UploadFile("Avatar.PNG", 128, "image/png")), router.seenFiles);
    assertNotNull(router.seenPrincipal);
    assertEquals("user-1", router.seenPrincipal.id());
    assertEquals("request-header", router.seenHeader);
    assertEquals("user-avatar", router.seenRoute.slug());

    assertEquals(1, tokenService.issued.size());
    IssueCall issued = tokenService.issued.get(0);
    UploadTokenClaims expectedClaims =
        new UploadTokenClaims(
            "user-avatar",
            uploadId,
            "user-avatar/2026/12/" + uploadId + ".png",
            128,
            "image/png",
            "Avatar.PNG",
            "user-1");
    assertEquals(expectedClaims, issued.claims());
    assertEquals(new AvatarMeta("user-1", "avatar-note"), issued.metadata());

    assertEquals(1, storageProvider.presignRequests.size());
    PresignRequest presignRequest = storageProvider.presignRequests.get(0);
    assertEquals("user-avatar", presignRequest.route());
    assertEquals(uploadId, presignRequest.uploadId());
    assertEquals(expectedClaims.key(), presignRequest.key());
    assertEquals(128, presignRequest.size());
    assertEquals("image/png", presignRequest.contentType());
    assertEquals("Avatar.PNG", presignRequest.originalFilename());
    assertEquals("token-1", presignRequest.completionToken());
  }

  @Test
  void returnsPresignedPostFieldsForPostTargets() throws Exception {
    storageProvider.presignAsPost(
        Map.of(
            "key",
            "user-avatar/2026/12/upload-id.png",
            "policy",
            "base64-policy",
            "x-amz-signature",
            "signature-value"));

    MvcResult result =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/presign")
                    .contentType(MediaType.APPLICATION_JSON)
                    .principal(() -> "user-1")
                    .content(
                        "{\"files\":[{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"}]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.uploads[0].method").value("POST"))
            .andExpect(jsonPath("$.uploads[0].headers").isEmpty())
            .andExpect(
                jsonPath("$.uploads[0].fields.key").value("user-avatar/2026/12/upload-id.png"))
            .andExpect(jsonPath("$.uploads[0].fields.policy").value("base64-policy"))
            .andExpect(jsonPath("$.uploads[0].fields['x-amz-signature']").value("signature-value"))
            .andReturn();

    Map<String, Object> upload = firstUpload(readJson(result));
    assertEquals(
        Map.of(
            "key",
            "user-avatar/2026/12/upload-id.png",
            "policy",
            "base64-policy",
            "x-amz-signature",
            "signature-value"),
        upload.get("fields"));
  }

  @Test
  void presignsEveryFileInBatchWithDistinctTargetsAndOneMiddlewareCall() throws Exception {
    Map<String, Object> body =
        successfulPresign(
            "user-avatar",
            "{\"files\":["
                + "{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"},"
                + "{\"name\":\"photo.jpg\",\"size\":256,\"type\":\"image/jpeg\"}"
                + "]}");

    List<Object> uploads = list(body.get("uploads"));
    assertEquals(2, uploads.size());
    Map<String, Object> first = map(uploads.get(0));
    Map<String, Object> second = map(uploads.get(1));
    String firstId = (String) first.get("uploadId");
    String secondId = (String) second.get("uploadId");
    assertNotNull(firstId);
    assertNotNull(secondId);
    assertNotEquals(firstId, secondId);
    assertEquals("token-1", first.get("token"));
    assertEquals("token-2", second.get("token"));

    assertEquals(1, router.middlewareCalls.get());
    assertEquals(2, router.seenFiles.size());
    assertEquals(2, tokenService.issued.size());
    assertEquals(
        "user-avatar/2026/12/" + firstId + ".png", tokenService.issued.get(0).claims().key());
    assertEquals(
        "user-avatar/2026/12/" + secondId + ".jpg", tokenService.issued.get(1).claims().key());
    assertEquals(tokenService.issued.get(0).metadata(), tokenService.issued.get(1).metadata());
    assertEquals(2, storageProvider.presignRequests.size());
  }

  @Test
  void middlewareCanRequireAnAuthenticatedPrincipal() throws Exception {
    router.requirePrincipal = true;

    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"}]}")
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()))
        .andExpect(
            jsonPath("$.detail").value("Authentication is required to use this upload route"));
    assertEquals(1, router.middlewareCalls.get());
    assertTrue(tokenService.issued.isEmpty());
    assertTrue(storageProvider.presignRequests.isEmpty());

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/presign")
                .contentType(MediaType.APPLICATION_JSON)
                .principal(() -> "user-7")
                .content(
                    "{\"files\":[{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"}]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.uploads.length()").value(1));
    assertEquals("user-7", tokenService.issued.get(0).claims().principalId());
  }

  @Test
  void mapsMiddlewareForbiddenAndUnexpectedFailures() throws Exception {
    router.middlewareForbidden = true;
    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"}]}")
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("FORBIDDEN"))
        .andExpect(jsonPath("$.title").value("Forbidden"))
        .andExpect(jsonPath("$.detail").value("Upload is forbidden"))
        .andExpect(jsonPath("$.route").value("user-avatar"));

    router.middlewareForbidden = false;
    router.middlewareFailure = true;
    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"}]}")
        .andExpect(status().isInternalServerError())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.title").value("Internal server error"))
        .andExpect(
            jsonPath("$.detail").value("An unexpected error occurred while processing the upload"))
        .andExpect(content().string(not(containsString("boom internal"))));
    assertTrue(tokenService.issued.isEmpty());
    assertTrue(storageProvider.presignRequests.isEmpty());
  }

  @Test
  void rejectsEmptyAndMissingFiles() throws Exception {
    presignRequest("user-avatar", "{}")
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.title").value("Invalid upload request"))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("At least one file is required"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()))
        .andExpect(jsonPath("$.instance").value("/api/uploads/user-avatar/presign"));

    presignRequest("user-avatar", "{\"files\":[]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"));

    presignRequest("user-avatar", "{\"files\":[null]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Each file must be a JSON object"));

    presignRequest("user-avatar", "{\"files\":\"avatar.png\"}")
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Request body is missing or is not valid JSON"));

    mockMvc
        .perform(post("/api/uploads/user-avatar/presign").contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Request body is missing or is not valid JSON"));

    assertEquals(0, router.middlewareCalls.get());
    assertTrue(tokenService.issued.isEmpty());
  }

  @Test
  void validatesEveryDeclaredSizeBeforeCheckingAllowedTypes() throws Exception {
    presignRequest(
            "user-avatar",
            "{\"files\":["
                + "{\"name\":\"doc.pdf\",\"size\":10,\"type\":\"application/pdf\"},"
                + "{\"name\":\"big.png\",\"size\":5242881,\"type\":\"image/png\"}"
                + "]}")
        .andExpect(status().isContentTooLarge())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"))
        .andExpect(jsonPath("$.detail").value("big.png exceeds the 5242880 byte route limit"));
    assertEquals(0, router.middlewareCalls.get());
    assertTrue(tokenService.issued.isEmpty());
  }

  @Test
  void rejectsBatchesAboveTheFileCountBeforeCheckingFileSizes() throws Exception {
    presignRequest(
            "user-avatar",
            "{\"files\":["
                + "{\"name\":\"huge.png\",\"size\":999999999,\"type\":\"application/pdf\"},"
                + "{\"name\":\"b.png\",\"size\":1,\"type\":\"image/png\"},"
                + "{\"name\":\"c.png\",\"size\":1,\"type\":\"image/png\"}"
                + "]}")
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("FILE_COUNT_EXCEEDED"))
        .andExpect(jsonPath("$.title").value("Too many files"))
        .andExpect(jsonPath("$.detail").value("A batch may contain at most 2 file(s)"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));
    assertEquals(0, router.middlewareCalls.get());
  }

  @Test
  void rejectsOversizedFilesAndNonPositiveSizes() throws Exception {
    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"big.png\",\"size\":5242881,\"type\":\"image/png\"}]}")
        .andExpect(status().isContentTooLarge())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"))
        .andExpect(jsonPath("$.title").value("File too large"))
        .andExpect(jsonPath("$.detail").value("big.png exceeds the 5242880 byte route limit"));

    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"empty.png\",\"size\":0,\"type\":\"image/png\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Each file must declare a positive size"));

    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"negative.png\",\"size\":-1,\"type\":\"image/png\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Each file must declare a positive size"));

    presignRequest("user-avatar", "{\"files\":[{\"name\":\"none.png\",\"type\":\"image/png\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"));

    presignRequest(
            "user-avatar", "{\"files\":[{\"name\":\" \",\"size\":10,\"type\":\"image/png\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Each file must have a non-blank name"));

    presignRequest("user-avatar", "{\"files\":[{\"size\":10,\"type\":\"image/png\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Each file must have a non-blank name"));

    assertEquals(0, router.middlewareCalls.get());
  }

  @Test
  void rejectsDisallowedAndMalformedDeclaredTypes() throws Exception {
    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"doc.pdf\",\"size\":10,\"type\":\"application/pdf\"}]}")
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TYPE_NOT_ALLOWED"))
        .andExpect(jsonPath("$.title").value("File type not allowed"))
        .andExpect(
            jsonPath("$.detail")
                .value("Content type 'application/pdf' is not allowed for this route"));

    presignRequest(
            "user-avatar", "{\"files\":[{\"name\":\"a.png\",\"size\":10,\"type\":\"image/*\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"));

    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"a.png\",\"size\":10,\"type\":\"image/png; charset=utf-8\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"));

    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"a.png\",\"size\":10,\"type\":\"not a media type\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"));

    assertEquals(0, router.middlewareCalls.get());
    assertTrue(tokenService.issued.isEmpty());
  }

  @Test
  void rejectsMalformedJsonAndUnsupportedRequestContentType() throws Exception {
    mockMvc
        .perform(
            post("/api/uploads/user-avatar/presign")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/presign")
                .contentType(MediaType.TEXT_PLAIN)
                .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.detail").value("Content-Type must be application/json"));
    assertEquals(0, router.middlewareCalls.get());
  }

  @Test
  void returnsRouteNotFoundForUnknownPresignRoute() throws Exception {
    presignRequest(
            "missing", "{\"files\":[{\"name\":\"a.png\",\"size\":1,\"type\":\"image/png\"}]}")
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("ROUTE_NOT_FOUND"))
        .andExpect(jsonPath("$.route").value("missing"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()))
        .andExpect(jsonPath("$.instance").value("/api/uploads/missing/presign"));
    assertEquals(0, router.middlewareCalls.get());
  }

  @Test
  void mapsOversizedMiddlewareMetadataToInvalidRequest() throws Exception {
    presignRequest(
            "big-meta",
            "{\"files\":[{\"name\":\"big.bin\",\"size\":10,\"type\":\"application/octet-stream\"}]}")
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("Upload metadata exceeds the 4096 byte limit"))
        .andExpect(jsonPath("$.route").value("big-meta"));
    assertEquals(1, router.middlewareCalls.get());
    assertTrue(tokenService.issued.isEmpty());
    assertTrue(storageProvider.presignRequests.isEmpty());
  }

  @Test
  void mapsStoragePresignFailureToStorageErrorWithoutLeakingDetails() throws Exception {
    storageProvider.presignFailure = new StorageException("Storage service is unavailable");

    presignRequest(
            "user-avatar",
            "{\"files\":[{\"name\":\"avatar.png\",\"size\":128,\"type\":\"image/png\"}]}")
        .andExpect(status().isBadGateway())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("STORAGE_ERROR"))
        .andExpect(jsonPath("$.title").value("Storage error"))
        .andExpect(jsonPath("$.detail").value("Storage service is unavailable"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()))
        .andExpect(content().string(not(containsString("token-1"))));
    assertEquals(1, storageProvider.presignRequests.size());
  }

  @Test
  void completesVerifiedUploadAndReturnsTypedServerData() throws Exception {
    MvcResult presignResult =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/presign")
                    .contentType(MediaType.APPLICATION_JSON)
                    .principal(() -> "user-1")
                    .content(
                        "{\"files\":[{\"name\":\"Avatar.PNG\",\"size\":128,\"type\":\"image/png\"}]}"))
            .andExpect(status().isOk())
            .andReturn();
    Map<String, Object> upload = firstUpload(readJson(presignResult));
    String uploadId = (String) upload.get("uploadId");
    String token = (String) upload.get("token");
    String key = tokenService.issued.get(0).claims().key();
    storageProvider.put(key, 128, "image/png", "\"etag-1\"", "https://cdn.test/" + key);

    mockMvc
        .perform(completeRequest("user-avatar", token, uploadId))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.uploadId").value(uploadId))
        .andExpect(jsonPath("$.file.key").value(key))
        .andExpect(jsonPath("$.file.originalFilename").value("Avatar.PNG"))
        .andExpect(jsonPath("$.file.size").value(128))
        .andExpect(jsonPath("$.file.contentType").value("image/png"))
        .andExpect(jsonPath("$.file.etag").value("\"etag-1\""))
        .andExpect(jsonPath("$.file.publicUrl").value("https://cdn.test/" + key))
        .andExpect(jsonPath("$.serverData.key").value(key))
        .andExpect(jsonPath("$.serverData.userId").value("user-1"))
        .andExpect(jsonPath("$.serverData.publicUrl").value("https://cdn.test/" + key))
        .andExpect(content().string(not(containsString(token))));

    assertEquals(1, router.completeCalls.get());
    assertEquals(key, router.seenCompletedFile.key());
    assertEquals(128, router.seenCompletedFile.size());
    assertEquals("image/png", router.seenCompletedFile.contentType());
    assertEquals("Avatar.PNG", router.seenCompletedFile.originalFilename());
    assertEquals("\"etag-1\"", router.seenCompletedFile.etag());
    assertEquals(Optional.of("https://cdn.test/" + key), router.seenCompletedFile.publicUrl());
    assertEquals(new AvatarMeta("user-1", "avatar-note"), router.seenCompletedMetadata);

    assertEquals(1, tokenService.verified.size());
    VerifyCall verify = tokenService.verified.get(0);
    assertEquals(token, verify.token());
    assertEquals("user-avatar", verify.expectedRoute());
    assertEquals(AvatarMeta.class, verify.metadataType());
  }

  @Test
  void completesVoidRouteWithoutOptionalFileFieldsOrServerData() throws Exception {
    Map<String, Object> body =
        successfulPresign(
            "document",
            "{\"files\":[{\"name\":\"report.pdf\",\"size\":64,\"type\":\"application/pdf\"}]}");
    Map<String, Object> upload = firstUpload(body);
    String uploadId = (String) upload.get("uploadId");
    String token = (String) upload.get("token");
    UploadTokenClaims claims = tokenService.issued.get(0).claims();
    assertEquals("document/2026/12/" + uploadId + ".pdf", claims.key());
    assertNull(claims.principalId());
    assertNull(tokenService.issued.get(0).metadata());
    storageProvider.put(claims.key(), 64, "application/pdf", null, null);

    mockMvc
        .perform(completeRequest("document", token, uploadId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.uploadId").value(uploadId))
        .andExpect(jsonPath("$.file.key").value(claims.key()))
        .andExpect(jsonPath("$.file.originalFilename").value("report.pdf"))
        .andExpect(jsonPath("$.file.size").value(64))
        .andExpect(jsonPath("$.file.contentType").value("application/pdf"))
        .andExpect(jsonPath("$.file.etag").doesNotExist())
        .andExpect(jsonPath("$.file.publicUrl").doesNotExist())
        .andExpect(jsonPath("$.serverData").doesNotExist());

    assertEquals(1, router.completeCalls.get());
    assertNull(router.seenCompletedMetadata);
    VerifyCall verify = tokenService.verified.get(0);
    assertEquals("document", verify.expectedRoute());
    assertEquals(Void.class, verify.metadataType());
  }

  @Test
  void rejectsUnknownRouteOnCompleteBeforeTokenVerification() throws Exception {
    mockMvc
        .perform(
            post("/api/uploads/missing/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer token-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"upload-1\"}"))
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("ROUTE_NOT_FOUND"))
        .andExpect(jsonPath("$.route").value("missing"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));

    mockMvc
        .perform(
            post("/api/uploads/missing/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("ROUTE_NOT_FOUND"))
        .andExpect(jsonPath("$.route").value("missing"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));
    assertTrue(tokenService.verified.isEmpty());
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsMissingMalformedAndExpiredTokens() throws Exception {
    UploadFixture fixture = presignAvatar(128);

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"" + fixture.uploadId() + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"))
        .andExpect(jsonPath("$.title").value("Invalid completion token"))
        .andExpect(jsonPath("$.detail").value("Completion token is missing"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Basic abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"" + fixture.uploadId() + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"));

    mockMvc
        .perform(completeRequest("user-avatar", "invalid-token", fixture.uploadId()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"));

    tokenService.expire(fixture.token());
    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isGone())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TOKEN_EXPIRED"))
        .andExpect(jsonPath("$.title").value("Completion token expired"))
        .andExpect(jsonPath("$.detail").value("Completion token has expired"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsTokenIssuedForAnotherRoute() throws Exception {
    UploadFixture fixture = presignAvatar(128);

    mockMvc
        .perform(completeRequest("document", fixture.token(), fixture.uploadId()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"))
        .andExpect(jsonPath("$.detail").value("Completion token does not belong to this route"))
        .andExpect(jsonPath("$.route").value("document"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));
    assertEquals(1, tokenService.verified.size());
    assertEquals("document", tokenService.verified.get(0).expectedRoute());
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsUploadIdThatDoesNotMatchTheToken() throws Exception {
    UploadFixture fixture = presignAvatar(128);

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), "other-upload-id"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"))
        .andExpect(jsonPath("$.detail").value("Completion token does not belong to this upload"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value("other-upload-id"));
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsMissingBlankAndMalformedCompleteRequestBodies() throws Exception {
    UploadFixture fixture = presignAvatar(128);

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + fixture.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.detail").value("uploadId is required"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + fixture.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"   \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"));

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + fixture.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INVALID_UPLOAD_REQUEST"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));
    assertEquals(2, tokenService.verified.size());

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"))
        .andExpect(jsonPath("$.detail").value("Completion token is missing"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(nullValue()));
    assertEquals(2, tokenService.verified.size());
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void returnsConflictWhenUploadedObjectHasNotArrived() throws Exception {
    UploadFixture fixture = presignAvatar(128);

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isConflict())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(409))
        .andExpect(jsonPath("$.code").value("UPLOAD_NOT_FOUND"))
        .andExpect(jsonPath("$.title").value("Upload not found"))
        .andExpect(jsonPath("$.detail").value("Uploaded object was not found in storage"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));
    assertTrue(storageProvider.deletedKeys.isEmpty());
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsAndDeletesObjectWithMismatchedSize() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 129, "image/png", "\"etag\"", null);

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(422))
        .andExpect(jsonPath("$.code").value("SIZE_MISMATCH"))
        .andExpect(jsonPath("$.title").value("File size mismatch"))
        .andExpect(
            jsonPath("$.detail").value("Uploaded file size does not match the declared size"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));

    assertEquals(List.of(fixture.key()), storageProvider.deletedKeys);
    assertFalse(storageProvider.objects.containsKey(fixture.key()));
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsAndDeletesObjectWithMismatchedContentType() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 128, "image/jpeg", "\"etag\"", null);

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("CONTENT_TYPE_MISMATCH"))
        .andExpect(jsonPath("$.title").value("File type mismatch"))
        .andExpect(
            jsonPath("$.detail").value("Uploaded file type does not match the declared type"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));

    assertEquals(List.of(fixture.key()), storageProvider.deletedKeys);
    assertFalse(storageProvider.objects.containsKey(fixture.key()));
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void rejectsAndDeletesObjectWithMismatchedMagicBytes() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 128, "image/png", "\"etag\"", null);
    storageProvider.putPrefix(fixture.key(), "<html>not a png</html>".getBytes());

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("CONTENT_TYPE_MISMATCH"))
        .andExpect(jsonPath("$.title").value("File type mismatch"))
        .andExpect(
            jsonPath("$.detail").value("Uploaded file contents do not match the declared type"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));

    assertEquals(List.of(fixture.key()), storageProvider.deletedKeys);
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void acceptsObjectWhoseMagicBytesMatchDeclaredType() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 128, "image/png", "\"etag\"", null);
    storageProvider.putPrefix(
        fixture.key(), new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));

    assertEquals(1, router.completeCalls.get());
    assertTrue(storageProvider.deletedKeys.isEmpty());
  }

  @Test
  void skipsMagicByteValidationWhenDisabled() throws Exception {
    mockMvc =
        MockMvcBuilders.standaloneSetup(
                new FileRouteController(registry, storageProvider, tokenService, false, CLOCK))
            .addPlaceholderValue("fileroute.base-path", "/api/uploads")
            .build();
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 128, "image/png", "\"etag\"", null);
    storageProvider.putPrefix(fixture.key(), "not-a-png".getBytes());

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isOk());

    assertEquals(1, router.completeCalls.get());
    assertTrue(storageProvider.deletedKeys.isEmpty());
  }

  @Test
  void stillReturnsMismatchWhenBestEffortDeleteFails() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 129, "image/png", "\"etag\"", null);
    storageProvider.deleteFailure = new StorageException("Delete failed");

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("SIZE_MISMATCH"));
    assertTrue(storageProvider.objects.containsKey(fixture.key()));
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void mapsStorageStatFailureToStorageError() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.statFailure = new StorageException("Storage backend unavailable");

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isBadGateway())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("STORAGE_ERROR"))
        .andExpect(jsonPath("$.title").value("Storage error"))
        .andExpect(jsonPath("$.detail").value("Storage backend unavailable"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));
    assertEquals(0, router.completeCalls.get());
  }

  @Test
  void mapsCallbackFileRouteExceptionAndKeepsObjectForRetry() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 128, "image/png", "\"etag\"", null);
    router.completeForbidden = true;

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("FORBIDDEN"))
        .andExpect(jsonPath("$.detail").value("Completion forbidden"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()));
    assertEquals(1, router.completeCalls.get());
    assertTrue(storageProvider.objects.containsKey(fixture.key()));
  }

  @Test
  void callbackFailureCanBeRetriedWithoutReuploading() throws Exception {
    UploadFixture fixture = presignAvatar(128);
    storageProvider.put(fixture.key(), 128, "image/png", "\"etag\"", null);
    router.completeFailure = true;

    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isInternalServerError())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.title").value("Internal server error"))
        .andExpect(
            jsonPath("$.detail").value("An unexpected error occurred while processing the upload"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()))
        .andExpect(content().string(not(containsString("internal callback secret"))));
    assertEquals(1, router.completeCalls.get());
    assertTrue(storageProvider.objects.containsKey(fixture.key()));
    assertTrue(storageProvider.deletedKeys.isEmpty());

    router.completeFailure = false;
    mockMvc
        .perform(completeRequest("user-avatar", fixture.token(), fixture.uploadId()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.uploadId").value(fixture.uploadId()))
        .andExpect(jsonPath("$.serverData.key").value(fixture.key()));
    assertEquals(2, router.completeCalls.get());
  }

  private ResultActions presignRequest(String slug, String body) throws Exception {
    return mockMvc.perform(
        post("/api/uploads/{slug}/presign", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private Map<String, Object> successfulPresign(String slug, String body) throws Exception {
    MvcResult result = presignRequest(slug, body).andExpect(status().isOk()).andReturn();
    return readJson(result);
  }

  private UploadFixture presignAvatar(long size) throws Exception {
    MvcResult result =
        presignRequest(
                "user-avatar",
                "{\"files\":[{\"name\":\"avatar.png\",\"size\":"
                    + size
                    + ",\"type\":\"image/png\"}]}")
            .andExpect(status().isOk())
            .andReturn();
    Map<String, Object> upload = firstUpload(readJson(result));
    UploadTokenClaims claims = tokenService.issued.get(tokenService.issued.size() - 1).claims();
    return new UploadFixture(claims.uploadId(), (String) upload.get("token"), claims.key());
  }

  private static MockHttpServletRequestBuilder completeRequest(
      String slug, String token, String uploadId) {
    return post("/api/uploads/{slug}/complete", slug)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"uploadId\":\"" + uploadId + "\"}");
  }

  private Map<String, Object> readJson(MvcResult result) throws Exception {
    return jsonMapper.readValue(
        result.getResponse().getContentAsByteArray(), new TypeReference<Map<String, Object>>() {});
  }

  private static Map<String, Object> firstUpload(Map<String, Object> presignResponse) {
    return map(list(presignResponse.get("uploads")).get(0));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object value) {
    return (List<Object>) value;
  }

  private record UploadFixture(String uploadId, String token, String key) {}

  private record IssueCall(UploadTokenClaims claims, Object metadata) {}

  private record VerifyCall(String token, String expectedRoute, Type metadataType) {}

  private static final class FakeTokenService implements UploadTokenService {

    private final List<IssueCall> issued = new ArrayList<>();
    private final List<VerifyCall> verified = new ArrayList<>();
    private final Map<String, UploadToken> tokens = new HashMap<>();
    private final Set<String> expiredTokens = new HashSet<>();
    private int sequence;

    @Override
    public String issue(UploadTokenClaims claims, Object metadata) {
      if (metadata instanceof BigMeta big && big.value().length() > 4096) {
        throw new UploadMetadataTooLargeException(4096);
      }
      String token = "token-" + (++sequence);
      issued.add(new IssueCall(claims, metadata));
      tokens.put(token, new UploadToken(claims, metadata));
      return token;
    }

    @Override
    public UploadToken verify(String token, String expectedRoute, Type metadataType) {
      verified.add(new VerifyCall(token, expectedRoute, metadataType));
      if ("invalid-token".equals(token)) {
        throw new UploadTokenInvalidException();
      }
      UploadToken stored = tokens.get(token);
      if (stored == null) {
        throw new UploadTokenInvalidException("Completion token is malformed");
      }
      if (expiredTokens.contains(token)) {
        throw new UploadTokenExpiredException();
      }
      if (!stored.claims().route().equals(expectedRoute)) {
        throw new UploadTokenInvalidException("Completion token does not belong to this route");
      }
      Object metadata =
          metadataType == Void.class || metadataType == void.class ? null : stored.metadata();
      return new UploadToken(stored.claims(), metadata);
    }

    void expire(String token) {
      expiredTokens.add(token);
    }
  }

  private static final class FakeStorageProvider implements StorageProvider {

    private final List<PresignRequest> presignRequests = new ArrayList<>();
    private final Map<String, StorageObject> objects = new LinkedHashMap<>();
    private final Map<String, byte[]> prefixes = new HashMap<>();
    private final List<String> deletedKeys = new ArrayList<>();
    private RuntimeException presignFailure;
    private RuntimeException statFailure;
    private RuntimeException deleteFailure;
    private Map<String, String> postFields;

    @Override
    public PresignedUpload presign(PresignRequest request) {
      presignRequests.add(request);
      if (presignFailure != null) {
        throw presignFailure;
      }
      if (postFields != null) {
        return new PresignedUpload(
            URI.create("https://storage.test/post/" + request.uploadId()),
            "POST",
            Map.of(),
            NOW.plus(Duration.ofMinutes(15)),
            postFields);
      }
      Map<String, String> headers = new LinkedHashMap<>();
      headers.put(HttpHeaders.CONTENT_TYPE, request.contentType());
      headers.put("X-Signed-Header", "signed-value");
      return new PresignedUpload(
          URI.create("https://storage.test/upload/" + request.uploadId()),
          "PUT",
          headers,
          NOW.plus(Duration.ofMinutes(15)));
    }

    void presignAsPost(Map<String, String> fields) {
      this.postFields = fields;
    }

    @Override
    public Optional<StorageObject> stat(String key) {
      if (statFailure != null) {
        throw statFailure;
      }
      return Optional.ofNullable(objects.get(key));
    }

    @Override
    public void delete(String key) {
      if (deleteFailure != null) {
        throw deleteFailure;
      }
      deletedKeys.add(key);
      objects.remove(key);
    }

    @Override
    public Optional<byte[]> readPrefix(String key, int maxBytes) {
      byte[] prefix = prefixes.get(key);
      if (prefix == null) {
        return Optional.empty();
      }
      return Optional.of(
          prefix.length > maxBytes ? java.util.Arrays.copyOf(prefix, maxBytes) : prefix);
    }

    void put(String key, long size, String contentType, String etag, String publicUrl) {
      objects.put(key, new StorageObject(key, size, contentType, etag, publicUrl));
    }

    void putPrefix(String key, byte[] bytes) {
      prefixes.put(key, bytes);
    }
  }

  @FileRouter
  static class TestRouter {

    private final AtomicInteger middlewareCalls = new AtomicInteger();
    private final AtomicInteger completeCalls = new AtomicInteger();
    private volatile List<UploadFile> seenFiles;
    private volatile UploadPrincipal seenPrincipal;
    private volatile String seenHeader;
    private volatile UploadRoute seenRoute;
    private volatile StoredFile seenCompletedFile;
    private volatile Object seenCompletedMetadata;
    private volatile boolean requirePrincipal;
    private volatile boolean middlewareUnauthorized;
    private volatile boolean middlewareForbidden;
    private volatile boolean middlewareFailure;
    private volatile boolean completeForbidden;
    private volatile boolean completeFailure;

    @FileRoute(
        slug = "user-avatar",
        description = "User profile avatar",
        maxSize = "5MB",
        maxFiles = 2,
        allowedTypes = {"image/jpeg", "image/png", "image/webp"})
    public FileRouteHandler<AvatarMeta, AvatarResult> avatarUpload() {
      return new FileRouteHandler<>(
          context -> {
            middlewareCalls.incrementAndGet();
            seenRoute = context.route();
            seenFiles = context.files();
            seenPrincipal = context.principal().orElse(null);
            seenHeader = context.request().getHeader("X-Test");
            if (requirePrincipal) {
              context.requirePrincipal();
            }
            if (middlewareUnauthorized) {
              throw new UploadUnauthorizedException("Sign in first");
            }
            if (middlewareForbidden) {
              throw new UploadForbiddenException("Upload is forbidden");
            }
            if (middlewareFailure) {
              throw new IllegalStateException("boom internal");
            }
            String userId = context.principal().map(UploadPrincipal::id).orElse("anonymous");
            return new AvatarMeta(userId, "avatar-note");
          },
          (file, metadata) -> {
            completeCalls.incrementAndGet();
            seenCompletedFile = file;
            seenCompletedMetadata = metadata;
            if (completeForbidden) {
              throw new UploadForbiddenException("Completion forbidden");
            }
            if (completeFailure) {
              throw new IllegalStateException("internal callback secret");
            }
            return new AvatarResult(file.key(), metadata.userId(), file.publicUrl().orElse(null));
          });
    }

    @FileRoute(slug = "document")
    public FileRouteHandler<Void, Void> documentUpload() {
      return new FileRouteHandler<>(
          context -> {
            middlewareCalls.incrementAndGet();
            return null;
          },
          (file, metadata) -> {
            completeCalls.incrementAndGet();
            seenCompletedFile = file;
            seenCompletedMetadata = metadata;
            return null;
          });
    }

    @FileRoute(slug = "big-meta", maxSize = "1MB")
    public FileRouteHandler<BigMeta, Void> bigMetaUpload() {
      return new FileRouteHandler<>(
          context -> {
            middlewareCalls.incrementAndGet();
            return new BigMeta("x".repeat(5000));
          },
          (file, metadata) -> null);
    }
  }

  record AvatarMeta(String userId, String note) {}

  record AvatarResult(String key, String userId, String publicUrl) {}

  record BigMeta(String value) {}
}
