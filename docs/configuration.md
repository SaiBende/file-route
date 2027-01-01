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
```

Storage credentials are not starter properties. The default `S3Client` and `S3Presigner` use the AWS default credentials chain, or you can provide your own beans. See [S3, R2, and MinIO setup](s3-setup.md).

## Core properties

| Property | Default | Description |
|---|---|---|
| `fileroute.enabled` | `true` | Enables the starter's servlet auto-configuration and endpoints. Set to `false` to disable them. |
| `fileroute.base-path` | `/api/uploads` | Base path for config, presign, complete, local upload, and local file endpoints. Must be a clean absolute path. |
| `fileroute.provider` | `local` | Storage provider: `local` or `s3`. Other values fail startup. |
| `fileroute.signing-secret` | none | HS256 completion-token signing secret, at least 32 bytes of UTF-8. Required for `s3`; optional for `local`. |
| `fileroute.upload-url-ttl` | `15m` | Presigned upload target lifetime. Must be greater than zero. |
| `fileroute.completion-token-ttl` | `1h` | Completion-token lifetime. Must be greater than zero. |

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
- Changing the secret invalidates all outstanding completion tokens.
- Use a cryptographically strong value from a secret manager or a command such as `openssl rand -base64 48`. Never commit the value or put it in this YAML.

The token is signed, not encrypted. Its claims and middleware metadata are visible to the browser. See [ADR-0001](adr/0001-completion-token-and-metadata.md).

### Upload and completion lifetimes

The presign response includes an `expiresAt` timestamp based on `fileroute.upload-url-ttl`.

- In `s3` mode, this is the lifetime of the presigned URL signature. A client must finish the PUT before it expires.
- In `local` mode, the upload endpoint verifies the completion token, so the completion-token expiry is the effective limit for both uploading and completing. Keep `completion-token-ttl` at least as long as `upload-url-ttl`.
- The completion token may outlive the upload URL so an upload can still be completed after a long transfer.
- Completion is at-least-once for as long as the token is valid. Use `uploadId` as the callback idempotency key.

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

This setting is separate from bucket CORS. The browser's direct PUT to S3/R2/MinIO is governed by the bucket's CORS policy, not by Spring MVC. See [S3, R2, and MinIO setup](s3-setup.md).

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

When disabled, the endpoint returns 404. This is a development convenience, not a hardened production file service. See [Security and limitations](security.md).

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

## Bean overrides and auto-configuration

The starter activates only for servlet web applications and backs off where an application provides its own beans.

| Bean | Default behavior | Override effect |
|---|---|---|
| `StorageProvider` | Local or S3 provider based on `fileroute.provider`. | A custom `StorageProvider` bean replaces the default provider. The default S3 client/presigner auto-configuration also backs off. |
| `S3Client` | Created when `provider=s3` and no `StorageProvider` bean exists. | A custom `S3Client` is used for HEAD verification and deletion. |
| `S3Presigner` | Created when `provider=s3` and no `StorageProvider` bean exists. | A custom `S3Presigner` is used for presigning. |
| `UploadTokenService` | HS256 JWT implementation. | A custom bean replaces token issue/verification; it must preserve signature, expiry, and metadata security properties. |

If you customize `S3Client` or `S3Presigner`, keep the bucket, region, endpoint, path-style, and credentials semantics aligned. The starter's validation of `fileroute.s3` still applies when `provider=s3`. Request checksum behavior should remain compatible with browser-presigned PUTs; do not force signed checksum headers that the browser cannot send.

`fileroute.enabled=false` disables the starter's auto-configuration and HTTP endpoints. It does not turn the route classes into a general-purpose upload library.

## Startup diagnostics

The starter logs active configuration without secrets:

```text
FileRoute starter active [provider=local, basePath=/api/uploads]
FileRoute settings [uploadUrlTtl=PT15M, completionTokenTtl=PT1H, maxFileSize=52428800B, corsOrigins=1]
FileRoute registry initialized [routes=1, slugs=[user-avatar]]
```

Local mode also logs a development-only warning, and local mode without a configured secret logs a warning about the ephemeral signing secret. S3 mode logs whether an endpoint and public URL are configured, but not credentials.

If validation fails, fix every reported property and restart. Common causes are a signing secret under 32 bytes, an S3 provider without a bucket or region, a route limit above the global limit, a base path with a trailing slash, or a local root under `src`.

## Related documentation

- [Quickstart](quickstart.md)
- [S3, R2, and MinIO setup](s3-setup.md)
- [Frontend integration](frontend-integration.md)
- [Security and limitations](security.md)
- [HTTP contract](HTTP_CONTRACT.md)
