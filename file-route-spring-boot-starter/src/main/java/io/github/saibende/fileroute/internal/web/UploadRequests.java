package io.github.saibende.fileroute.internal.web;

import java.util.List;

/** JSON request payloads for the upload web endpoints. */
final class UploadRequests {

  private UploadRequests() {}

  /**
   * Batch presign request.
   *
   * @param files declared files in request order
   */
  record PresignBatch(List<DeclaredFile> files) {}

  /**
   * Client-declared file metadata.
   *
   * @param name original filename
   * @param size declared size in bytes; boxed so missing values are distinguishable from zero
   * @param type declared MIME type
   */
  record DeclaredFile(String name, Long size, String type) {}

  /**
   * Completion request body.
   *
   * @param uploadId upload identifier bound into the completion token
   */
  record Complete(String uploadId) {}
}
