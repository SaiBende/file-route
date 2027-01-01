package io.github.saibende.fileroute.internal.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.saibende.fileroute.UploadTokenInvalidException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.token.JwtUploadTokenService;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.UploadTokenClaims;
import io.github.saibende.fileroute.spi.UploadTokenService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class LocalStorageControllerTest {

  private static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String SECRET = "0123456789abcdef0123456789abcdef";
  private static final String ROUTE = "user-avatar";
  private static final String UPLOAD_ID = "01J8Z3K4M5N6P7Q8R9S0T1U2V3";
  private static final String KEY = ROUTE + "/2026/12/" + UPLOAD_ID + ".png";

  @TempDir Path tempDir;

  private FileRouteProperties properties;
  private LocalStorageProvider provider;
  private UploadTokenService tokenService;
  private LocalStorageController controller;

  @BeforeEach
  void setUp() {
    properties = new FileRouteProperties();
    properties.setBasePath("/api/uploads");
    properties.setSigningSecret(SECRET);
    properties.setUploadUrlTtl(Duration.ofMinutes(15));
    properties.getLocal().setRoot(tempDir.resolve("uploads"));
    properties.getLocal().setServeFiles(true);

    provider = new LocalStorageProvider(properties, CLOCK);
    tokenService = new JwtUploadTokenService(properties);
    controller = new LocalStorageController(provider, tokenService, true);
  }

  @Test
  void storesUploadWithCompletionToken() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");

    ResponseEntity<Void> response =
        controller.upload(
            ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png"));

    assertEquals(HttpStatus.OK, response.getStatusCode());
    StorageObject object = provider.stat(KEY).orElseThrow();
    assertEquals(bytes.length, object.size());
    assertEquals("image/png", object.contentType());
  }

  @Test
  void rejectsMissingToken() {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);

    assertThrows(
        UploadTokenInvalidException.class,
        () -> controller.upload(ROUTE, UPLOAD_ID, null, "image/png", request(bytes, "image/png")));
  }

  @Test
  void rejectsTokenForAnotherRoute() {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");

    assertThrows(
        UploadTokenInvalidException.class,
        () ->
            controller.upload(
                "other-route",
                UPLOAD_ID,
                "Bearer " + token,
                "image/png",
                request(bytes, "image/png")));
  }

  @Test
  void rejectsTokenForAnotherUploadId() {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");

    assertThrows(
        UploadTokenInvalidException.class,
        () ->
            controller.upload(
                ROUTE,
                "01J8Z3K4M5N6P7Q8R9S0T1U2V4",
                "Bearer " + token,
                "image/png",
                request(bytes, "image/png")));
  }

  @Test
  void rejectsContentTypeThatDoesNotMatchTheToken() {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");

    assertThrows(
        LocalContentTypeMismatchException.class,
        () ->
            controller.upload(
                ROUTE, UPLOAD_ID, "Bearer " + token, "text/plain", request(bytes, "text/plain")));
  }

  @Test
  void rejectsBodyLongerThanTheToken() {
    byte[] bytes = new byte[10];
    String token = token(5, "image/png");

    assertThrows(
        LocalUploadTooLargeException.class,
        () ->
            controller.upload(
                ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png")));
  }

  @Test
  void rejectsBodyShorterThanTheToken() {
    byte[] bytes = new byte[3];
    String token = token(10, "image/png");

    assertThrows(
        LocalUploadSizeMismatchException.class,
        () ->
            controller.upload(
                ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png")));
  }

  @Test
  void servesStoredFile() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");
    controller.upload(
        ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png"));

    ResponseEntity<Resource> response = controller.serve("/" + KEY);

    assertEquals(HttpStatus.OK, response.getStatusCode());
    assertEquals(MediaType.IMAGE_PNG, response.getHeaders().getContentType());
    assertEquals(bytes.length, response.getHeaders().getContentLength());
    assertArrayEquals(bytes, response.getBody().getContentAsByteArray());
    assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
  }

  @Test
  void returnsNotFoundWhenServingIsDisabled() {
    LocalStorageController disabled = new LocalStorageController(provider, tokenService, false);

    assertEquals(HttpStatus.NOT_FOUND, disabled.serve("/" + KEY).getStatusCode());
  }

  @Test
  void returnsNotFoundForMissingFile() {
    assertEquals(HttpStatus.NOT_FOUND, controller.serve("/" + KEY).getStatusCode());
  }

  @Test
  void returnsNotFoundForTraversalAttempts() {
    assertEquals(HttpStatus.NOT_FOUND, controller.serve("/../outside.txt").getStatusCode());
  }

  @Test
  void acceptsUploadThroughMvc() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");

    mockMvc()
        .perform(
            put("/api/uploads/local/{route}/{uploadId}", ROUTE, UPLOAD_ID)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.IMAGE_PNG)
                .content(bytes))
        .andExpect(status().isOk());

    assertEquals(bytes.length, provider.stat(KEY).orElseThrow().size());
  }

  @Test
  void returnsProblemDetailForRejectedUpload() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);

    mockMvc()
        .perform(
            put("/api/uploads/local/{route}/{uploadId}", ROUTE, UPLOAD_ID)
                .contentType(MediaType.IMAGE_PNG)
                .content(bytes))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("TOKEN_INVALID"));
  }

  @Test
  void servesStoredFileThroughMvc() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");
    controller.upload(
        ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png"));

    mockMvc()
        .perform(get("/api/uploads/files/" + KEY))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.IMAGE_PNG))
        .andExpect(content().bytes(bytes));
  }

  @Test
  void servesSignedDownloadThroughMvcEvenWhenPublicServingIsDisabled() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");
    controller.upload(
        ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png"));
    PresignedDownload download = provider.presignDownload(KEY, Duration.ofMinutes(5));

    mockMvc()
        .perform(get(download.url().toString()))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(content().contentType(MediaType.IMAGE_PNG))
        .andExpect(content().bytes(bytes));

    LocalStorageController privateOnly = new LocalStorageController(provider, tokenService, false);
    MockMvc privateMvc =
        MockMvcBuilders.standaloneSetup(privateOnly)
            .addPlaceholderValue("fileroute.base-path", "/api/uploads")
            .build();

    privateMvc.perform(get("/api/uploads/files/" + KEY)).andExpect(status().isNotFound());
    privateMvc
        .perform(get(download.url().toString()))
        .andExpect(status().isOk())
        .andExpect(content().bytes(bytes));
  }

  @Test
  void rejectsTamperedExpiredAndMissingLocalDownloadLinks() throws Exception {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String token = token(bytes.length, "image/png");
    controller.upload(
        ROUTE, UPLOAD_ID, "Bearer " + token, "image/png", request(bytes, "image/png"));
    PresignedDownload download = provider.presignDownload(KEY, Duration.ofMinutes(5));
    String url = download.url().toString();

    mockMvc()
        .perform(get(url.replace("&signature=", "&signature=0")))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("DOWNLOAD_LINK_INVALID"));

    mockMvc()
        .perform(get("/api/uploads/local/download/" + KEY))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("DOWNLOAD_LINK_INVALID"));

    mockMvc()
        .perform(get("/api/uploads/local/download/" + KEY + "?expires=1&signature=bad"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("DOWNLOAD_LINK_INVALID"));

    LocalStorageProvider expiredProvider =
        new LocalStorageProvider(
            properties, Clock.fixed(NOW.plus(Duration.ofMinutes(5)), ZoneOffset.UTC));
    LocalStorageController expiredController =
        new LocalStorageController(expiredProvider, tokenService, true);
    MockMvc expiredMvc =
        MockMvcBuilders.standaloneSetup(expiredController)
            .addPlaceholderValue("fileroute.base-path", "/api/uploads")
            .build();

    expiredMvc
        .perform(get(url))
        .andExpect(status().isGone())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("DOWNLOAD_LINK_EXPIRED"));

    PresignedDownload missing =
        provider.presignDownload("user-avatar/2026/12/missing.png", Duration.ofMinutes(5));
    mockMvc().perform(get(missing.url().toString())).andExpect(status().isNotFound());
  }

  @Test
  void mapsLocalErrorsToProblemDetails() {
    ResponseEntity<ProblemDetail> tooLarge =
        controller.handleTooLarge(new LocalUploadTooLargeException(10));
    assertEquals(HttpStatus.CONTENT_TOO_LARGE, tooLarge.getStatusCode());
    assertEquals(MediaType.APPLICATION_PROBLEM_JSON, tooLarge.getHeaders().getContentType());
    assertEquals("FILE_TOO_LARGE", tooLarge.getBody().getProperties().get("code"));

    ResponseEntity<ProblemDetail> mismatch =
        controller.handleSizeMismatch(new LocalUploadSizeMismatchException(10, 3));
    assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, mismatch.getStatusCode());
    assertEquals("SIZE_MISMATCH", mismatch.getBody().getProperties().get("code"));

    ResponseEntity<ProblemDetail> invalidToken =
        controller.handleInvalidToken(new UploadTokenInvalidException());
    assertEquals(HttpStatus.UNAUTHORIZED, invalidToken.getStatusCode());
    assertEquals("TOKEN_INVALID", invalidToken.getBody().getProperties().get("code"));
  }

  private MockMvc mockMvc() {
    return MockMvcBuilders.standaloneSetup(controller)
        .addPlaceholderValue("fileroute.base-path", "/api/uploads")
        .build();
  }

  private String token(long size, String contentType) {
    return tokenService.issue(
        new UploadTokenClaims(ROUTE, UPLOAD_ID, KEY, size, contentType, "avatar.png", null), null);
  }

  private static MockHttpServletRequest request(byte[] body, String contentType) {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setContent(body);
    request.setContentType(contentType);
    return request;
  }
}
