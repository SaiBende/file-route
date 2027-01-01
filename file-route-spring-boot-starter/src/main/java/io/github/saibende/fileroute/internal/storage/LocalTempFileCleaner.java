package io.github.saibende.fileroute.internal.storage;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Periodically removes abandoned local upload temporary files.
 *
 * <p>Only {@code upload-*.part} and {@code metadata-*.part} files in the local provider's hidden
 * temporary directory that are older than the configured age are removed. Active uploads and
 * completed objects are never touched. This is an internal type; S3-compatible deployments should
 * use bucket lifecycle rules instead.
 */
public final class LocalTempFileCleaner implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(LocalTempFileCleaner.class);
  private static final String UPLOAD_TEMP_PREFIX = "upload-";
  private static final String METADATA_TEMP_PREFIX = "metadata-";
  private static final String TEMP_SUFFIX = ".part";

  private final Path tempRoot;
  private final Duration staleTempAge;
  private final Duration interval;
  private final Clock clock;
  private final Predicate<Path> activeTempFiles;
  private final Object lifecycleMonitor = new Object();
  private ScheduledExecutorService executor;
  private volatile boolean running;

  /**
   * Creates a cleanup scheduler for a local storage provider.
   *
   * @param provider local storage provider whose temporary directory is swept
   * @param staleTempAge age after which abandoned temporary files are removed
   * @param interval delay between sweeps
   */
  public LocalTempFileCleaner(
      LocalStorageProvider provider, Duration staleTempAge, Duration interval) {
    this(
        Objects.requireNonNull(provider, "provider").tempRoot(),
        staleTempAge,
        interval,
        Clock.systemUTC(),
        provider::isTempFileActive);
  }

  LocalTempFileCleaner(Path tempRoot, Duration staleTempAge, Duration interval, Clock clock) {
    this(tempRoot, staleTempAge, interval, clock, path -> false);
  }

  LocalTempFileCleaner(
      Path tempRoot,
      Duration staleTempAge,
      Duration interval,
      Clock clock,
      Predicate<Path> activeTempFiles) {
    this.tempRoot = Objects.requireNonNull(tempRoot, "tempRoot");
    this.staleTempAge = requirePositive(staleTempAge, "staleTempAge");
    this.interval = requirePositive(interval, "interval");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.activeTempFiles = Objects.requireNonNull(activeTempFiles, "activeTempFiles");
  }

  /**
   * Removes stale abandoned temporary files once.
   *
   * @return number of files removed
   */
  int sweep() {
    if (!Files.isDirectory(tempRoot, LinkOption.NOFOLLOW_LINKS)) {
      return 0;
    }
    Instant cutoff = clock.instant().minus(staleTempAge);
    int deleted = 0;
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(tempRoot)) {
      for (Path entry : entries) {
        String name = entry.getFileName().toString();
        if (!isManagedTempFile(name)) {
          continue;
        }
        try {
          BasicFileAttributes attributes =
              Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
          if (!attributes.isRegularFile()) {
            continue;
          }
          Path normalized = entry.toAbsolutePath().normalize();
          if (activeTempFiles.test(normalized)) {
            continue;
          }
          if (!attributes.lastModifiedTime().toInstant().isBefore(cutoff)) {
            continue;
          }
          if (Files.deleteIfExists(entry)) {
            deleted++;
          }
        } catch (IOException ex) {
          log.warn(
              "Could not remove stale local upload temporary file [{}]: {}", name, ex.getMessage());
        }
      }
    } catch (IOException ex) {
      log.warn(
          "Could not scan local upload temporary directory [{}]: {}", tempRoot, ex.getMessage());
    }
    if (deleted > 0) {
      log.info("Removed {} stale local upload temporary file(s)", deleted);
    }
    return deleted;
  }

  private void sweepSafely() {
    try {
      sweep();
    } catch (RuntimeException ex) {
      log.warn("Local upload temporary file cleanup failed", ex);
    }
  }

  private static boolean isManagedTempFile(String name) {
    return (name.startsWith(UPLOAD_TEMP_PREFIX) || name.startsWith(METADATA_TEMP_PREFIX))
        && name.endsWith(TEMP_SUFFIX);
  }

  private static Duration requirePositive(Duration duration, String name) {
    if (duration == null || duration.isZero() || duration.isNegative()) {
      throw new IllegalArgumentException(name + " must be greater than zero");
    }
    return duration;
  }

  @Override
  public void start() {
    synchronized (lifecycleMonitor) {
      if (running) {
        return;
      }
      long delayMillis = Math.max(1L, interval.toMillis());
      executor =
          Executors.newSingleThreadScheduledExecutor(
              runnable -> {
                Thread thread = new Thread(runnable, "fileroute-local-temp-cleaner");
                thread.setDaemon(true);
                return thread;
              });
      executor.scheduleWithFixedDelay(
          this::sweepSafely, delayMillis, delayMillis, TimeUnit.MILLISECONDS);
      running = true;
    }
  }

  @Override
  public void stop() {
    synchronized (lifecycleMonitor) {
      running = false;
      if (executor != null) {
        executor.shutdownNow();
        executor = null;
      }
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }
}
