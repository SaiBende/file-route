# File Route HTTP Contract — v0.1.0 with 0.2.0 Hardening Extensions

- **Status:** v0.1.0 core frozen; backward-compatible additions in 0.2.0
- **Scope:** Spring Boot 4.2, servlet MVC
- **Base path:** Configurable via `fileroute.base-path`, default `/api/uploads`

All request and response bodies are JSON unless stated otherwise. Sizes are bytes. Timestamps are ISO-8601 UTC. Route slugs match `[a-z0-9](?:[a-z0-9-]*[a-z0-9])?`.

> **Compatibility:** The v0.1.0 request/response shapes and existing configuration defaults remain unchanged. Release 0.2.0 adds opt-in and additive behavior only: presigned `POST` targets (`fileroute.s3.presigned-post=true`, default off), application-issued signed download URLs (S3 presigned `GET` or the local download endpoint), magic-byte validation at completion (enabled by default, configurable), `kid` in the completion-token header with optional previous verification secrets, and optional local temporary-file cleanup. Items marked **0.2.0 extension** below are additions, not replacements for the frozen v0.1 behavior.
>
> **Operational changes in 0.2.0:** Completion tokens now require a `kid` header; tokens minted by 0.1.x without one are rejected as `TOKEN_INVALID`, so drain in-flight uploads before a rolling upgrade completes. Magic-byte validation is enabled by default and can reject a declared type whose stored bytes do not match a known signature.

## 1. Route configuration

```http
GET {basePath}/{slug}/config
```

Returns the public upload constraints for a route. It does not run the upload middleware and must not expose secrets.

```json
{
  "slug": "user-avatar",
  "description": "User profile avatar",
  "maxSize": 5242880,
  "maxFiles": 1,
  "allowedTypes": ["image/jpeg", "image/png", "image/webp"]
}
```

The endpoint is public by default; applications can secure it with Spring Security.

## 2. Presign

```http
POST {basePath}/{slug}/presign
Content-Type: application/json
```

The request always contains a batch, even when `maxFiles` is 1. This is required to enforce file-count limits.

```json
{
  "files": [
    {
      "name": "avatar.png",
      "size": 18342,
      "type": "image/png"
    }
  ]
}
```

Server-side validation:

1. Route exists.
2. `files` is non-empty and its length is within `maxFiles`.
3. Each declared size is positive and within the route limit and global limit.
4. Each declared type is allowed.
5. The route middleware runs once for the batch.
6. The middleware returns typed metadata or rejects the request.

Successful response:

```json
{
  "route": {
    "slug": "user-avatar",
    "maxSize": 5242880,
    "maxFiles": 1,
    "allowedTypes": ["image/jpeg", "image/png", "image/webp"]
  },
  "uploads": [
    {
      "uploadId": "01J8Z3K4M5N6P7Q8R9S0T1U2V3",
      "url": "https://storage.example.com/...",
      "method": "PUT",
      "headers": {
        "Content-Type": "image/png"
      },
      "expiresAt": "2026-12-10T12:15:00Z",
      "token": "<completion-token>"
    }
  ]
}
```

The client must:

- send the returned `headers` exactly, without adding or changing signed headers for a `PUT` target
- use the returned `method`
- upload the bytes to the returned `url`
- keep the completion token out of URLs and logs

**0.2.0 extension — presigned POST:** When `fileroute.s3.presigned-post=true`, each S3 upload target has `method: "POST"`, an empty `headers` object, and a `fields` object instead:

```json
{
  "uploadId": "01J8Z3K4M5N6P7Q8R9S0T1U2V3",
  "url": "https://my-app-bucket.s3.ap-south-1.amazonaws.com/",
  "method": "POST",
  "headers": {},
  "fields": {
    "key": "uploads/user-avatar/2026/12/01J8Z3K4M5N6P7Q8R9S0T1U2V3.png",
    "Content-Type": "image/png",
    "x-amz-algorithm": "AWS4-HMAC-SHA256",
    "x-amz-credential": "...",
    "x-amz-date": "...",
    "policy": "...",
    "x-amz-signature": "..."
  },
  "expiresAt": "2026-12-10T12:15:00Z",
  "token": "<completion-token>"
}
```

`fields` contains `key`, `Content-Type`, `x-amz-algorithm`, `x-amz-credential`, `x-amz-date`, the base64 `policy`, and `x-amz-signature`; `x-amz-security-token` is included when session credentials are used. The signed policy fixes the bucket, key, `Content-Type`, and exact `["content-length-range", size, size]`. `fields` is omitted when empty, so v0.1 `PUT` targets keep their original JSON shape.

For a `POST` target, append every entry from `fields` as multipart form fields first, then append the file part named `file` last. Send `multipart/form-data` without setting a manual `Content-Type` header so the browser supplies the multipart boundary.

For local storage, the URL points to the starter's local upload endpoint and the headers include `Authorization: Bearer <completion-token>`. Local targets always use `PUT`.

## 3. Complete

```http
POST {basePath}/{slug}/complete
Authorization: Bearer <completion-token>
Content-Type: application/json
```

