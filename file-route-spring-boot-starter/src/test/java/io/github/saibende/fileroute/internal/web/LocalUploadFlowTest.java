package io.github.saibende.fileroute.internal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.registry.FileRouteRegistry;
import io.github.saibende.fileroute.internal.storage.LocalStorageController;
import io.github.saibende.fileroute.internal.storage.LocalStorageProvider;
import io.github.saibende.fileroute.internal.token.JwtUploadTokenService;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class LocalUploadFlowTest {

  private static final String SECRET = "0123456789abcdef0123456789abcdef";

  @TempDir Path tempDir;

  private final JsonMapper jsonMapper = JsonMapper.builder().build();

  @Test
  void runsPresignUploadCompleteAndServeFlowWithLocalProvider() throws Exception {
    FileRouteProperties properties = new FileRouteProperties();
    properties.setProvider("local");
    properties.setBasePath("/api/uploads");
    properties.setSigningSecret(SECRET);
    properties.setUploadUrlTtl(Duration.ofMinutes(15));
    properties.setCompletionTokenTtl(Duration.ofHours(1));
    properties.getLocal().setRoot(tempDir.resolve("uploads"));
    properties.getLocal().setPublicBaseUrl("http://localhost:8080/api/uploads/files");
    properties.getLocal().setServeFiles(true);

    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(LocalRouter.class)) {
      FileRouteRegistry registry = new FileRouteRegistry(context, properties);
      LocalStorageProvider storageProvider = new LocalStorageProvider(properties);
      JwtUploadTokenService tokenService = new JwtUploadTokenService(properties);
      FileRouteController fileRouteController =
          new FileRouteController(registry, storageProvider, tokenService);
      LocalStorageController localStorageController =
          new LocalStorageController(storageProvider, tokenService, true);
      MockMvc mockMvc =
          MockMvcBuilders.standaloneSetup(fileRouteController, localStorageController)
              .addPlaceholderValue("fileroute.base-path", "/api/uploads")
              .build();

      byte[] bytes = pngBytes("hello-local-upload".getBytes(StandardCharsets.UTF_8));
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
              .andExpect(jsonPath("$.uploads.length()").value(1))
              .andReturn();

      Map<String, Object> presign = readJson(presignResult);
      Map<String, Object> upload = map(list(presign.get("uploads")).get(0));
      String uploadId = (String) upload.get("uploadId");
      String targetUrl = (String) upload.get("url");
      String token = (String) upload.get("token");
      Map<String, Object> headers = map(upload.get("headers"));

      assertEquals("/api/uploads/local/user-avatar/" + uploadId, targetUrl);
      assertEquals("PUT", upload.get("method"));
      assertEquals("image/png", headers.get("Content-Type"));
      assertEquals("Bearer " + token, headers.get("Authorization"));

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
              .andExpect(jsonPath("$.uploadId").value(uploadId))
              .andExpect(jsonPath("$.file.originalFilename").value("avatar.png"))
              .andExpect(jsonPath("$.file.size").value(bytes.length))
              .andExpect(jsonPath("$.file.contentType").value("image/png"))
              .andExpect(jsonPath("$.serverData.note").value("local-flow"))
              .andReturn();

      Map<String, Object> complete = readJson(completeResult);
      Map<String, Object> file = map(complete.get("file"));
      Map<String, Object> serverData = map(complete.get("serverData"));
      String key = (String) file.get("key");
      assertTrue(key.startsWith("user-avatar/"));
      assertTrue(key.endsWith("/" + uploadId + ".png"));
      assertEquals(bytes.length, ((Number) file.get("size")).intValue());
      assertEquals("http://localhost:8080/api/uploads/files/" + key, file.get("publicUrl"));
      assertEquals(key, serverData.get("key"));
      assertEquals("local-flow", serverData.get("note"));
      assertEquals(file.get("publicUrl"), serverData.get("publicUrl"));

      mockMvc
          .perform(get(URI.create((String) file.get("publicUrl")).getPath()))
          .andExpect(status().isOk())
          .andExpect(content().contentType(MediaType.IMAGE_PNG))
          .andExpect(content().bytes(bytes));
    }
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

  @FileRouter
  static class LocalRouter {

    @FileRoute(
        slug = "user-avatar",
        description = "User profile avatar",
        maxSize = "1MB",
        maxFiles = 1,
        allowedTypes = {"image/png"})
    public FileRouteHandler<UploadMeta, LocalResult> avatarUpload() {
      return new FileRouteHandler<>(
          context -> new UploadMeta("local-flow"),
          (file, metadata) ->
              new LocalResult(
                  file.key(), file.size(), metadata.note(), file.publicUrl().orElse(null)));
    }
  }

  record UploadMeta(String note) {}

  record LocalResult(String key, long size, String note, String publicUrl) {}
}
