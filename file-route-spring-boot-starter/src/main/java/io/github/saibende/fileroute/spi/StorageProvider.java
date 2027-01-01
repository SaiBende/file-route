package io.github.saibende.fileroute.spi;

import io.github.saibende.fileroute.StorageException;
import java.time.Duration;
import java.util.Optional;

/**
 * Abstraction over the storage backend used for direct uploads.
 *
 * <p>The starter generates object keys server-side and never exposes client filenames as paths. An
 * implementation must treat keys as opaque, relative values and must reject keys that escape its
 * configured namespace. Implementations must be thread-safe and must not log completion tokens,
 * presigned URLs, credentials, or object contents.
 *
 * <p>The default implementation targets local development storage. The S3-compatible provider
 * supports AWS S3, Cloudflare R2, and MinIO. Applications can replace the default by registering
 * their own bean of this type.
 */
public interface StorageProvider {

  /**
   * Creates an upload target for one file.
   *
   * @param request upload data including the completion token
   * @return the upload target including URL, method, required headers or POST form fields, and
   *     expiry
   * @throws StorageException when the target cannot be created
   */
  PresignedUpload presign(PresignRequest request);

  /**
   * Reads metadata for a stored object.
   *
   * <p>Returns an empty optional when the object does not exist. A missing object is not an error;
   * it usually means the client has not uploaded the bytes yet.
   *
   * @param key storage object key
   * @return stored object metadata, or empty when the object is absent
   * @throws IllegalArgumentException when the key is not a safe relative key
   * @throws StorageException when the storage backend fails
   */
  Optional<StorageObject> stat(String key);

  /**
   * Deletes a stored object and its metadata.
   *
   * <p>Deleting an object that does not exist must succeed.
   *
   * @param key storage object key
   * @throws IllegalArgumentException when the key is not a safe relative key
   * @throws StorageException when the storage backend fails
   */
  void delete(String key);

  /**
   * Creates a time-limited download target for a stored object.
   *
   * <p>The URL grants read access without further authentication until it expires. Callers must
   * authorize access to the object before requesting a download target. The default implementation
   * rejects the request because custom providers must opt in to download URL signing.
   *
   * @param key storage object key
   * @param ttl how long the download URL remains valid; must be positive and at most 7 days
   * @return the download URL and its expiry
   * @throws IllegalArgumentException when the key is not a safe relative key or the TTL is invalid
   * @throws StorageException when download URLs are not supported or the target cannot be created
   */
  default PresignedDownload presignDownload(String key, Duration ttl) {
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("key must not be blank");
    }
    if (ttl == null || ttl.isZero() || ttl.isNegative()) {
      throw new IllegalArgumentException("ttl must be greater than zero");
    }
    throw new StorageException("Download URLs are not supported by this storage provider");
  }

  /**
   * Reads up to {@code maxBytes} from the start of a stored object for magic-byte inspection.
   *
   * <p>Providers that support content inspection return the bytes read. The default implementation
   * returns an empty optional to indicate that content inspection is not supported by a custom
   * provider; the starter then skips magic-byte validation for that provider.
   *
   * @param key storage object key
   * @param maxBytes maximum number of leading bytes to read; must be positive
   * @return the leading object bytes, or empty when content inspection is not supported
   * @throws IllegalArgumentException when the key is not a safe relative key or maxBytes is not
   *     positive
   * @throws StorageException when the object cannot be read from storage
   */
  default Optional<byte[]> readPrefix(String key, int maxBytes) {
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("key must not be blank");
    }
    if (maxBytes <= 0) {
      throw new IllegalArgumentException("maxBytes must be greater than zero");
    }
    return Optional.empty();
  }
}
