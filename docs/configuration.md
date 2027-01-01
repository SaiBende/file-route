# Configuration Reference

All starter settings use the `fileroute` prefix. Spring Boot's relaxed binding applies, so the same keys can be supplied in `application.yml`, `application-{profile}.yml`, command-line arguments, or environment variables such as `FILEROUTE_SIGNING_SECRET` and `FILEROUTE_S3_BUCKET`.

The starter validates configuration at startup and fails fast with property-specific errors. It never logs the signing secret, completion tokens, presigned URLs, or storage credentials.

## Local development example

```yaml
fileroute:
  enabled: true
  base-path: /api/uploads
  provider: local
  # Omit for an ephemeral development secret, or supply a stable secret:
  # signing-secret: ${FILEROUTE_SIGNING_SECRET}
  upload-url-ttl: 15m
  completion-token-ttl: 1h
  download-url-ttl: 15m
  cors:
    allowed-origins:
      - http://localhost:5173
  limits:
    max-file-size: 50MB
  local:
    root: .fileroute/uploads
    public-base-url: http://localhost:8080/api/uploads/files
    serve-files: true
```

## S3-compatible example

```yaml
fileroute:
  enabled: true
  base-path: /api/uploads
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  upload-url-ttl: 15m
  completion-token-ttl: 1h
  download-url-ttl: 15m
  # Optional during signing-secret rotation; verification only.
  # previous-signing-secrets: ${FILEROUTE_PREVIOUS_SIGNING_SECRETS}
  cors:
    allowed-origins:
      - https://app.example.com
  limits:
    max-file-size: 50MB
  s3:
    bucket: ${S3_BUCKET}
    region: ${S3_REGION}
    # endpoint: https://<account-id>.r2.cloudflarestorage.com
    path-style-access: false
    prefix: uploads/
    public-base-url: ${S3_PUBLIC_BASE_URL:}
    presigned-post: false
```

Storage credentials are not starter properties. The default `S3Client` and `S3Presigner` use the AWS default credentials chain, or you can provide your own beans. `AwsCredentialsProvider` is also auto-configured and is used to sign presigned POST policies. See [S3, R2, and MinIO setup](s3-setup.md).

## Core properties

| Property | Default | Description |
|---|---|---|
| `fileroute.enabled` | `true` | Enables the starter's servlet auto-configuration and endpoints. Set to `false` to disable them. |
| `fileroute.base-path` | `/api/uploads` | Base path for config, presign, complete, local upload, and local file endpoints. Must be a clean absolute path. |
| `fileroute.provider` | `local` | Storage provider: `local` or `s3`. Other values fail startup. |
| `fileroute.signing-secret` | none | Active HS256 completion-token signing secret, at least 32 bytes of UTF-8. Required for `s3`; optional for `local`. |
| `fileroute.previous-signing-secrets` | empty | Verification-only signing secrets accepted during rotation. Each must be at least 32 bytes, non-blank, not the active secret, and not duplicated. |
| `fileroute.upload-url-ttl` | `15m` | Presigned upload target lifetime. Must be greater than zero. |
| `fileroute.completion-token-ttl` | `1h` | Completion-token lifetime. Must be greater than zero. |
| `fileroute.download-url-ttl` | `15m` | Default lifetime of download URLs issued by `FileRouteStorage`. Must be greater than zero and at most 7 days. |

### `fileroute.base-path`

The path must:

