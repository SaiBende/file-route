package com.example.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.saibende.fileroute.config.FileRouteProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = SampleApplication.class)
@AutoConfigureMockMvc
class SampleApplicationTest {

  private static final Path UPLOAD_ROOT =
      Path.of("target", "sample-app-test-uploads").toAbsolutePath();

  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @Autowired MockMvc mockMvc;

  @Autowired FileRouteProperties properties;

  @DynamicPropertySource
  static void uploadRoot(DynamicPropertyRegistry registry) {
    registry.add("fileroute.local.root", UPLOAD_ROOT::toString);
  }

  @BeforeAll
  static void cleanBeforeTests() throws IOException {
    deleteRecursively(UPLOAD_ROOT);
  }

  @AfterAll
  static void cleanAfterTests() throws IOException {
    deleteRecursively(UPLOAD_ROOT);
  }

  @Test
  void loadsLocalProfileAndBindsStarterConfiguration() {
    assertThat(properties.getProvider()).isEqualTo("local");
    assertThat(properties.getBasePath()).isEqualTo("/api/uploads");
    assertThat(properties.getLocal().getRoot().toAbsolutePath()).isEqualTo(UPLOAD_ROOT);
    assertThat(properties.getLocal().isServeFiles()).isTrue();
    assertThat(properties.getLocal().getPublicBaseUrl())
        .isEqualTo("http://localhost:8080/api/uploads/files");
    assertThat(properties.getSigningSecret()).isEqualTo("dev-secret-change-me-32-chars-min");
  }

