# File Route Spring Boot Starter

Declarative, direct-to-storage file uploads for Spring Boot.

Define upload routes in Java, configure S3-compatible storage (AWS S3, Cloudflare R2, MinIO) or local development storage, and let the starter handle presigning, validation, completion verification, and typed callbacks.

> **Status:** The v0.1 implementation is complete, the release profile is verified, and `0.1.1` is published to Maven Central. Version `0.1.1` upgrades Spring Boot to 4.2.1 (Apache Tomcat 11.0.30) to address reported transitive Tomcat vulnerabilities. The HTTP contract is frozen for v0.1, but the public Java API and configuration may still change before `1.0.0`.

## What you get

- `@FileRouter` and `@FileRoute` declarations with startup validation.
- Batch presign, one direct `PUT` per file, and per-file completion.
- Typed middleware metadata carried in a signed completion token.
- A synchronous completion callback whose return value becomes typed `serverData`.
- S3-compatible presigning, HEAD verification, and rejection cleanup.
- Local filesystem storage for offline development and tests.
- RFC 9457 error responses with stable error codes.
- Optional CORS for the starter endpoints.

## Project status

The v0.1 feature set is implemented and verified locally:

- Starter test suite: 137 tests, including 4 MinIO Testcontainers integration tests that are skipped automatically when Docker is unavailable.
- Sample application: 5 tests, plus a packaged-jar smoke run covering config, presign, direct PUT, complete, callback result, and local preview.
- Frontend helper: strict TypeScript type check passes.
- Release profile: full `clean install`, Spotless formatting checks, attached sources/Javadoc jars, and a Central publishing dry run verify the GPG-signed bundle, checksums, and artifact contents. Only the parent POM and starter artifacts are bundled; `sample-app` is excluded.

Version `0.1.1` is available from Maven Central. The dependency snippet below uses `0.1.1`, which upgrades Spring Boot to 4.2.1 and Apache Tomcat to 11.0.30. Users on `0.1.0` should upgrade to `0.1.1`. See [Releasing](#releasing) and [CHANGELOG.md](CHANGELOG.md).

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

The final card shows the verified file metadata and the callback result (`serverData`). The sample uses `textContent` when rendering server values and never logs the completion token.

To see the error contract, clear the **Dev user** field and upload again. The route middleware rejects the presign request with `401 UNAUTHORIZED`; the page renders the RFC 9457 detail without a stack trace.

Stop the application with `Ctrl+C` when finished.

### 4. Try S3-compatible storage

The sample includes an `s3` profile. Create a bucket first, configure bucket CORS for browser uploads, and provide credentials through the AWS default chain or your own `S3Client` bean.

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

# Provide AWS credentials and a signing secret through your environment or secret manager.
.\mvnw.cmd -pl sample-app spring-boot:run "-Dspring-boot.run.profiles=s3"
```

Never put storage credentials in YAML or commit them. The sample's `application.yml` has a development-only fallback signing secret; override `FILEROUTE_SIGNING_SECRET` with a strong value for anything beyond a local demo. See [S3, R2, and MinIO setup](docs/s3-setup.md) for bucket CORS, IAM permissions, and provider-specific settings.

## Add the starter to an application

The starter targets Spring Boot 4.2 servlet MVC applications on Java 17+. WebFlux is not supported in v0.1.

```xml
<dependency>
    <groupId>io.github.saibende</groupId>
    <artifactId>file-route-spring-boot-starter</artifactId>
    <version>0.1.1</version>
</dependency>
```

`0.1.1` is available from Maven Central. Users upgrading from `0.1.0` should update the version to `0.1.1` to pick up the Spring Boot 4.2.1 and Apache Tomcat 11.0.30 security update.

Maven Central: [io.github.saibende:file-route-spring-boot-starter:0.1.1](https://central.sonatype.com/artifact/io.github.saibende/file-route-spring-boot-starter/0.1.1)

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

The middleware runs once per presign batch. Its metadata is signed into the completion token, is visible to the browser, and is limited to 4 KB serialized JSON; put identifiers, not secrets or sensitive personal data, in it. The completion callback runs only after the starter verifies the stored object's existence, size, and content type. Its return value is sent as `serverData`.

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
PUT  {upload.url}                  # use the returned method and headers exactly
POST {basePath}/{slug}/complete    # Authorization: Bearer {upload.token}
```

The repository includes a framework-agnostic TypeScript helper at [frontend/file-route-client.ts](frontend/file-route-client.ts). It is sample/repository code for v0.1, not a published npm package. See [Frontend integration](docs/frontend-integration.md) for usage, manual `fetch` examples, Vite proxying, and CORS.

## How the upload flow works

1. The browser fetches public route limits from `GET {basePath}/{slug}/config` and can validate a file before uploading.
2. The browser sends declared filenames, sizes, and MIME types to `POST {basePath}/{slug}/presign`.
3. The starter validates the batch, runs route middleware once, creates one upload ID and one completion token per file, and returns an upload target.
4. The browser uploads the bytes directly to S3-compatible storage. In local mode, it uploads through the starter's local endpoint instead.
5. The browser calls `POST {basePath}/{slug}/complete` with the completion token and upload ID.
6. The starter verifies the token and the stored object, then invokes the completion callback and returns `file` plus optional `serverData`.

The full request and response shapes are in [docs/HTTP_CONTRACT.md](docs/HTTP_CONTRACT.md).

## v0.1 limits

These are deliberate v0.1 boundaries, not hidden behavior:

- **Size limits are verified after upload for S3.** A presigned `PUT` cannot prevent an oversized upload. The starter checks the stored size at completion and attempts to delete rejected objects, but bandwidth and temporary storage were already consumed. Local mode enforces the declared size while streaming.
- **Callbacks are at-least-once.** Retries, restarts, and multiple instances can invoke a callback more than once. Use `uploadId` as the idempotency key.
- **Completion metadata is signed, not encrypted.** The browser can read token claims and middleware metadata. Never put secrets or sensitive personal data in metadata.
- **No end-to-end typed routes or code generation.** Route slugs and callback result types are not generated from Java. The TypeScript helper is generic and accepts a result type at the call site.
- **No built-in malware scanning, image processing, quota system, or download-URL signing.** Add these in your application or infrastructure where needed.
- **Local storage is development-only.** It is not a production file service, and it does not provide direct-to-storage uploads.
- **Starter CORS and bucket CORS are separate.** Both may need configuration when a browser is on a different origin.
- **No WebFlux or published React package.** v0.1 is Spring MVC and a small framework-agnostic helper.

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
5. The POMs are set to the non-SNAPSHOT release version `0.1.1`. For future releases, update the version in the root and module POMs; the `release` profile fails fast on SNAPSHOT versions instead of publishing a snapshot.

```bash
./mvnw -B clean deploy -P release
```

After the bundle passes validation, approve it in the Central Portal. The `sample-app` module and the repository-only frontend helper are not published.

## License

Apache License 2.0. See [LICENSE](LICENSE).