- start with `/`;
- not contain `//`, `..`, `?`, `#`, `\`, or a `/.` segment;
- not end with `/`, except when the path is exactly `/`;
- not have leading or trailing whitespace.

The controller mapping and the local upload/file URLs use this value. If you change it, update frontend calls and `fileroute.local.public-base-url` to match.

### `fileroute.signing-secret`

The value is measured as UTF-8 bytes, not characters. It must be at least 32 bytes.

- With `provider=s3`, a missing or short secret fails startup.
- With `provider=local`, omitting the secret generates a random ephemeral secret and logs a warning. Tokens do not survive a restart and are not shared between instances.
- Changing the secret without configuring previous secrets invalidates all outstanding completion tokens. Local signed download links are always invalidated when the active secret changes.
- Each token carries a `kid` header derived from its signing secret. New tokens use the active secret; previous secrets in `fileroute.previous-signing-secrets` only verify older tokens.
- Upgrade note: tokens issued by 0.1.x lack a `kid` header and are rejected by 0.2.0 as `TOKEN_INVALID`; previous secrets do not change that. Drain in-flight uploads before completing a rolling upgrade from 0.1.x.
- Use a cryptographically strong value from a secret manager or a command such as `openssl rand -base64 48`. Never commit the value or put it in this YAML.

The token is signed, not encrypted. Its claims and middleware metadata are visible to the browser. See [ADR-0001](adr/0001-completion-token-and-metadata.md) and [Security and limitations](security.md) for the rotation procedure.

### Upload, completion, and download lifetimes

The presign response includes an `expiresAt` timestamp based on `fileroute.upload-url-ttl`.

- In `s3` mode, this is the lifetime of the presigned PUT signature or POST policy. A client must finish the upload before it expires.
- In `local` mode, the upload endpoint verifies the completion token, so the completion-token expiry is the effective limit for both uploading and completing. Keep `completion-token-ttl` at least as long as `upload-url-ttl`.
- The completion token may outlive the upload URL so an upload can still be completed after a long transfer.
- Completion is at-least-once for as long as the token is valid. Use `uploadId` as the callback idempotency key.
- `fileroute.download-url-ttl` is the default lifetime for `FileRouteStorage.presignDownload(key)`. The overload `presignDownload(key, ttl)` accepts a per-call TTL; both are capped at 7 days. S3 presigned GET signatures also cap at 7 days.

### Signed download URLs

The starter auto-configures a `FileRouteStorage` bean backed by the active storage provider. Your application must authorize access to the key before issuing a link:

```java
import io.github.saibende.fileroute.FileRouteStorage;
import io.github.saibende.fileroute.spi.PresignedDownload;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AvatarDownloads {
  private final FileRouteStorage storage;

  AvatarDownloads(FileRouteStorage storage) {
    this.storage = storage;
  }

  @GetMapping("/avatars/{key}/download")
  ResponseEntity<Map<String, String>> download(@PathVariable String key) {
    // Authorize the current user for this key before issuing the link.
    PresignedDownload download = storage.presignDownload(key);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(Map.of(
            "url", download.url().toString(),
            "expiresAt", download.expiresAt().toString()));
  }
}
```

- S3 returns an absolute presigned GET URL for the prefixed object.
- Local mode returns a relative URL such as `{base-path}/local/download/{key}?expires=...&signature=...`; resolve it against the API origin in the browser.
- Local signatures use the active signing secret, so changing it invalidates outstanding local links. S3 links expire according to their own signature.
- Download URLs are bearer capabilities. Never log them or send them to analytics; treat them like completion tokens.

## CORS properties

| Property | Default | Description |
|---|---|---|
| `fileroute.cors.allowed-origins` | empty | Browser origins allowed to call the starter's own endpoints. |

Each entry must be an exact `http` or `https` origin with a host and no path, query, fragment, or credentials. Wildcards are not accepted by the validator.

When the list is non-empty, the starter registers a Spring MVC CORS mapping for `{base-path}/**` with:

- methods `GET`, `POST`, `PUT`, and `OPTIONS`;
- request headers `Authorization`, `Content-Type`, and `Accept`;
- a preflight cache age of 3600 seconds.

The mapping does **not** enable credentialed CORS (`allowCredentials`). If you use cross-origin cookies, configure CORS and CSRF explicitly in Spring Security rather than relying on this list. Custom headers such as `X-Dev-User` also need custom CORS configuration when the frontend is cross-origin.

This setting is separate from bucket CORS. The browser's direct PUT or POST to S3/R2/MinIO is governed by the bucket's CORS policy, not by Spring MVC. Local signed download URLs (`GET {base-path}/local/download/**`) are covered by the starter's mapping. See [S3, R2, and MinIO setup](s3-setup.md).

## Limit properties

| Property | Default | Description |
|---|---|---|
| `fileroute.limits.max-file-size` | `50MB` | Global per-file size limit. Must be greater than zero. |

The global limit is the default for every route and the upper bound for a route's `@FileRoute(maxSize = ...)`. Route limits that exceed it fail startup. There is no separate aggregate batch-size property; the presign request is also bounded by each route's `maxFiles`.

Size and MIME values use Spring's usual formats: `DataSize` strings such as `512KB`, `5MB`, or `1GB`, and standard MIME types such as `image/png`.

## Local provider properties

These settings are validated when `fileroute.provider=local`.

| Property | Default | Description |
|---|---|---|
| `fileroute.local.root` | `.fileroute/uploads` | Local directory for uploaded objects. Created at startup if absent. |
| `fileroute.local.public-base-url` | none | Optional base URL used to build public file URLs. |
| `fileroute.local.serve-files` | `true` | Whether the starter serves stored files from `GET {base-path}/files/{key}`. |

### `fileroute.local.root`

- The path may be relative or absolute. It is normalized to an absolute path at startup.
- It must not contain a path segment named `src`.
- It must not be a symbolic link, and an existing path must be a directory.
- The starter creates the root and internal `.fileroute-tmp` and `.fileroute-meta` directories.
- Object keys are validated segment by segment, resolved beneath the root, and checked for path traversal and symbolic links.
- Uploads stream to hidden temporary files, enforce the declared size while writing, and move into place atomically. Partial uploads are not served.

Local storage is for development only. It is not designed for multiple application instances, shared-disk coordination, or production retention requirements.

### Local temporary-file cleanup

Interrupted local uploads can leave `upload-*.part` or `metadata-*.part` files in the hidden `.fileroute-tmp` directory. The starter can optionally sweep stale temporary files:

| Property | Default | Description |
|---|---|---|
| `fileroute.cleanup.enabled` | `false` | Enables the periodic local temporary-file sweep. Only valid when `fileroute.provider=local`. |
| `fileroute.cleanup.stale-temp-age` | `24h` | Age after which an abandoned temporary file becomes eligible for removal. Must be greater than zero. |
| `fileroute.cleanup.interval` | `1h` | Delay between sweeps. The first sweep runs after one interval. Must be greater than zero. |

```yaml
fileroute:
  cleanup:
    enabled: true
    stale-temp-age: 24h
    interval: 1h
```

The sweep only removes stale managed temporary files from `.fileroute-tmp`. It skips files belonging to active uploads, never deletes completed objects or metadata, and ignores unrelated files. Keep `stale-temp-age` longer than the longest upload your application allows. Cleanup is disabled by default and is rejected when `fileroute.provider=s3`; use bucket lifecycle rules for S3-compatible storage instead.

### `fileroute.local.public-base-url`

When set, the callback's `StoredFile.publicUrl()` and the complete response's `file.publicUrl` are built as:

```text
{public-base-url}/{URL-encoded storage key}
```

For the starter's local file endpoint, use a value like:

```yaml
fileroute:
  local:
    public-base-url: http://localhost:8080/api/uploads/files
```

The value must be an absolute `http` or `https` URL without credentials, a query, or a fragment. A path is allowed; trailing slashes are removed. If it is omitted, `publicUrl` is omitted from the response.

The URL is only a formatted URL. The starter does not verify that another server serves it. If `serve-files=false`, do not point this at the disabled local endpoint.

### `fileroute.local.serve-files`

When enabled, `GET {base-path}/files/{key}` serves stored local objects with:

- the stored content type;
- `X-Content-Type-Options: nosniff`;
- `Cache-Control: private, max-age=0`;
- an ETag when available;
- `Content-Disposition: attachment` for dangerous inline types such as HTML, XHTML, XML, SVG, and JavaScript.

When disabled, the endpoint returns 404. Signed local download links at `GET {base-path}/local/download/{key}?expires=...&signature=...` remain available when `serve-files=false` and use the same headers. Invalid or tampered links return `403 DOWNLOAD_LINK_INVALID`; valid expired links return `410 DOWNLOAD_LINK_EXPIRED`. This is a development convenience, not a hardened production file service. See [Security and limitations](security.md).

## S3 provider properties

These settings are validated when `fileroute.provider=s3`. The full setup, CORS, and IAM guidance is in [S3, R2, and MinIO setup](s3-setup.md).

| Property | Default | Description |
|---|---|---|
| `fileroute.s3.bucket` | none | Required bucket name. |
| `fileroute.s3.region` | none | Required region. Use `auto` for Cloudflare R2; use a region matching the server for AWS S3 or MinIO. |
| `fileroute.s3.endpoint` | none | Optional custom S3 endpoint for R2, MinIO, or another compatible service. Omit for AWS S3. |
| `fileroute.s3.path-style-access` | `false` | Use path-style bucket addressing. Typically `true` for MinIO. |
| `fileroute.s3.prefix` | none | Optional relative object-key prefix. |
| `fileroute.s3.public-base-url` | none | Optional public or CDN base URL used to build object URLs. |
| `fileroute.s3.presigned-post` | `false` | Return presigned `POST` form targets with `content-length-range` instead of presigned `PUT` URLs. |

### `fileroute.s3.presigned-post`

When enabled, each upload target has `method: "POST"`, an empty `headers` map, and a `fields` map containing the signed form fields (`key`, `Content-Type`, algorithm, credential, date, optional session token, `policy`, and signature). The policy enforces the exact declared size with `["content-length-range", size, size]` and expires at `expiresAt`.

The browser submits `multipart/form-data`: append every entry in `fields` in order, then append the file part named `file` last. Do not set a manual `Content-Type` header; the browser must generate the multipart boundary. Bucket CORS must allow `POST` in this mode. Signing uses the auto-configured `AwsCredentialsProvider` bean (AWS default chain by default). See [Presigned POST uploads](s3-setup.md#presigned-post-uploads).

### `fileroute.s3.endpoint`

The value must be an absolute `http` or `https` URL without credentials, a query, or a fragment. A path is allowed. Examples:

- AWS S3: omit the property.
- Cloudflare R2: `https://<account-id>.r2.cloudflarestorage.com`.
- MinIO: `http://localhost:9000` (or your server's URL).

The endpoint must be reachable by the application for HEAD and DELETE operations. It is also used by the default presigner when constructing upload URLs.

### `fileroute.s3.path-style-access`

AWS S3 normally uses virtual-hosted-style bucket URLs. MinIO commonly requires path-style access:

```yaml
fileroute:
  s3:
    path-style-access: true
```

Set the same style consistently for the S3 client and presigner. If you supply one custom bean and let the starter create the other, make sure their endpoint and addressing configuration agree.

### `fileroute.s3.prefix`

The prefix is applied to every storage operation while the provider-neutral key stays unprefixed in API responses.

```text
complete response key:  user-avatar/2026/12/{uploadId}.png
stored bucket object:   uploads/user-avatar/2026/12/{uploadId}.png
```

Rules:

- It must be a relative object-key prefix.
- It must not start with `/`, contain `//`, a backslash, `?`, `#`, or `.`/`..` path segments.
- Trailing slashes are normalized; for example, `uploads/` and `uploads` both become `uploads/`.
- Leave it unset or empty to store objects at the bucket root.

A prefix is not a security boundary. Use bucket policies and least-privilege IAM for access control.

### `fileroute.s3.public-base-url`

When set, the public URL is:

```text
{public-base-url}/{URL-encoded full prefixed object key}
```

The value must be an absolute `http` or `https` URL without credentials, a query, or a fragment; a path is allowed and trailing slashes are removed. The property only formats a URL; it does not make the bucket public, grant read permission, or create a CDN. If the bucket is private and no public/CDN base is configured, `publicUrl` is omitted.

## Validation properties

These settings apply to both providers at completion.

| Property | Default | Description |
|---|---|---|
| `fileroute.validation.verify-file-signatures` | `true` | Check leading magic bytes against the declared MIME type for supported types. A mismatch returns `422 CONTENT_TYPE_MISMATCH` and attempts to delete the stored object. |

Magic-byte validation covers common image, document, archive, audio, and video types; types without a rule are not inspected. It is not malware scanning or full file validation. See [Security and limitations](security.md#mime-types-magic-bytes-and-file-content).

## Bean overrides and auto-configuration

The starter activates only for servlet web applications and backs off where an application provides its own beans.

| Bean | Default behavior | Override effect |
|---|---|---|
| `StorageProvider` | Local or S3 provider based on `fileroute.provider`. | A custom `StorageProvider` bean replaces the default provider. The default S3 client/presigner auto-configuration also backs off. Custom providers must override `presignDownload` to support downloads. |
| `FileRouteStorage` | Download URL service backed by the active `StorageProvider`. | A custom bean replaces the download URL service. |
| `S3Client` | Created when `provider=s3` and no `StorageProvider` bean exists. | A custom `S3Client` is used for HEAD verification, deletion, and magic-byte prefix reads. |
| `S3Presigner` | Created when `provider=s3` and no `StorageProvider` bean exists. | A custom `S3Presigner` is used for presigned PUT uploads and GET downloads. |
| `AwsCredentialsProvider` | Default AWS credentials provider chain when `provider=s3` and no bean exists. | Used to resolve credentials for presigned POST policy signing. |
| `UploadTokenService` | HS256 JWT implementation. | A custom bean replaces token issue/verification; it must preserve signature, expiry, key rotation semantics, and metadata security properties. |

If you customize `S3Client`, `S3Presigner`, or `AwsCredentialsProvider`, keep the bucket, region, endpoint, path-style, and credentials semantics aligned. The starter's validation of `fileroute.s3` still applies when `provider=s3`. Presigned POST signing uses `AwsCredentialsProvider` rather than `S3Presigner`; a custom `S3Presigner` alone does not configure POST credentials. Request checksum behavior should remain compatible with browser-presigned PUTs; do not force signed checksum headers that the browser cannot send.

`fileroute.enabled=false` disables the starter's auto-configuration and HTTP endpoints. It does not turn the route classes into a general-purpose upload library.

## Startup diagnostics

The starter logs active configuration without secrets:

```text
FileRoute starter active [provider=local, basePath=/api/uploads]
FileRoute settings [uploadUrlTtl=PT15M, completionTokenTtl=PT1H, downloadUrlTtl=PT15M, maxFileSize=52428800B, corsOrigins=1]
FileRoute registry initialized [routes=1, slugs=[user-avatar]]
```

Local mode also logs a development-only warning, and local mode without a configured secret logs a warning about the ephemeral signing secret. S3 mode logs the bucket, region, endpoint/public-URL configuration flags, and whether presigned POST is enabled, but never credentials. Signed URLs, POST fields, and their signatures are never logged.

If validation fails, fix every reported property and restart. Common causes are a signing secret under 32 bytes, a previous signing secret that is blank, too short, duplicated, or equal to the active secret, a download URL TTL over 7 days, `fileroute.cleanup.enabled=true` with `provider=s3`, an S3 provider without a bucket or region, a route limit above the global limit, a base path with a trailing slash, or a local root under `src`.

## Related documentation

- [Quickstart](quickstart.md)
- [S3, R2, and MinIO setup](s3-setup.md)
- [Frontend integration](frontend-integration.md)
- [Security and limitations](security.md)
- [HTTP contract](HTTP_CONTRACT.md)
