package io.github.saibende.fileroute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.saibende.fileroute.spi.PresignRequest;
import io.github.saibende.fileroute.spi.PresignedDownload;
import io.github.saibende.fileroute.spi.PresignedUpload;
import io.github.saibende.fileroute.spi.StorageObject;
import io.github.saibende.fileroute.spi.StorageProvider;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FileRouteStorageTest {

  private static final Duration DEFAULT_TTL = Duration.ofMinutes(15);
  private static final String KEY = "user-avatar/2026/12/avatar.png";
  private static final PresignedDownload DOWNLOAD =
      new PresignedDownload(
          URI.create("https://storage.example.com/download?signature=secret"),
          Instant.parse("2026-12-19T09:15:00Z"));

  @Test
  void delegatesWithDefaultAndExplicitTtl() {
    StorageProvider provider = mock(StorageProvider.class);
    when(provider.presignDownload(KEY, DEFAULT_TTL)).thenReturn(DOWNLOAD);
    when(provider.presignDownload(KEY, Duration.ofMinutes(5))).thenReturn(DOWNLOAD);
    FileRouteStorage storage = new FileRouteStorage(provider, DEFAULT_TTL);

    assertThat(storage.defaultDownloadTtl()).isEqualTo(DEFAULT_TTL);
    assertThat(storage.presignDownload(KEY)).isSameAs(DOWNLOAD);
    assertThat(storage.presignDownload(KEY, Duration.ofMinutes(5))).isSameAs(DOWNLOAD);
    verify(provider).presignDownload(KEY, DEFAULT_TTL);
    verify(provider).presignDownload(KEY, Duration.ofMinutes(5));
  }

  @Test
  void rejectsInvalidKeysTtlsAndNullProviderResults() {
    StorageProvider provider = mock(StorageProvider.class);
    when(provider.presignDownload(KEY, DEFAULT_TTL)).thenReturn(null);
    FileRouteStorage storage = new FileRouteStorage(provider, DEFAULT_TTL);

    assertThatThrownBy(() -> new FileRouteStorage(null, DEFAULT_TTL))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new FileRouteStorage(provider, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("defaultDownloadTtl must be greater than zero");
    assertThatThrownBy(() -> new FileRouteStorage(provider, Duration.ofDays(8)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("defaultDownloadTtl must not exceed 7 days");
    assertThatThrownBy(() -> storage.presignDownload(" "))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("key must not be blank");
    assertThatThrownBy(() -> storage.presignDownload(KEY, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ttl must be greater than zero");
    assertThatThrownBy(() -> storage.presignDownload(KEY, Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ttl must be greater than zero");
    assertThatThrownBy(() -> storage.presignDownload(KEY, Duration.ofDays(8)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("ttl must not exceed 7 days");
    assertThatThrownBy(() -> storage.presignDownload(KEY))
        .isInstanceOf(StorageException.class)
        .hasMessage("Download URL could not be created");
  }

  @Test
  void customProviderDefaultRejectsUnsupportedDownloadLinks() {
    StorageProvider customProvider =
        new StorageProvider() {
          @Override
          public PresignedUpload presign(PresignRequest request) {
            throw new UnsupportedOperationException("Not used");
          }

          @Override
          public Optional<StorageObject> stat(String key) {
            return Optional.empty();
          }

          @Override
          public void delete(String key) {
            // No-op test double.
          }
        };
    FileRouteStorage storage = new FileRouteStorage(customProvider, DEFAULT_TTL);

    assertThatThrownBy(() -> storage.presignDownload(KEY))
        .isInstanceOf(StorageException.class)
        .hasMessage("Download URLs are not supported by this storage provider");
  }

  @Test
  void presignedDownloadRedactsUrlInToString() {
    assertThat(DOWNLOAD.toString())
        .contains("expiresAt=2026-12-19T09:15:00Z")
        .doesNotContain("signature=secret")
        .doesNotContain("storage.example.com");
    assertThatThrownBy(() -> new PresignedDownload(null, Instant.now()))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> new PresignedDownload(URI.create("https://example.com"), null))
        .isInstanceOf(NullPointerException.class);
  }
}