```json
{
  "uploadId": "01J8Z3K4M5N6P7Q8R9S0T1U2V3"
}
```

Server-side verification:

1. Verify the token signature, key ID (`kid`) against the active or configured previous signing secrets, expiry, route, upload ID, and storage key.
2. Verify the token upload ID matches the request body.
3. Perform a storage HEAD/stat request.
4. Verify the object exists with the expected size and content type.
5. **0.2.0 extension:** When `fileroute.validation.verify-file-signatures` is enabled (default), read up to the first 64 bytes from storage and, when the declared MIME type has a known signature rule, verify that the leading magic bytes match. Types without a known rule are not checked.
6. Reject and attempt to delete mismatched objects, including magic-byte mismatches (`422 CONTENT_TYPE_MISMATCH`).
7. Invoke the route callback synchronously.
8. Return the stored-file description and the callback result as `serverData`.

Successful response:

```json
{
  "uploadId": "01J8Z3K4M5N6P7Q8R9S0T1U2V3",
  "file": {
    "key": "uploads/user-avatar/2026/12/01J8Z3K4M5N6P7Q8R9S0T1U2V3.png",
    "originalFilename": "avatar.png",
    "size": 18342,
    "contentType": "image/png",
    "etag": "\"abc123\"",
    "publicUrl": "https://cdn.example.com/uploads/user-avatar/2026/12/01J8Z3K4M5N6P7Q8R9S0T1U2V3.png"
  },
  "serverData": {
    "avatarUrl": "https://cdn.example.com/uploads/user-avatar/2026/12/01J8Z3K4M5N6P7Q8R9S0T1U2V3.png"
  }
}
```

`publicUrl` is omitted when no public base URL is configured. The storage key is always returned. `serverData` is omitted when the callback returns `Void`.

Completion is **at-least-once**: retries may invoke the callback again. Handlers must treat `uploadId` as the idempotency key. Exactly-once delivery is not provided.

## 4. Local provider behavior

- `POST /presign` returns a starter-hosted upload target: `PUT {basePath}/local/{slug}/{uploadId}`.
- The upload target URL is relative to the origin serving the starter endpoints. A browser frontend on another origin must resolve it against the API origin, not the page origin.
- The returned headers include `Content-Type` and `Authorization: Bearer <completion-token>`. The local upload endpoint verifies the token, binds the path upload ID to the token, and requires the request content type to match the token.
- The frontend uploads bytes through the starter; local mode is development-only and does not provide direct-to-storage behavior.
- The completion token is used as the upload and completion capability.
- The local provider streams to a hidden temporary file, enforces the exact size bound into the token while writing, and moves the object into place atomically. Incomplete or rejected uploads are never visible.
- Local file serving is optional and controlled by `fileroute.local.serve-files`. When enabled, files are served from `GET {basePath}/files/{key}`. Dangerous inline types such as HTML and SVG are returned with `Content-Disposition: attachment`.
- The local root must be outside `src/`, path traversal and symbolic links must be rejected, and partial uploads must never be exposed.

### 0.2.0 extension — local signed downloads

`FileRouteStorage.presignDownload(...)` returns a relative local URL when `provider=local`:

```http
GET {basePath}/local/download/{key}?expires={epochSeconds}&signature={base64url-hmac}
```

- The signature is HMAC-SHA256 over the key and expiry using a key derived from the active `fileroute.signing-secret`. Local link verification uses constant time and checks expiry after signature.
- The endpoint works even when `fileroute.local.serve-files=false` and applies the same safe serving headers as the `/files/**` endpoint (`X-Content-Type-Options: nosniff`, `Cache-Control: private, max-age=0`, ETag when available, and `Content-Disposition: attachment` for dangerous inline types).
- A missing, malformed, tampered, or wrong-key link returns `403` with problem code `DOWNLOAD_LINK_INVALID`. A valid link past its expiry returns `410` with problem code `DOWNLOAD_LINK_EXPIRED`.
- Because it is derived from the active completion signing secret, rotating that secret or restarting with the local ephemeral secret invalidates existing local download links. S3 presigned download URLs are signed with storage credentials and expire on their own schedule.

For `provider=s3`, `FileRouteStorage.presignDownload(...)` returns an absolute presigned `GET` URL for the prefixed object instead. The starter does not expose a public download-issuing endpoint; applications authorize requests and call the `FileRouteStorage` bean server-side.

## 5. Error contract

Errors use `application/problem+json`:

```json
{
  "type": "about:blank",
  "title": "File too large",
  "status": 413,
  "detail": "avatar.png exceeds the 5 MB route limit",
  "instance": "/api/uploads/user-avatar/presign",
  "code": "FILE_TOO_LARGE",
  "route": "user-avatar",
  "uploadId": null
}
```

