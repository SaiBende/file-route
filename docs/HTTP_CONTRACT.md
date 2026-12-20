# File Route HTTP Contract — v0.1.0

- **Status:** Frozen for v0.1.0
- **Scope:** Spring Boot 4.2, servlet MVC
- **Base path:** Configurable via `fileroute.base-path`, default `/api/uploads`

All request and response bodies are JSON unless stated otherwise. Sizes are bytes. Timestamps are ISO-8601 UTC. Route slugs match `[a-z0-9](?:[a-z0-9-]*[a-z0-9])?`.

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

- send the returned `headers` exactly, without adding or changing signed headers
- use the returned `method`
- upload the bytes to the returned `url`
- keep the completion token out of URLs and logs

For local storage, the URL points to the starter's local upload endpoint and the headers include `Authorization: Bearer <completion-token>`.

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

1. Verify the token signature, expiry, route, upload ID, and storage key.
2. Verify the token upload ID matches the request body.
3. Perform a storage HEAD/stat request.
4. Verify the object exists with the expected size and content type.
5. Reject and attempt to delete mismatched objects.
6. Invoke the route callback synchronously.
7. Return the stored-file description and the callback result as `serverData`.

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
| `TOKEN_INVALID` | 401 | Token is malformed or has a bad signature |
| `TOKEN_EXPIRED` | 410 | Completion token has expired |
| `UPLOAD_NOT_FOUND` | 409 | Object does not exist in storage yet |
| `SIZE_MISMATCH` | 422 | Stored size differs from the token |
| `CONTENT_TYPE_MISMATCH` | 422 | Stored type differs from the token |
| `STORAGE_ERROR` | 502 | Storage operation failed |
| `INTERNAL_ERROR` | 500 | Unexpected server failure |

Error responses must not include tokens, presigned URLs, secrets, stack traces, or storage credentials.

## 6. Configuration surface

```yaml
fileroute:
  enabled: true
  base-path: /api/uploads
  provider: local # local | s3
  signing-secret: ${FILEROUTE_SECRET}
  upload-url-ttl: 15m
  completion-token-ttl: 1h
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
  local:
    root: .fileroute/uploads
    public-base-url: http://localhost:8080/api/uploads/files
    serve-files: true
```

Rules:

- `provider=s3` requires bucket, region, and a signing secret.
- `provider=local` may omit the secret; an ephemeral secret is generated with a warning.
- Route limits cannot exceed `fileroute.limits.max-file-size`.
- Storage credentials come from the AWS default chain or a user-provided `S3Client` bean, not from this YAML.
- CORS for the starter endpoints is separate from bucket CORS. Bucket CORS must allow the browser `PUT` and signed headers.
- A presigned PUT cannot enforce size before upload. v0.1 validates after upload and deletes rejected objects; presigned POST policies are deferred to v0.2.

## 7. Frozen v0.1 decisions

- Spring Boot 4.2, servlet MVC only.
- Batch presign, per-file complete.
- Synchronous callback, at-least-once, typed `serverData`.
- JWT HS256 completion token with typed metadata as defined in ADR-0001.
- Presigned `PUT`; v0.2 may add presigned POST and multipart/resumable uploads.
- Private storage by default; public URL only when configured.
- Minimal TypeScript helper lives in the repo/sample for v0.1; a published React package is v0.2.