  @Test
  void servesTheStaticBrowserDemo() throws Exception {
    mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));

    mockMvc
        .perform(get("/index.html"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
        .andExpect(content().string(containsString("Direct upload browser demo")))
        .andExpect(content().string(containsString("/app.js")));

    mockMvc
        .perform(get("/app.js"))
        .andExpect(status().isOk())
        .andExpect(content().string(containsString("/presign")))
        .andExpect(content().string(containsString("/complete")))
        .andExpect(content().string(containsString("FormData")))
        .andExpect(content().string(containsString("downloadUrl")));

    mockMvc
        .perform(get("/styles.css"))
        .andExpect(status().isOk())
        .andExpect(content().string(containsString(".steps")));
  }

  @Test
  void exposesUserAvatarRouteConfiguration() throws Exception {
    mockMvc
        .perform(get("/api/uploads/user-avatar/config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.slug").value("user-avatar"))
        .andExpect(jsonPath("$.description").value("User profile avatar"))
        .andExpect(jsonPath("$.maxSize").value(5 * 1024 * 1024))
        .andExpect(jsonPath("$.maxFiles").value(1))
        .andExpect(jsonPath("$.allowedTypes", contains("image/jpeg", "image/png", "image/webp")));
  }

  @Test
  void rejectsPresignWithoutAValidDevUser() throws Exception {
    String body = "{\"files\":[{\"name\":\"avatar.png\",\"size\":1,\"type\":\"image/png\"}]}";

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/presign")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
        .andExpect(jsonPath("$.route").value("user-avatar"))
        .andExpect(jsonPath("$.instance").value("/api/uploads/user-avatar/presign"));

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/presign")
                .header(DevAuthFilter.DEV_USER_HEADER, "not a valid user id")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
  }

  @Test
  void runsPresignPutCompleteAndCallbackFlowWithDevAuth() throws Exception {
    byte[] bytes = pngBytes("sample-app-avatar-bytes".getBytes(StandardCharsets.UTF_8));

    MvcResult presignResult =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/presign")
                    .header(DevAuthFilter.DEV_USER_HEADER, "demo-user")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"files\":[{\"name\":\"avatar.png\",\"size\":"
                            + bytes.length
                            + ",\"type\":\"image/png\"}]}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.route.slug").value("user-avatar"))
            .andExpect(jsonPath("$.uploads.length()").value(1))
            .andExpect(jsonPath("$.uploads[0].method").value("PUT"))
            .andReturn();

    Map<String, Object> presign = readJson(presignResult);
    Map<String, Object> upload = map(list(presign.get("uploads")).get(0));
    String uploadId = (String) upload.get("uploadId");
    String token = (String) upload.get("token");
    String targetUrl = (String) upload.get("url");
    Map<String, Object> uploadHeaders = map(upload.get("headers"));

    assertThat(targetUrl).isEqualTo("/api/uploads/local/user-avatar/" + uploadId);
    assertThat(targetUrl).doesNotContain(token);
    assertThat(token).isNotBlank();
    assertThat(upload.get("expiresAt")).isNotNull();
    assertThat(uploadHeaders)
        .containsEntry(HttpHeaders.CONTENT_TYPE, "image/png")
        .containsEntry(HttpHeaders.AUTHORIZATION, "Bearer " + token);

    mockMvc
        .perform(
            put(targetUrl)
                .header(
                    HttpHeaders.AUTHORIZATION,
                    (String) uploadHeaders.get(HttpHeaders.AUTHORIZATION))
                .contentType(MediaType.IMAGE_PNG)
                .content(bytes))
        .andExpect(status().isOk());

    MvcResult completeResult =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/complete")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"uploadId\":\"" + uploadId + "\"}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.uploadId").value(uploadId))
            .andExpect(jsonPath("$.file.originalFilename").value("avatar.png"))
            .andExpect(jsonPath("$.file.size").value(bytes.length))
            .andExpect(jsonPath("$.file.contentType").value("image/png"))
            .andExpect(jsonPath("$.serverData.uploadId").value(uploadId))
            .andExpect(jsonPath("$.serverData.userId").value("demo-user"))
            .andExpect(jsonPath("$.serverData.originalFilename").value("avatar.png"))
            .andExpect(jsonPath("$.serverData.size").value(bytes.length))
            .andExpect(jsonPath("$.serverData.contentType").value("image/png"))
            .andReturn();

    Map<String, Object> complete = readJson(completeResult);
    Map<String, Object> file = map(complete.get("file"));
    Map<String, Object> serverData = map(complete.get("serverData"));
    String key = (String) file.get("key");
    String publicUrl = "http://localhost:8080/api/uploads/files/" + key;

    assertThat(complete.get("uploadId")).isEqualTo(uploadId);
    assertThat(key).startsWith("user-avatar/").endsWith("/" + uploadId + ".png");
    assertThat(file.get("etag")).isNotNull();
    assertThat((String) file.get("etag")).isNotBlank();
    assertThat(file.get("publicUrl")).isEqualTo(publicUrl);
    assertThat(serverData.get("key")).isEqualTo(key);
    assertThat(serverData.get("avatarUrl")).isEqualTo(publicUrl);
    assertThat(serverData.get("etag")).isEqualTo(file.get("etag"));
    String downloadUrl = (String) serverData.get("downloadUrl");
    assertThat(downloadUrl)
        .startsWith("/api/uploads/local/download/" + key + "?expires=")
        .doesNotContain("dev-secret-change-me-32-chars-min");
    assertThat(serverData.get("downloadExpiresAt")).isNotNull();

    mockMvc
        .perform(get("/api/uploads/files/" + key))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(content().contentType(MediaType.IMAGE_PNG))
        .andExpect(content().bytes(bytes));

    mockMvc
        .perform(get(downloadUrl))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(content().contentType(MediaType.IMAGE_PNG))
        .andExpect(content().bytes(bytes));

    mockMvc
        .perform(get(downloadUrl.replaceAll("signature=[^&]+", "signature=invalid")))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("DOWNLOAD_LINK_INVALID"));
  }

  @Test
  void rejectsFileWithMismatchedMagicBytesAndDeletesIt() throws Exception {
    byte[] bytes = "this is not a png image".getBytes(StandardCharsets.UTF_8);
    MvcResult presignResult =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/presign")
                    .header(DevAuthFilter.DEV_USER_HEADER, "demo-user")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"files\":[{\"name\":\"fake.png\",\"size\":"
                            + bytes.length
                            + ",\"type\":\"image/png\"}]}"))
            .andExpect(status().isOk())
            .andReturn();

    Map<String, Object> presign = readJson(presignResult);
    Map<String, Object> upload = map(list(presign.get("uploads")).get(0));
    String uploadId = (String) upload.get("uploadId");
    String token = (String) upload.get("token");
    String targetUrl = (String) upload.get("url");
    Map<String, Object> uploadHeaders = map(upload.get("headers"));

    mockMvc
        .perform(
            put(targetUrl)
                .header(
                    HttpHeaders.AUTHORIZATION,
                    (String) uploadHeaders.get(HttpHeaders.AUTHORIZATION))
                .contentType(MediaType.IMAGE_PNG)
                .content(bytes))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"" + uploadId + "\"}"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("CONTENT_TYPE_MISMATCH"))
        .andExpect(jsonPath("$.uploadId").value(uploadId));

    mockMvc
        .perform(
            post("/api/uploads/user-avatar/complete")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"uploadId\":\"" + uploadId + "\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("UPLOAD_NOT_FOUND"));
  }

  private static byte[] pngBytes(byte[] body) {
    byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    byte[] combined = new byte[png.length + body.length];
    System.arraycopy(png, 0, combined, 0, png.length);
    System.arraycopy(body, 0, combined, png.length, body.length);
    return combined;
  }

  private Map<String, Object> readJson(MvcResult result) throws Exception {
    return jsonMapper.readValue(
        result.getResponse().getContentAsByteArray(), new TypeReference<Map<String, Object>>() {});
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object value) {
    return (List<Object>) value;
  }

  private static void deleteRecursively(Path path) throws IOException {
    if (!Files.exists(path)) {
      return;
    }
    try (var paths = Files.walk(path)) {
      paths
          .sorted(Comparator.reverseOrder())
          .forEach(
              entry -> {
                try {
                  Files.deleteIfExists(entry);
                } catch (IOException exception) {
                  throw new IllegalStateException(exception);
                }
              });
    }
  }
}
