# File Route Spring Boot Starter

Declarative, direct-to-storage file uploads for Spring Boot.

Define upload routes in Java, configure S3-compatible storage (AWS S3, Cloudflare R2, MinIO) or local development storage, and let the starter handle presigning, validation, completion verification, and typed callbacks.

> **Status:** `0.1.1` remains the latest published release on Maven Central (Spring Boot 4.2.1 / Apache Tomcat 11.0.30). The `0.2.0` hardening release is implemented and the POMs are set to `0.2.0`; it adds opt-in presigned POST, signed download URLs, magic-byte validation, signing-key rotation, and cleanup guidance, and is pending publication. The v0.1 HTTP contract remains frozen with backward-compatible additions, but the public Java API and configuration may still change before `1.0.0`.

## What you get

- `@FileRouter` and `@FileRoute` declarations with startup validation.
- Batch presign, one direct `PUT` or opt-in presigned `POST` per file, and per-file completion.
- Typed middleware metadata carried in a signed completion token with key-ID rotation support.
- A synchronous completion callback whose return value becomes typed `serverData`.
- S3-compatible presigning, HEAD verification, magic-byte validation, rejection cleanup, and lifecycle guidance.
- Time-limited signed download URLs for private S3 and local objects via `FileRouteStorage`.
- Local filesystem storage for offline development and tests, with optional stale temp-file cleanup.
- RFC 9457 error responses with stable error codes.
- Optional CORS for the starter endpoints.

## Project status

The `0.2.0` hardening feature set is implemented and verified locally:

- Starter test suite: 170 tests, including 4 MinIO Testcontainers integration tests that are skipped automatically when Docker is unavailable (4 skipped in the local verification run).
- Sample application: 6 tests covering upload, signed download links, and magic-byte rejection, plus a packaged-jar smoke run.
- Frontend helper: strict TypeScript type check passes and supports PUT targets, presigned POST form fields, and signed download URL typing.
- Release profile: full build, Spotless formatting checks, attached sources/Javadoc jars, and a Central publishing dry run verify the GPG-signed bundle, checksums, and artifact contents. Only the parent POM and starter artifacts are bundled; `sample-app` is excluded.

