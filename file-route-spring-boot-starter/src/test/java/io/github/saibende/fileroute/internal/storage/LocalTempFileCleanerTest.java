package io.github.saibende.fileroute.internal.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalTempFileCleanerTest {

  private static final Instant NOW = Instant.parse("2027-01-01T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @TempDir Path tempDir;

  @Test
  void sweepsOnlyStaleManagedTemporaryFiles() throws IOException {
    Path oldUpload = writeTempFile("upload-old.part", Duration.ofHours(2));
    Path oldMetadata = writeTempFile("metadata-old.part", Duration.ofMinutes(90));
    Path boundaryUpload = writeTempFile("upload-boundary.part", Duration.ofHours(1));
    Path freshUpload = writeTempFile("upload-fresh.part", Duration.ofMinutes(30));
    Path wrongSuffix = writeTempFile("upload-old.txt", Duration.ofHours(2));
    Path unrelated = writeTempFile("keep-old.part", Duration.ofHours(2));
    Path activeOldUpload = writeTempFile("upload-active.part", Duration.ofHours(2));
    Path directory = Files.createDirectory(tempDir.resolve("upload-directory.part"));
    Files.setLastModifiedTime(directory, FileTime.from(NOW.minus(Duration.ofHours(2))));

    Set<Path> active = Set.of(activeOldUpload.toAbsolutePath().normalize());
    LocalTempFileCleaner cleaner =
        new LocalTempFileCleaner(
            tempDir, Duration.ofHours(1), Duration.ofHours(1), CLOCK, active::contains);

    assertThat(cleaner.sweep()).isEqualTo(2);

    assertThat(oldUpload).doesNotExist();
    assertThat(oldMetadata).doesNotExist();
    assertThat(boundaryUpload).exists();
    assertThat(freshUpload).exists();
    assertThat(wrongSuffix).exists();
    assertThat(unrelated).exists();
    assertThat(activeOldUpload).exists();
    assertThat(directory).isDirectory();

    assertThat(cleaner.sweep()).isZero();
  }

  @Test
  void missingTemporaryDirectoryIsIgnored() {
    LocalTempFileCleaner cleaner =
        new LocalTempFileCleaner(
            tempDir.resolve("missing"), Duration.ofHours(1), Duration.ofHours(1), CLOCK);

    assertThat(cleaner.sweep()).isZero();
  }

  @Test
  void validatesDurationsAndLifecycleTransitions() {
    assertThatThrownBy(() -> new LocalTempFileCleaner(tempDir, null, Duration.ofHours(1), CLOCK))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("staleTempAge must be greater than zero");
    assertThatThrownBy(
            () -> new LocalTempFileCleaner(tempDir, Duration.ZERO, Duration.ofHours(1), CLOCK))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("staleTempAge must be greater than zero");
    assertThatThrownBy(
            () ->
                new LocalTempFileCleaner(
                    tempDir, Duration.ofHours(1), Duration.ofSeconds(-1), CLOCK))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("interval must be greater than zero");

    LocalTempFileCleaner cleaner =
        new LocalTempFileCleaner(tempDir, Duration.ofHours(1), Duration.ofHours(1), CLOCK);
    assertThat(cleaner.isRunning()).isFalse();
    cleaner.start();
    assertThat(cleaner.isRunning()).isTrue();
    cleaner.start();
    assertThat(cleaner.isRunning()).isTrue();
    cleaner.stop();
    assertThat(cleaner.isRunning()).isFalse();
    cleaner.stop();
    assertThat(cleaner.isRunning()).isFalse();
  }

  private Path writeTempFile(String name, Duration age) throws IOException {
    Path file = Files.writeString(tempDir.resolve(name), "partial");
    Files.setLastModifiedTime(file, FileTime.from(NOW.minus(age)));
    return file;
  }
}