| Code | Typical status | Meaning |
|---|---:|---|
| `ROUTE_NOT_FOUND` | 404 | Unknown route slug |
| `UNAUTHORIZED` | 401 | Middleware rejected an unauthenticated request |
| `FORBIDDEN` | 403 | Middleware rejected an authenticated request |
| `INVALID_UPLOAD_REQUEST` | 400 | Malformed or missing request data, or token metadata above 4 KB |
| `FILE_COUNT_EXCEEDED` | 400 | More files than the route allows |
| `FILE_TOO_LARGE` | 413 | Declared or actual size exceeds the limit |
| `TYPE_NOT_ALLOWED` | 415 | Declared or actual type is not allowed |
| `TOKEN_INVALID` | 401 | Token is malformed, has a bad signature, or does not match a configured key ID (`kid`) |
| `TOKEN_EXPIRED` | 410 | Completion token has expired |
| `UPLOAD_NOT_FOUND` | 409 | Object does not exist in storage yet |
| `SIZE_MISMATCH` | 422 | Stored size differs from the token |
| `CONTENT_TYPE_MISMATCH` | 422 | Stored type differs from the token, or (0.2.0) stored magic bytes do not match the declared type |
| `DOWNLOAD_LINK_INVALID` | 403 | 0.2.0 local signed download link is missing, malformed, tampered, or signed with the wrong key |
| `DOWNLOAD_LINK_EXPIRED` | 410 | 0.2.0 local signed download link is valid but expired |
| `STORAGE_ERROR` | 502 | Storage operation failed |
| `INTERNAL_ERROR` | 500 | Unexpected server failure |

Error responses must not include tokens, presigned URLs, download URLs, secrets, stack traces, or storage credentials. Successful presign and complete responses use `Cache-Control: no-store`; applications should also return download-issuing responses with `Cache-Control: no-store`.

## 6. Configuration surface

```yaml
fileroute:
  enabled: true
  base-path: /api/uploads
  provider: local # local | s3
  signing-secret: ${FILEROUTE_SECRET}
  previous-signing-secrets: []
  upload-url-ttl: 15m
  completion-token-ttl: 1h
  download-url-ttl: 15m
  cors:
    allowed-origins:
      - http://localhost:5173
  limits:
    max-file-size: 50MB
  s3:
    bucket: my-app-bucket
    region: ap-south-1
    endpoint: https://<account>.r2.cloudflarestorage.com
    path-style-access: false
    prefix: uploads/
    public-base-url: https://cdn.example.com
    presigned-post: false
  validation:
    verify-file-signatures: true
  cleanup:
    enabled: false
    stale-temp-age: 24h
    interval: 1h
  local:
    root: .fileroute/uploads
    public-base-url: http://localhost:8080/api/uploads/files
    serve-files: true
```

Rules:

- `provider=s3` requires bucket, region, and a signing secret.
- `provider=local` may omit the secret; an ephemeral secret is generated with a warning. Local completion tokens and signed download links do not survive a restart in that case.
- `fileroute.previous-signing-secrets` is verification-only; each entry must be at least 32 bytes, non-blank, unique, and different from the active secret. New tokens are signed only with the active secret.
- Route limits cannot exceed `fileroute.limits.max-file-size`.
- `fileroute.download-url-ttl` defaults to 15 minutes and accepts values greater than zero up to 7 days. `FileRouteStorage.presignDownload(key, ttl)` applies the same bounds per call.
- Storage credentials come from the AWS default chain or user-provided `S3Client` / `S3Presigner` / `AwsCredentialsProvider` beans, not from this YAML. Presigned POST signing resolves credentials from the configured `AwsCredentialsProvider`.
- CORS for the starter endpoints is separate from bucket CORS. Bucket CORS must allow the browser `PUT` and signed headers by default, or `POST` when `fileroute.s3.presigned-post=true`, and `GET` if frontend code fetches signed download URLs cross-origin.
- By default a presigned `PUT` cannot enforce size before upload. 0.2.0 adds opt-in `fileroute.s3.presigned-post=true`, which signs a POST policy with exact `content-length-range` so oversized or truncated bodies are rejected at storage. Completion still verifies existence, size, content type, and magic bytes and deletes mismatches best-effort.
- `fileroute.cleanup.enabled=true` is only valid for `provider=local` and sweeps stale managed temporary files from the local temp directory. S3-compatible storage relies on bucket lifecycle rules rather than a starter cleanup job.
- No WebFlux, multipart/resumable upload protocol, or built-in background S3 cleanup is provided.

## 7. Frozen v0.1 decisions and 0.2.0 boundaries

- Spring Boot 4.2, servlet MVC only.
- Batch presign, per-file complete.
- Synchronous callback, at-least-once, typed `serverData`.
- JWT HS256 completion token with typed metadata as defined in ADR-0001. 0.2.0 adds a derived `kid` header and `previous-signing-secrets` verification without changing the claims or token transport.
- Presigned `PUT` remains the default; 0.2.0 adds opt-in presigned `POST` with exact `content-length-range`. Resumable/multipart uploads and S3 background cleanup are still not provided.
- Private storage by default; public URL only when configured. 0.2.0 adds application-issued time-limited download URLs (`FileRouteStorage`) for S3 and local storage; authorization before issuing remains the application's responsibility.
- Minimal TypeScript helper remains repository/sample code, not a published npm/React package; route slugs and callback result types are not generated.
- Magic-byte validation is a consistency check, not malware scanning, full file parsing, or image sanitization.