Version `0.1.1` is available from Maven Central. The POMs are prepared for `0.2.0`; until it is published, use `0.1.1` or build and install the local checkout. The `0.2.0` dependency snippet below matches the prepared release. See [Releasing](#releasing) and [CHANGELOG.md](CHANGELOG.md).

## Quickstart: run the browser demo

### Requirements

- Java 17 or newer.
- No separate Maven installation is needed; use the included Maven wrapper.
- No AWS account or credentials are needed for the default local profile.
- Docker is optional. MinIO Testcontainers tests are skipped when Docker is unavailable.

### 1. Build the project

Windows PowerShell:

```powershell
.\mvnw.cmd -B clean install -DskipTests
```

macOS or Linux:

```bash
./mvnw -B clean install -DskipTests
```

Use `clean install` without `-DskipTests` when you want the full test suite.

### 2. Start the sample application

```powershell
.\mvnw.cmd -pl sample-app spring-boot:run
```

The default `local` profile stores files under `.fileroute/uploads` relative to the running process and serves them from `/api/uploads/files/**`.

### 3. Upload in the browser

Open [http://localhost:8080](http://localhost:8080).

1. Leave **Dev user** set to `demo-user`.
2. Choose a JPEG, PNG, or WebP image no larger than 5 MB.
3. Click **Upload avatar**.

The page runs the complete flow:

```text
GET  /api/uploads/user-avatar/config
POST /api/uploads/user-avatar/presign
PUT  /api/uploads/local/user-avatar/{uploadId}
POST /api/uploads/user-avatar/complete
```

The final card shows the verified file metadata and the callback result (`serverData`), including a short-lived signed download link issued with `FileRouteStorage`. The sample uses `textContent` when rendering server values and never logs the completion token or signed URL in application logs.

To see the error contract, clear the **Dev user** field and upload again. The route middleware rejects the presign request with `401 UNAUTHORIZED`; the page renders the RFC 9457 detail without a stack trace.

Stop the application with `Ctrl+C` when finished.

### 4. Try S3-compatible storage

The sample includes an `s3` profile. Create a bucket first, configure bucket CORS for browser uploads, and provide credentials through the AWS default chain or your own `S3Client`/`S3Presigner`/`AwsCredentialsProvider` beans.

Windows PowerShell example:

```powershell
$env:SAMPLE_S3_BUCKET = "my-app-bucket"
$env:SAMPLE_S3_REGION = "ap-south-1"
$env:SAMPLE_S3_PREFIX = "sample-app/uploads/"

# Optional for R2 or MinIO:
# $env:SAMPLE_S3_ENDPOINT = "http://localhost:9000"
# $env:SAMPLE_S3_PATH_STYLE_ACCESS = "true"

# Optional: use a public bucket URL or CDN for previews.
# $env:SAMPLE_S3_PUBLIC_BASE_URL = "https://cdn.example.com"

# Optional: use presigned POST targets with exact content-length-range.
# $env:SAMPLE_S3_PRESIGNED_POST = "true"

# Provide AWS credentials and a signing secret through your environment or secret manager.
.\mvnw.cmd -pl sample-app spring-boot:run "-Dspring-boot.run.profiles=s3"
```

Never put storage credentials in YAML or commit them. The sample's `application.yml` has a development-only fallback signing secret; override `FILEROUTE_SIGNING_SECRET` with a strong value for anything beyond a local demo. The sample callback also returns a signed S3 download URL for the object. See [S3, R2, and MinIO setup](docs/s3-setup.md) for bucket CORS, IAM permissions, presigned POST, signed downloads, and provider-specific settings.

## Add the starter to an application

The starter targets Spring Boot 4.2 servlet MVC applications on Java 17+. WebFlux is not supported.

```xml
<dependency>
    <groupId>io.github.saibende</groupId>
    <artifactId>file-route-spring-boot-starter</artifactId>
    <version>0.2.0</version>
</dependency>
```

The `0.2.0` release is prepared but not yet available on Maven Central; `0.1.1` is currently published. Until `0.2.0` is published, use `0.1.1` or run `./mvnw install` (or `.\mvnw.cmd install` on Windows) to install the local checkout. Users still on `0.1.0` should upgrade to `0.1.1` at minimum to pick up the Spring Boot 4.2.1 and Apache Tomcat 11.0.30 security update.

Published Maven Central artifact: [io.github.saibende:file-route-spring-boot-starter:0.1.1](https://central.sonatype.com/artifact/io.github.saibende/file-route-spring-boot-starter/0.1.1)

Declare a route on a Spring bean:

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

The middleware runs once per presign batch. Its metadata is signed into the completion token, is visible to the browser, and is limited to 4 KB serialized JSON; put identifiers, not secrets or sensitive personal data, in it. The completion callback runs only after the starter verifies the stored object's existence, size, content type, and—by default—leading magic bytes for supported MIME types. Its return value is sent as `serverData`.

To issue a time-limited download URL for a private object, authorize the request in your application and inject the auto-configured `FileRouteStorage` bean (`io.github.saibende.fileroute`; `PresignedDownload` is in `io.github.saibende.fileroute.spi`):

```java
PresignedDownload download = storage.presignDownload(file.key());
```

S3 returns a presigned `GET` URL; local mode returns a relative signed link served by the starter. Download URLs are bearer capabilities, so never log them and always authorize before issuing one. See [Configuration reference](docs/configuration.md#signed-download-urls).

Configure local storage:

```yaml
fileroute:
  provider: local
  local:
    root: .fileroute/uploads
    public-base-url: http://localhost:8080/api/uploads/files
    serve-files: true
```

For local development, you can omit `fileroute.signing-secret`; the starter generates an ephemeral secret and logs a warning. Tokens do not survive a restart or work across multiple instances. Set a stable secret of at least 32 bytes through an environment variable or secret manager when you need that:

```yaml
fileroute:
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
```

The route's effective `maxSize` cannot exceed `fileroute.limits.max-file-size` (default `50MB`). Omit `maxSize` to inherit the global limit.

Call the frontend endpoints with the runtime route config, a batch presign request, a direct upload, and completion:

```text
GET  {basePath}/{slug}/config
POST {basePath}/{slug}/presign
PUT  {upload.url}                  # default target: use returned headers exactly
POST {upload.url}                  # optional presigned POST: fields + file part (multipart/form-data)
POST {basePath}/{slug}/complete    # Authorization: Bearer {upload.token}
```

The repository includes a framework-agnostic TypeScript helper at [frontend/file-route-client.ts](frontend/file-route-client.ts). It is sample/repository code, not a published npm package. It supports runtime config, batch presign, PUT and presigned POST upload targets, completion, and signed download URL typing/resolution. See [Frontend integration](docs/frontend-integration.md) for usage, manual `fetch` examples, Vite proxying, and CORS.

## How the upload flow works

1. The browser fetches public route limits from `GET {basePath}/{slug}/config` and can validate a file before uploading.
2. The browser sends declared filenames, sizes, and MIME types to `POST {basePath}/{slug}/presign`.
3. The starter validates the batch, runs route middleware once, creates one upload ID and one completion token per file, and returns an upload target (`PUT` by default; opt-in S3 `POST` with signed form fields).
4. The browser uploads the bytes directly to S3-compatible storage. In local mode, it uploads through the starter's local endpoint instead.
5. The browser calls `POST {basePath}/{slug}/complete` with the completion token and upload ID.
6. The starter verifies the token and the stored object, then invokes the completion callback and returns `file` plus optional `serverData`.
7. Your application authorizes download requests and issues time-limited download URLs with `FileRouteStorage` when private objects need to be read.

The full request and response shapes are in [docs/HTTP_CONTRACT.md](docs/HTTP_CONTRACT.md).

## Limits and security boundaries

These are deliberate boundaries, not hidden behavior; see [Security and limitations](docs/security.md) for details:

- **Size limits are verified after upload for S3 by default.** A presigned `PUT` cannot prevent an oversized upload. The starter checks the stored size at completion and attempts to delete rejected objects, but bandwidth and temporary storage were already consumed. Local mode enforces the declared size while streaming. Opt-in `fileroute.s3.presigned-post=true` adds an exact `content-length-range` policy so S3 rejects oversized or truncated uploads at the bucket.
- **Magic-byte validation is a consistency check, not malware scanning.** Completion checks leading bytes for common image, document, archive, audio, and video types when enabled (default) and rejects mismatches with `422 CONTENT_TYPE_MISMATCH`. It does not parse whole files, decode images, sanitize active content, or scan for malware.
- **Callbacks are at-least-once.** Retries, restarts, and multiple instances can invoke a callback more than once. Use `uploadId` as the idempotency key.
- **Completion metadata is signed, not encrypted.** The browser can read token claims and middleware metadata. Never put secrets or sensitive personal data in metadata.
- **Download URLs are bearer capabilities.** `FileRouteStorage` does not authorize callers; your application must authorize access before issuing a link. Local signed links derive from the active signing secret and are invalidated when it rotates; S3 links expire on their own schedule. There is no built-in download-issuing endpoint.
- **Signing-key rotation is supported but has a window.** Keep previous secrets in `fileroute.previous-signing-secrets` only long enough to cover the completion-token lifetime; they verify old tokens but never sign new ones.
- **No end-to-end typed routes or code generation.** Route slugs and callback result types are not generated from Java. The TypeScript helper is generic and accepts a result type at the call site.
- **No built-in malware scanning, image processing, quota system, rate limiter, or S3 background cleanup.** Add these in your application or infrastructure where needed; use bucket lifecycle rules for abandoned S3 uploads.
- **Local storage is development-only.** It is not a production file service, and it does not provide direct-to-storage uploads. Optional local temp cleanup only removes stale managed temporary files.
- **Starter CORS and bucket CORS are separate.** Both may need configuration when a browser is on a different origin; presigned POST requires bucket CORS `POST`.
- **No WebFlux or published React package.** The starter is Spring MVC and a small repository-only framework-agnostic helper.

See [Security and limitations](docs/security.md) for the threat model and mitigations.

## Build and test

```powershell
.\mvnw.cmd -B clean install
```

macOS or Linux:

```bash
./mvnw -B clean install
```

The build runs the starter and sample tests and checks formatting. The MinIO integration test uses Testcontainers and is skipped when Docker or a usable MinIO image is unavailable.

The repository-only TypeScript helper can be type-checked independently:

```bash
cd frontend
npm install
npm run typecheck
```

## Documentation

- [Quickstart](docs/quickstart.md)
- [Configuration reference](docs/configuration.md)
- [S3, R2, and MinIO setup](docs/s3-setup.md)
- [Frontend integration](docs/frontend-integration.md)
- [Security and limitations](docs/security.md)
- [HTTP contract](docs/HTTP_CONTRACT.md)
- [Releasing](docs/releasing.md)
- [Changelog](CHANGELOG.md)
- [ADR-0001: Completion token and metadata](docs/adr/0001-completion-token-and-metadata.md)
- [API/DX review (historical)](docs/API_DESIGN_REVIEW.md)
- [Design review and v1 plan (historical context)](DESIGN.md)

## Modules

| Module | Purpose |
|---|---|
| `file-route-spring-boot-starter` | The reusable starter: routes, tokens, storage providers, endpoints, auto-configuration |
| `sample-app` | Runnable example application and browser demo |
| `frontend` | Repo-only, framework-agnostic TypeScript helper; not a published package |

## Contributing

Contributions are welcome, including bug reports, fixes, documentation, tests, and S3-compatible provider improvements.

- Read [CONTRIBUTING.md](CONTRIBUTING.md) for development commands, conventions, and the pull request process.
- Follow the [Code of Conduct](CODE_OF_CONDUCT.md).
- Report security vulnerabilities privately as described in [SECURITY.md](SECURITY.md); do not open a public issue for them.
- Use the GitHub issue templates for bugs and feature requests. Discuss changes to the frozen [HTTP contract](docs/HTTP_CONTRACT.md), configuration keys, or error codes before opening a large pull request.

## Releasing

The starter is published through the Sonatype Central Portal. Releases are built with the `release` profile, which signs the artifacts with GPG and uploads a validated bundle for manual approval. See [docs/releasing.md](docs/releasing.md) for the full maintainer checklist and post-release steps.

Prerequisites:

1. Register the `io.github.saibende` namespace in the Central Portal.
2. Add a portal user token to `~/.m2/settings.xml` under the server id `central`.
3. Publish the GPG public key used for signing.
4. Make the signing key passphrase available as `MAVEN_GPG_PASSPHRASE`, or unlock it in `gpg-agent`.
5. The POMs are set to the non-SNAPSHOT release version `0.2.0` (prepared; latest published is `0.1.1`). For future releases, update the version in the root and module POMs; the `release` profile fails fast on SNAPSHOT versions instead of publishing a snapshot.

```bash
./mvnw -B clean deploy -P release
```

After the bundle passes validation, approve it in the Central Portal. The `sample-app` module and the repository-only frontend helper are not published.

## License

Apache License 2.0. See [LICENSE](LICENSE).
