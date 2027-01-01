package io.github.saibende.fileroute.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouteStorage;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.internal.storage.LocalStorageController;
import io.github.saibende.fileroute.internal.storage.LocalStorageProvider;
import io.github.saibende.fileroute.internal.token.JwtUploadTokenService;
import io.github.saibende.fileroute.internal.web.FileRouteController;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.StorageProvider;
import io.github.saibende.fileroute.spi.UploadTokenService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.unit.DataSize;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
    classes = FileRouteAutoConfigurationIntegrationTest.Task9Application.class,
    webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("task9-local-flow")
class FileRouteAutoConfigurationIntegrationTest {

  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @Autowired MockMvc mockMvc;

  @Autowired ApplicationContext applicationContext;

  @Autowired FileRouteProperties properties;

  @Test
  void bindsYamlPropertiesAndWiresStarterBeans() {
    assertThat(properties.isEnabled()).isTrue();
    assertThat(properties.getProvider()).isEqualTo("local");
    assertThat(properties.getBasePath()).isEqualTo("/api/uploads");
    assertThat(properties.getSigningSecret()).isEqualTo("0123456789abcdef0123456789abcdef");
    assertThat(properties.getUploadUrlTtl()).isEqualTo(Duration.ofMinutes(15));
    assertThat(properties.getCompletionTokenTtl()).isEqualTo(Duration.ofHours(1));
    assertThat(properties.getDownloadUrlTtl()).isEqualTo(Duration.ofMinutes(15));
    assertThat(properties.getLimits().getMaxFileSize()).isEqualTo(DataSize.ofMegabytes(50));
    assertThat(properties.getCors().getAllowedOrigins()).containsExactly("http://localhost:5173");
    assertThat(properties.getLocal().getRoot())
        .isEqualTo(Path.of("target/task9-local-flow/uploads"));
    assertThat(properties.getLocal().isServeFiles()).isTrue();

    assertThat(applicationContext.getBean(StorageProvider.class))
        .isInstanceOf(LocalStorageProvider.class);
    assertThat(applicationContext.getBean(UploadTokenService.class))
        .isInstanceOf(JwtUploadTokenService.class);
    assertThat(applicationContext.getBean(FileRouteStorage.class)).isNotNull();
    assertThat(applicationContext.getBean(FileRouteController.class)).isNotNull();
    assertThat(applicationContext.getBean(LocalStorageController.class)).isNotNull();
  }

  @Test
  void runsLocalUploadFlowFromYamlConfigurationAlone() throws Exception {
    byte[] bytes = pngBytes("hello-task-9".getBytes(StandardCharsets.UTF_8));

    mockMvc
        .perform(get("/api/uploads/user-avatar/config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.slug").value("user-avatar"))
        .andExpect(jsonPath("$.description").value("User profile avatar"))
        .andExpect(jsonPath("$.maxSize").value(1024 * 1024))
        .andExpect(jsonPath("$.maxFiles").value(2))
        .andExpect(jsonPath("$.allowedTypes[0]").value("image/png"));

    MvcResult presignResult =
        mockMvc
            .perform(
                post("/api/uploads/user-avatar/presign")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"files\":[{\"name\":\"avatar.png\",\"size\":"
                            + bytes.length
                            + ",\"type\":\"image/png\"}]}"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.uploads.length()").value(1))
            .andReturn();

    Map<String, Object> presign = readJson(presignResult);
    Map<String, Object> upload = map(list(presign.get("uploads")).get(0));
    String uploadId = (String) upload.get("uploadId");
    String targetUrl = (String) upload.get("url");
    String token = (String) upload.get("token");
    Map<String, Object> headers = map(upload.get("headers"));

    assertThat(targetUrl).isEqualTo("/api/uploads/local/user-avatar/" + uploadId);
    assertThat(upload.get("method")).isEqualTo("PUT");
    assertThat(headers.get("Content-Type")).isEqualTo("image/png");
    assertThat(headers.get("Authorization")).isEqualTo("Bearer " + token);

    mockMvc
        .perform(
            put(targetUrl)
                .header(HttpHeaders.AUTHORIZATION, (String) headers.get("Authorization"))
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
            .andExpect(jsonPath("$.serverData.note").value("task-9-yaml-flow"))
            .andReturn();

    Map<String, Object> complete = readJson(completeResult);
    Map<String, Object> file = map(complete.get("file"));
    Map<String, Object> serverData = map(complete.get("serverData"));
    String key = (String) file.get("key");

    assertThat(key).startsWith("user-avatar/").endsWith("/" + uploadId + ".png");
    assertThat(serverData.get("key")).isEqualTo(key);
    assertThat(serverData.get("note")).isEqualTo("task-9-yaml-flow");
    assertThat(serverData.get("publicUrl")).isEqualTo(file.get("publicUrl"));
    assertThat(file.get("publicUrl")).isEqualTo("http://localhost:8080/api/uploads/files/" + key);

    mockMvc
        .perform(get("/api/uploads/files/" + key))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.IMAGE_PNG))
        .andExpect(content().bytes(bytes))
        .andExpect(header().string("X-Content-Type-Options", "nosniff"));

    PresignedDownload download =
        applicationContext
            .getBean(FileRouteStorage.class)
            .presignDownload(key, Duration.ofMinutes(5));
    assertThat(download.url().getPath()).isEqualTo("/api/uploads/local/download/" + key);
    mockMvc
        .perform(get(download.url().toString()))
        .andExpect(status().isOk())
        .andExpect(content().contentType(MediaType.IMAGE_PNG))
        .andExpect(content().bytes(bytes))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, max-age=0"));
  }

  @Test
  void appliesCorsOnlyToConfiguredOriginsForStarterEndpoints() throws Exception {
    mockMvc
        .perform(
            options("/api/uploads/user-avatar/presign")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type"))
        .andExpect(status().isOk())
        .andExpect(
            header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"))
        .andExpect(
            header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("POST")))
        .andExpect(header().exists(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS))
        .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600"));

    mockMvc
        .perform(
            get("/api/uploads/user-avatar/config")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173"))
        .andExpect(status().isOk())
        .andExpect(
            header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"));

    mockMvc
        .perform(
            options("/api/uploads/user-avatar/presign")
                .header(HttpHeaders.ORIGIN, "http://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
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

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import(Task9Router.class)
  static class Task9Application {}

  @FileRouter
  static class Task9Router {

    @FileRoute(
        slug = "user-avatar",
        description = "User profile avatar",
        maxSize = "1MB",
        maxFiles = 2,
        allowedTypes = {"image/png"})
    public FileRouteHandler<UploadMeta, UploadResult> avatarUpload() {
      return new FileRouteHandler<>(
          context -> new UploadMeta("task-9-yaml-flow"),
          (file, metadata) ->
              new UploadResult(
                  file.key(), file.size(), metadata.note(), file.publicUrl().orElse(null)));
    }
  }

  record UploadMeta(String note) {}

  record UploadResult(String key, long size, String note, String publicUrl) {}
}
