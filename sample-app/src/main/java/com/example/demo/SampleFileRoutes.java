package com.example.demo;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouteStorage;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.StoredFile;
import io.github.saibende.fileroute.UploadPrincipal;
import io.github.saibende.fileroute.spi.PresignedDownload;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Declarative upload routes for the sample application.
 *
 * <p>The middleware requires an authenticated principal, so presigning fails with {@code 401
 * UNAUTHORIZED} when no valid {@code X-Dev-User} header is present. The completion callback builds
 * the typed response returned to the browser as {@code serverData}.
 */
@FileRouter
public class SampleFileRoutes {

  private static final Logger log = LoggerFactory.getLogger(SampleFileRoutes.class);

  private final FileRouteStorage storage;

  /**
   * Creates the sample routes.
   *
   * @param storage starter storage service used to issue time-limited download URLs
   */
  public SampleFileRoutes(FileRouteStorage storage) {
    this.storage = Objects.requireNonNull(storage, "storage");
  }

  /**
   * Registers the {@code user-avatar} upload route.
   *
   * @return the route handler for avatar uploads
   */
  @FileRoute(
      slug = "user-avatar",
      description = "User profile avatar",
      maxSize = "5MB",
      maxFiles = 1,
      allowedTypes = {"image/jpeg", "image/png", "image/webp"})
  public FileRouteHandler<AvatarMetadata, AvatarUploadResult> avatarUpload() {
    return new FileRouteHandler<>(
        context -> {
          UploadPrincipal principal = context.requirePrincipal();
          return new AvatarMetadata(principal.id(), principal.name());
        },
        (file, metadata) -> recordCompletedAvatar(file, metadata));
  }

  private AvatarUploadResult recordCompletedAvatar(StoredFile file, AvatarMetadata metadata) {
    String avatarUrl = file.publicUrl().orElse(null);
    PresignedDownload download = storage.presignDownload(file.key());
    log.info(
        "Avatar callback completed [uploadId={}, userId={}, key={}, size={}]",
        file.uploadId(),
        metadata.userId(),
        file.key(),
        file.size());
    return new AvatarUploadResult(
        file.uploadId(),
        metadata.userId(),
        file.key(),
        avatarUrl,
        download.url().toString(),
        download.expiresAt().toString(),
        file.originalFilename(),
        file.size(),
        file.contentType(),
        file.etag());
  }

  /**
   * Metadata carried in the signed completion token between presign and completion.
   *
   * @param userId authenticated user identifier
   * @param userName display name
   */
  public record AvatarMetadata(String userId, String userName) {}

  /**
   * Callback result returned to the browser as {@code serverData}.
   *
   * @param uploadId server-generated upload identifier
   * @param userId authenticated user identifier
   * @param key storage object key
   * @param avatarUrl public avatar URL, or {@code null} when no public base URL is configured
   * @param downloadUrl time-limited signed download URL for the stored avatar
   * @param downloadExpiresAt ISO-8601 expiry timestamp for the signed download URL
   * @param originalFilename original filename supplied by the browser
   * @param size verified size in bytes
   * @param contentType verified content type
   * @param etag storage entity tag
   */
  public record AvatarUploadResult(
      String uploadId,
      String userId,
      String key,
      String avatarUrl,
      String downloadUrl,
      String downloadExpiresAt,
      String originalFilename,
      long size,
      String contentType,
      String etag) {}
}
