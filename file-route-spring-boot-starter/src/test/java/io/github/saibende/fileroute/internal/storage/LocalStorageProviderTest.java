package io.github.saibende.fileroute.internal.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.saibende.fileroute.StorageException;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;

class LocalStorageProviderTest {

  private static final Instant NOW = Instant.parse("2026-12-11T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String PUBLIC_BASE_URL = "http://localhost:8080/api/uploads/files";

  @TempDir Path tempDir;

  private FileRouteProperties properties;
  private LocalStorageProvider provider;

  @BeforeEach
  void setUp() {
    properties = properties(tempDir.resolve("uploads"));
    properties.getLocal().setPublicBaseUrl(PUBLIC_BASE_URL);
    provider = new LocalStorageProvider(properties, CLOCK);
  }

  @Test
  void presignsStarterHostedUploadTarget() {
    PresignRequest request =
        new PresignRequest(
            "user-avatar",
            "01J8Z3K4M5N6P7Q8R9S0T1U2V3",
            "user-avatar/2026/12/01J8Z3K4M5N6P7Q8R9S0T1U2V3.png",
            18342,
            "image/png",
            "avatar.png",
            "completion-token");

    PresignedUpload upload = provider.presign(request);

    assertEquals(
        URI.create("/api/uploads/local/user-avatar/01J8Z3K4M5N6P7Q8R9S0T1U2V3"), upload.url());
    assertEquals("PUT", upload.method());
    assertEquals("image/png", upload.headers().get(HttpHeaders.CONTENT_TYPE));
    assertEquals("Bearer completion-token", upload.headers().get(HttpHeaders.AUTHORIZATION));
    assertEquals(NOW.plus(Duration.ofMinutes(15)), upload.expiresAt());
  }

  @Test
  void storesAndReadsObject() throws IOException {
    byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
    String key = "user-avatar/2026/12/avatar.png";

    provider.store(key, "image/png", bytes.length, "avatar.png", new ByteArrayInputStream(bytes));

    StorageObject object = provider.stat(key).orElseThrow();
    assertEquals(key, object.key());
    assertEquals(bytes.length, object.size());
    assertEquals("image/png", object.contentType());
    assertTrue(object.etag().startsWith("\""));
    assertTrue(object.etag().endsWith("\""));
    assertEquals(PUBLIC_BASE_URL + "/" + key, object.publicUrl());

    assertArrayEquals(bytes, Files.readAllBytes(provider.root().resolve(key)));
    assertTrue(
        Files.isRegularFile(provider.root().resolve(".fileroute-meta").resolve(key + ".json")));
  }

  @Test
  void rejectsOversizedBodyWithoutLeavingAFile() throws IOException {
    String key = "user-avatar/2026/12/too-large.png";

    assertThrows(
        LocalUploadTooLargeException.class,
        () ->
            provider.store(
                key, "image/png", 4, "avatar.png", new ByteArrayInputStream(new byte[5])));

    assertTrue(provider.stat(key).isEmpty());
    assertTrue(temporaryFiles().isEmpty());
  }

  @Test
  void rejectsShortBodyWithoutLeavingAFile() throws IOException {
    String key = "user-avatar/2026/12/too-short.png";

    assertThrows(
        LocalUploadSizeMismatchException.class,
        () ->
            provider.store(
                key, "image/png", 4, "avatar.png", new ByteArrayInputStream(new byte[3])));

    assertTrue(provider.stat(key).isEmpty());
    assertTrue(temporaryFiles().isEmpty());
  }

  @Test
  void rejectsUnsafeKeys() {
    List<String> keys =
        List.of(
            "../outside.png",
            "/absolute.png",
            "a/../../b.png",
            "a\\b.png",
            "a//b.png",
            ".fileroute-meta/file.png",
            "a/./b.png",
            "a:b.png");

    for (String key : keys) {
      assertThrows(IllegalArgumentException.class, () -> provider.stat(key), key);
      assertThrows(IllegalArgumentException.class, () -> provider.delete(key), key);
      assertThrows(IllegalArgumentException.class, () -> provider.presign(requestForKey(key)), key);
    }
  }

  @Test
  void deletesObjectAndMetadata() throws IOException {
    String key = "user-avatar/2026/12/delete-me.png";
    byte[] bytes = new byte[] {1, 2, 3};
    provider.store(key, "image/png", bytes.length, "avatar.png", new ByteArrayInputStream(bytes));

    provider.delete(key);

    assertTrue(provider.stat(key).isEmpty());
    assertFalse(Files.exists(provider.root().resolve(key)));
    assertFalse(Files.exists(provider.root().resolve(".fileroute-meta").resolve(key + ".json")));
    provider.delete(key);
  }

  @Test
  void omitsPublicUrlWhenNoBaseUrlIsConfigured() {
    properties.getLocal().setPublicBaseUrl(null);
    LocalStorageProvider privateProvider = new LocalStorageProvider(properties, CLOCK);
    String key = "private/file.bin";
    byte[] bytes = new byte[] {1, 2, 3};

    privateProvider.store(
        key, "application/octet-stream", bytes.length, "file.bin", new ByteArrayInputStream(bytes));

    StorageObject object = privateProvider.stat(key).orElseThrow();
    assertNull(object.publicUrl());
  }

  @Test
  void fallsBackForFilesWrittenOutsideTheProvider() throws IOException {
    Path object = provider.root().resolve("manual/data.bin");
    Files.createDirectories(object.getParent());
    Files.write(object, new byte[] {1, 2, 3});

    StorageObject stored = provider.stat("manual/data.bin").orElseThrow();

    assertEquals(3, stored.size());
    assertEquals("application/octet-stream", stored.contentType());
    assertNotNull(stored.etag());
  }

  @Test
  void rejectsSymlinkedStoragePaths() throws IOException {
    Path outside = tempDir.resolve("outside");
    Files.createDirectories(outside);
    Files.writeString(outside.resolve("secret.txt"), "secret");
    Path link = provider.root().resolve("linked");
    Assumptions.assumeTrue(
        createDirectoryLink(link, outside), "Directory links are not supported on this platform");

    assertThrows(StorageException.class, () -> provider.stat("linked/secret.txt"));
  }

  @Test
  void presignsAndVerifiesLocalDownloadLinksWithEphemeralKey() {
    String key = "user-avatar/2026/12/download.png";
    Duration ttl = Duration.ofMinutes(5);

    PresignedDownload download = provider.presignDownload(key, ttl);

    assertEquals(NOW.plus(ttl), download.expiresAt());
    assertEquals("/api/uploads/local/download/" + key, download.url().getPath());
    String query = download.url().getRawQuery();
    String expires = String.valueOf(NOW.plus(ttl).getEpochSecond());
    assertTrue(query.startsWith("expires=" + expires + "&signature="));
    String signature = query.substring(query.indexOf("&signature=") + "&signature=".length());
    assertEquals(key, provider.verifyDownload(key, expires, signature));
    assertFalse(download.toString().contains(signature));
    assertFalse(download.toString().contains(key));

    assertThrows(
        LocalDownloadInvalidException.class,
        () -> provider.verifyDownload(key + "x", expires, signature));
    assertThrows(
        LocalDownloadInvalidException.class,
        () -> provider.verifyDownload(key, expires, signature + "x"));
    assertThrows(
        LocalDownloadInvalidException.class,
        () -> provider.verifyDownload(key, "not-a-number", signature));
    assertThrows(
        LocalDownloadInvalidException.class, () -> provider.verifyDownload(key, null, signature));
    assertThrows(
        LocalDownloadInvalidException.class,
        () -> provider.verifyDownload("../outside.png", expires, signature));

    assertThrows(
        IllegalArgumentException.class, () -> provider.presignDownload(key, Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class, () -> provider.presignDownload(key, Duration.ofDays(8)));
    assertThrows(
        IllegalArgumentException.class, () -> provider.presignDownload("../outside.png", ttl));
  }

  @Test
  void rejectsExpiredLocalDownloadLinksAndSupportsConfiguredSigningSecret() {
    properties.setSigningSecret("0123456789abcdef0123456789abcdef");
    LocalStorageProvider signingProvider = new LocalStorageProvider(properties, CLOCK);
    String key = "user-avatar/2026/12/expiring.png";
    Duration ttl = Duration.ofMinutes(5);

    PresignedDownload download = signingProvider.presignDownload(key, ttl);
    String query = download.url().getRawQuery();
    String expires = String.valueOf(NOW.plus(ttl).getEpochSecond());
    String signature = query.substring(query.indexOf("&signature=") + "&signature=".length());

    LocalStorageProvider expiredProvider =
        new LocalStorageProvider(properties, Clock.fixed(NOW.plus(ttl), ZoneOffset.UTC));
    assertThrows(
        LocalDownloadExpiredException.class,
        () -> expiredProvider.verifyDownload(key, expires, signature));

    properties.setSigningSecret("too-short");
    assertThrows(
        FileRouteConfigurationException.class, () -> new LocalStorageProvider(properties, CLOCK));
  }

  @Test
  void readsLeadingBytesForContentInspection() throws IOException {
    String key = "user-avatar/2026/12/prefix.png";
    byte[] bytes = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
    provider.store(key, "image/png", bytes.length, "avatar.png", new ByteArrayInputStream(bytes));

    assertArrayEquals(
        new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47}, provider.readPrefix(key, 4).orElseThrow());
    assertEquals(bytes.length, provider.readPrefix(key, 64).orElseThrow().length);
    assertThrows(IllegalArgumentException.class, () -> provider.readPrefix(key, 0));
    assertThrows(StorageException.class, () -> provider.readPrefix("missing/file.png", 8));
  }

  @Test
  void rejectsRootInsideSourceDirectory() {
    FileRouteProperties invalid = properties(tempDir.resolve("src/uploads"));

    assertThrows(
        FileRouteConfigurationException.class, () -> new LocalStorageProvider(invalid, CLOCK));
  }

  @Test
  void rejectsNonPositiveUploadUrlTtl() {
    properties.setUploadUrlTtl(Duration.ZERO);

    assertThrows(
        FileRouteConfigurationException.class, () -> new LocalStorageProvider(properties, CLOCK));
  }

  @Test
  void rejectsInvalidPublicBaseUrl() {
    properties.getLocal().setPublicBaseUrl("ftp://example.com/files");

    assertThrows(
        FileRouteConfigurationException.class, () -> new LocalStorageProvider(properties, CLOCK));
  }

  private static FileRouteProperties properties(Path root) {
    FileRouteProperties properties = new FileRouteProperties();
    properties.setBasePath("/api/uploads");
    properties.setUploadUrlTtl(Duration.ofMinutes(15));
    properties.getLocal().setRoot(root);
    properties.getLocal().setServeFiles(true);
    return properties;
  }

  private static PresignRequest requestForKey(String key) {
    return new PresignRequest(
        "user-avatar", "01J8Z3K4M5N6P7Q8R9S0T1U2V3", key, 1, "image/png", "avatar.png", "token");
  }

  private List<Path> temporaryFiles() throws IOException {
    try (Stream<Path> files = Files.list(provider.root().resolve(".fileroute-tmp"))) {
      return files.toList();
    }
  }

  private static boolean createDirectoryLink(Path link, Path target) {
    try {
      Files.createSymbolicLink(link, target);
      return true;
    } catch (IOException | UnsupportedOperationException | SecurityException ex) {
      if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
        return false;
      }
      Process process = null;
      try {
        process =
            new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                .redirectErrorStream(true)
                .start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
          process.destroyForcibly();
          return false;
        }
        return process.exitValue() == 0;
      } catch (IOException ex2) {
        return false;
      } catch (InterruptedException ex2) {
        Thread.currentThread().interrupt();
        return false;
      } finally {
        if (process != null && process.isAlive()) {
          process.destroyForcibly();
        }
      }
    }
  }
}
