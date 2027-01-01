# Quickstart

This guide takes a new developer from a clean checkout to a working upload in the browser, then shows how to add the starter to an existing Spring Boot application.

For the full configuration surface, see [configuration.md](configuration.md). For S3-compatible storage, see [s3-setup.md](s3-setup.md). For contribution and security-reporting guidance, see [CONTRIBUTING.md](../CONTRIBUTING.md) and [SECURITY.md](../SECURITY.md).

## 1. Run the included sample

### Requirements

- Java 17 or newer.
- The included Maven wrapper (`mvnw` / `mvnw.cmd`); a separate Maven installation is not required.
- A modern browser.
- Optional: Docker for the MinIO Testcontainers integration test. The test is skipped when Docker is unavailable.
- No AWS credentials are needed for the default local profile.

### Build

Windows PowerShell:

```powershell
.\mvnw.cmd -B clean install -DskipTests
```

macOS or Linux:

```bash
./mvnw -B clean install -DskipTests
```

`-DskipTests` keeps the first run short. Run the full suite later with `clean install`; it also checks formatting and runs the sample application tests.

### Start

```powershell
.\mvnw.cmd -pl sample-app spring-boot:run
```

The sample uses the `local` profile by default. Startup should log a route registry with one route and a warning that local file storage is for development only. The API is available at `http://localhost:8080`.

### Upload an avatar

Open [http://localhost:8080](http://localhost:8080), leave the **Dev user** field as `demo-user`, choose a JPEG, PNG, or WebP image up to 5 MB, and click **Upload avatar**.

The page first loads `GET /api/uploads/user-avatar/config` for the public route limits, then performs four steps:

| Step | Request | What happens |
|---|---|---|
| Presign | `POST /api/uploads/user-avatar/presign` | Route limits are checked; middleware requires the dev user; one upload target and completion token are issued. |
| Upload bytes | `PUT /api/uploads/local/user-avatar/{uploadId}` | The browser sends the bytes with the exact returned headers. Local mode enforces the declared size while writing. |
| Complete | `POST /api/uploads/user-avatar/complete` | The completion token, stored object, content type, and magic bytes are verified; the route callback runs. |
| Callback result | Response from complete | The page displays `serverData`, including the dev user, storage key, verified size, content type, ETag, public URL, and a short-lived signed download URL. |

The uploaded file is stored under `fileroute.local.root` (default `.fileroute/uploads` relative to the running process) and served from:

```text
http://localhost:8080/api/uploads/files/{key}
```

The sample callback also issues a signed download link with `FileRouteStorage`:

```text
/api/uploads/local/download/{key}?expires=...&signature=...
```

That link expires after `fileroute.download-url-ttl` (default 15 minutes), works even when `serve-files=false`, and returns `403 DOWNLOAD_LINK_INVALID` for a tampered link or `410 DOWNLOAD_LINK_EXPIRED` once expired.

The local provider keeps internal temporary and metadata directories under the same root. Leave them alone while the application is running. If a local process is interrupted mid-upload, opt in to the temporary-file sweep with `fileroute.cleanup.enabled=true` (see [Configuration reference](configuration.md)); it removes only stale managed temp files and never deletes completed uploads.

### See the error contract

Clear the **Dev user** field and upload again. The sample's development-only filter does not provide a principal, so route middleware throws `UploadUnauthorizedException` and the server returns:

```json
{
  "type": "about:blank",
  "title": "Unauthorized",
  "status": 401,
  "detail": "Authentication is required to use this upload route",
  "instance": "/api/uploads/user-avatar/presign",
  "code": "UNAUTHORIZED",
  "route": "user-avatar",
  "uploadId": null
}
```

The browser renders the safe detail. The server does not include tokens, presigned URLs, stack traces, or storage credentials in the response.

### Stop

Press `Ctrl+C` in the terminal. You can remove `.fileroute/uploads` when you no longer need the demo files; it is ignored by git.

## 2. Add the starter to an application

The starter targets Spring Boot 4.2 servlet MVC on Java 17+. It is not a WebFlux starter.

### Add the dependency

```xml
<dependency>
    <groupId>io.github.saibende</groupId>
    <artifactId>file-route-spring-boot-starter</artifactId>
    <version>0.2.0</version>
</dependency>
```

`0.2.0` is the prepared hardening release and is not yet available on Maven Central; `0.1.1` is currently published. Until `0.2.0` is published, use `0.1.1` or run `./mvnw install` (`.\mvnw.cmd install` on Windows) to install the local checkout. Users upgrading from `0.1.0` should use at least `0.1.1` to pick up the Spring Boot 4.2.1 and Apache Tomcat 11.0.30 security update.

### Declare a route

A `@FileRouter` is a regular Spring component. Each `@FileRoute` method must be public, non-static, take no arguments, and return a `FileRouteHandler<M, R>` with concrete metadata and result types.

```java
package com.example.uploads;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouter;

@FileRouter
public class UploadRoutes {

  @FileRoute(
      slug = "user-avatar",
      description = "User profile avatar",
      maxSize = "5MB",
      maxFiles = 1,
      allowedTypes = {"image/jpeg", "image/png", "image/webp"})
  public FileRouteHandler<AvatarMetadata, AvatarResult> avatarUpload() {
    return new FileRouteHandler<>(
        context -> new AvatarMetadata(context.requirePrincipal().id()),
        (file, metadata) ->
            new AvatarResult(
                file.uploadId(),
                metadata.userId(),
                file.key(),
                file.publicUrl().orElse(null)));
  }

  public record AvatarMetadata(String userId) {}

  public record AvatarResult(String uploadId, String userId, String key, String avatarUrl) {}
}
```

What to know:

- The route method is called once during startup. Build the handler there and capture injected services in its lambdas; do not perform request-specific work in the route method.
- Middleware runs once per presign batch, not once per file.
- Metadata is serialized into the completion token, visible to the browser, and capped at 4 KB. Keep only IDs or similarly non-sensitive data there.
- The completion callback runs synchronously after the stored object has been verified, including size, content type, and (by default) leading magic bytes for supported types. Its return value is serialized as `serverData`.
- Completion is at-least-once. Use `file.uploadId()` as the idempotency key and delegate side effects to an idempotent, transactional service where appropriate.
- A servlet principal is mapped to `UploadPrincipal` by name. Spring Security's anonymous token is ignored. If your application has no principal, `requirePrincipal()` throws `UploadUnauthorizedException` (401). Throw `UploadForbiddenException` when an authenticated principal is not allowed to use the route (403).
- If you do not need metadata, use `FileRouteHandler.withoutMetadata(...)`.

The route's effective `maxSize` defaults to `fileroute.limits.max-file-size` when `maxSize` is omitted. An explicit route limit cannot exceed the global limit. Route slugs must match `[a-z0-9](?:[a-z0-9-]*[a-z0-9])?` and be unique.

### Configure local storage

```yaml
fileroute:
  provider: local
  local:
    root: .fileroute/uploads
    public-base-url: http://localhost:8080/api/uploads/files
    serve-files: true
```

With the local provider, `fileroute.signing-secret` may be omitted for development. The starter generates an ephemeral secret and logs a warning. That means:

- Completion tokens and local signed download links become invalid after an application restart.
- Multiple application instances will not accept each other's tokens or local download links.
- The local filesystem provider is not suitable for production.

For stable development or shared environments, provide a secret of at least 32 bytes through an environment variable or secret manager:

```yaml
fileroute:
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
```

Do not put the secret value in YAML, source control, or logs. For production, use the `s3` provider; see [S3, R2, and MinIO setup](s3-setup.md).

### Start the application

Start your Spring Boot application as usual and check the startup log for:

```text
FileRoute starter active [provider=local, basePath=/api/uploads]
FileRoute registry initialized [routes=1, slugs=[user-avatar]]
```

The public route config is now available at:

```text
GET http://localhost:8080/api/uploads/user-avatar/config
```

The browser flow is described in [Frontend integration](frontend-integration.md). The repository's [file-route-client.ts](../frontend/file-route-client.ts) helper implements config, presign, PUT or presigned POST upload, and complete without a framework dependency, and includes types/URL resolution for signed downloads.

To issue signed download links from your own endpoint, authorize the request and call the `FileRouteStorage` bean. See [Configuration reference](configuration.md#signed-download-urls).

## 3. Switch to S3-compatible storage

At minimum, set the provider and signing secret, configure the bucket and region, and provide storage credentials through the AWS default chain:

```yaml
fileroute:
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  s3:
    bucket: ${S3_BUCKET}
    region: ${S3_REGION}
    prefix: uploads/
```

Then configure bucket CORS for browser uploads (`PUT` by default, `POST` if you enable presigned POST) and grant the application credentials the required object permissions, including `s3:GetObject` for HEAD verification, magic-byte reads, and presigned downloads. Do not put AWS access keys in this file. Follow [S3, R2, and MinIO setup](s3-setup.md).

Optionally enable presigned POST with exact bucket-enforced size limits:

```yaml
fileroute:
  s3:
    presigned-post: true
```

The sample application has an `s3` profile that reads `SAMPLE_S3_*` environment variables:

```powershell
$env:SAMPLE_S3_BUCKET = "my-app-bucket"
$env:SAMPLE_S3_REGION = "ap-south-1"
$env:SAMPLE_S3_PREFIX = "sample-app/uploads/"
# Optional: switch the sample to presigned POST targets.
# $env:SAMPLE_S3_PRESIGNED_POST = "true"
.\mvnw.cmd -pl sample-app spring-boot:run "-Dspring-boot.run.profiles=s3"
```

For R2 or MinIO, also set `SAMPLE_S3_ENDPOINT`, the correct region, and `SAMPLE_S3_PATH_STYLE_ACCESS=true` for MinIO. Set `SAMPLE_S3_PUBLIC_BASE_URL` only when the bucket or CDN actually serves public objects; the starter does not make a bucket public. The sample's callback returns a presigned `GET` download link for the stored object in both local and S3 modes.

## 4. Verify the build

Run the full build from the repository root:

```powershell
.\mvnw.cmd -B clean install
```

This runs:

- Starter unit and integration tests.
- Sample application tests.
- Spotless formatting checks.

The MinIO integration test is skipped when Docker or a usable MinIO image is unavailable. If you changed the TypeScript helper, also run:

```bash
cd frontend
npm install
npm run typecheck
```

## Troubleshooting

| Symptom | Check |
|---|---|
| `401 UNAUTHORIZED` from presign | The sample needs a valid `X-Dev-User` header; a real application needs an authenticated servlet principal. The dev filter is only a demo and is trivially spoofable. |
| Application fails at startup with a configuration error | Check the signing secret length (at least 32 bytes), previous signing secrets (no blanks, duplicates, short values, or active-secret copies), `download-url-ttl` at most 7 days, `fileroute.cleanup.enabled` only with the local provider, route `maxSize` against `fileroute.limits.max-file-size`, the base path, and local root restrictions. Startup validation fails fast. |
| Browser presign or complete request fails with a CORS error | Add the browser origin to `fileroute.cors.allowed-origins`. The starter CORS mapping allows `GET`, `POST`, `PUT`, and `OPTIONS` with `Authorization`, `Content-Type`, and `Accept`. Custom headers need custom CORS configuration. |
| S3 PUT or POST fails with a CORS error | Configure bucket CORS separately. Allow the browser origin; `PUT` plus every header returned in `uploads[].headers` by default, or `POST` when `fileroute.s3.presigned-post=true`. |
| S3 PUT fails with `SignatureDoesNotMatch` | Send the returned `method` and headers exactly. Do not add, remove, or change signed headers. Check the bucket region, endpoint, path-style setting, and checksum compatibility. |
| Presigned POST upload fails at storage | Send every `upload.fields` entry, append the `file` part last, do not set a manual `Content-Type`, and ensure the byte count exactly equals the declared size (the policy uses `["content-length-range", size, size]`). Check `POST` in bucket CORS and the AWS credentials provider. |
| `409 UPLOAD_NOT_FOUND` on complete | The upload did not succeed, used the wrong target, or the object is not visible in the configured bucket. Check the upload response and bucket prefix. |
| `422 SIZE_MISMATCH` or `422 CONTENT_TYPE_MISMATCH` | The stored object differs from the declared size, MIME type, or leading magic bytes. The starter attempts to delete rejected objects; check the bucket if deletion failed. |
| `403 DOWNLOAD_LINK_INVALID` or `410 DOWNLOAD_LINK_EXPIRED` on a local link | Request a fresh link from your application. Invalid/tampered links and links signed with an old secret return 403; expired links return 410. |
| `502 STORAGE_ERROR` | Check S3 credentials, bucket, region, endpoint, IAM permissions (including `s3:GetObject`), and connectivity. For local storage, check the configured root and filesystem permissions. |
| Local preview returns 404 | Confirm `fileroute.local.serve-files=true` and that `fileroute.local.public-base-url` points at the starter's file endpoint. Signed download links do not depend on `serve-files`. |
| Port 8080 is already in use | Set `server.port` and update `fileroute.local.public-base-url` and the frontend base URL to match. |

## Next steps

- Read the [configuration reference](configuration.md) before changing defaults.
- Read [Frontend integration](frontend-integration.md) for the helper, raw `fetch` flow, Vite proxy, and auth/CORS notes.
- Read [Security and limitations](security.md) before using uploads in production.
