# File Route Spring Boot Starter — Design Review & v1 Plan

- **Status:** Historical design review — v0.1 implemented; 0.2.0 hardening recorded in section 17
- **Date:** 2026-12-10
- **Updated:** 2027-01-01
- **Project:** `io.github.saibende:file-route-spring-boot-starter`
- **Goal:** A reusable Spring Boot starter for declarative, direct-to-storage file uploads, with a runnable `sample-app`.

> **Historical context:** This document records the original design review and v1 plan that shaped the project. It is kept for background. For current behavior, limits, and usage, use [README.md](README.md), [docs/HTTP_CONTRACT.md](docs/HTTP_CONTRACT.md), and the guides in [docs/](docs/). Where this document and those files differ, the current docs and code are authoritative.

---

## 1. Current state of the repository

The v0.1 implementation and the 0.2.0 hardening release are complete and verified:

- `pom.xml` — parent/aggregator POM with project metadata, Spotless formatting checks, Maven Enforcer rules, and the GPG/Central release profile.
- `file-route-spring-boot-starter/` — route API and registry, JWT completion token service with `kid` rotation, local and S3-compatible storage providers, presign/complete/config endpoints with RFC 9457 errors, opt-in presigned POST, signed download URLs, magic-byte validation, optional local temp cleanup, auto-configuration, configuration metadata, and unit, MockMvc, and MinIO Testcontainers tests.
- `sample-app/` — runnable Spring Boot application with the `user-avatar` route, development auth filter, local and S3 profiles, static browser demo showing the signed download link and handling POST targets, and MockMvc tests.
- `frontend/` — repo-only, framework-agnostic TypeScript helper with strict type-checking configuration; not a published npm package.
- `docs/` — quickstart, configuration, S3/R2/MinIO setup, frontend integration, security, HTTP contract, releasing guide, and ADR.
- Open-source and release files: `README.md`, `LICENSE`, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `CHANGELOG.md`, `.github/` CI and issue/PR templates.
- Local and dry-run verification: full Maven build with Spotless, packaged sample jar smoke test, strict TypeScript type check, and a Central publishing dry run with a throwaway GPG key and local stub confirming the signed bundle and checksums.

`0.1.0` and `0.1.1` were published to Maven Central. The POMs are set to `0.2.0`, the hardening release prepared from the issue #3 feature set; it is pending publication. See section 17.

This document records the design decisions and concerns that shaped the implementation.

---

## 2. Honest assessment of the idea

### 2.1 What makes it valuable

The idea is worth building, but not because presigning an S3 URL is difficult. Presigning is a small amount of code. The real product is the policy layer around it:

- binding an upload to a route, user, storage key, size, and content type
- making completion verifiable, retry-safe, and idempotent
- smoothing over S3, Cloudflare R2, MinIO, and local-disk differences
- giving Spring developers a secure, reusable alternative to hand-rolled upload controllers and S3 boilerplate
- providing a declarative route model with auth and completion callbacks

There is a genuine gap in the Spring ecosystem. Spring Content is oriented around content stores and repositories, tus is a resumable-upload protocol, and most teams still write presigned-upload code themselves with inconsistent validation. An “UploadThing-style” route registry for Spring Boot is a credible niche, especially with R2 and MinIO support.

### 2.2 Honest risks

**The “drop-in” promise is limited.** Developers will still need to configure:

- bucket CORS
- IAM permissions
- lifecycle rules for abandoned uploads
- their own auth model
- callback persistence/idempotency
- frontend upload code

The starter can remove controller and presigning boilerplate, but it cannot remove the infrastructure. Position it as **“declarative direct-to-storage uploads for Spring Boot”**, not as something that makes S3 operations disappear. Using UploadThing as a comparison in the README is acceptable; using its name in the project name would be a trademark problem.

**Presigned PUT does not enforce a maximum file size.** A client can upload a 5 GB file to a URL issued for a 2 MB route. The `/complete` HEAD check catches it only after storage and bandwidth have been consumed. Mitigations:

- use a presigned `POST` policy with `content-length-range` where the provider and SDK support it
- otherwise verify after upload, delete rejected objects, and configure lifecycle cleanup
- rate-limit presign issuance and document the residual abuse risk

**0.2.0 update:** presigned POST with exact `content-length-range` is implemented as opt-in `fileroute.s3.presigned-post=true` (PUT remains the default), and an opt-in stale-temp cleanup handles abandoned local temporary files. Bucket lifecycle rules remain the S3 abandoned-upload backstop.

**Declared content type is not proof of content.** S3 stores whatever `Content-Type` the client sent. Signing the `Content-Type` header prevents tampering with the header, but it does not prove the bytes are actually that type. A file named `avatar.png` can contain HTML. For v1, state clearly that allowed types are an allow-list, not malware or content inspection. Add an optional inspection SPI later.

**0.2.0 update:** completion now validates leading magic bytes for common MIME types by default (`fileroute.validation.verify-file-signatures`), rejecting mismatches with `422 CONTENT_TYPE_MISMATCH`. This remains a consistency check, not malware scanning, full parsing, or sanitization; deeper inspection SPI/Tika-style scanning is still future work.

**Spring Boot 4.2 is very new.** Targeting it is clean, but it reduces the early audience because many teams remain on Boot 3.x. Choose one of these explicitly:

- ship v1 for Boot 4 only and state it clearly
- design for Boot 3.5 compatibility now

Dual support mainly affects the web starter artifact (`spring-boot-starter-web` versus `spring-boot-starter-webmvc`) and test setup. Supporting both in the first release is possible but adds build complexity; do not drift into it accidentally.

### 2.3 Positioning

Recommended positioning:

> Declarative, direct-to-storage file uploads for Spring Boot, with route-level validation, auth, and completion callbacks.

Avoid claiming to be a complete UploadThing replacement. UploadThing includes polished frontend components, hosted infrastructure, and operational features that this library will not provide.

### 2.4 Verdict

**Solid idea, roughly 7/10 potential.** Success will depend far more on security semantics, documentation, provider compatibility, and scope discipline than on the presigner implementation.

---

## 3. v1 upload flow

1. The frontend requests upload URLs for a route and supplies file name, declared size, and declared content type.
2. The starter authenticates the request, validates the route policy, and returns one presigned upload URL plus one signed completion token per file.
3. The frontend uploads each file directly to storage using the URL, method, and required headers.
4. The frontend calls `/complete` with the upload ID and completion token.
5. The starter verifies the object exists in storage and that its actual size and content type match the token/policy.
6. The starter invokes `onUploadComplete` with a provider-neutral description of the stored file.
7. Invalid or mismatched objects are rejected and optionally deleted.

Important distinction: step 5 is **post-upload verification**, not prevention. The limitations and mitigations are described in sections 2.2 and 7.

---

## 4. API design

### 4.1 Route definitions

Use a Java DSL/bean-based route registry, not YAML. Callbacks and auth logic cannot be represented cleanly in configuration properties.

A route should define:

- a URL-safe name, validated at startup
- maximum file size as `DataSize`, not a raw `long`
- maximum file count
- allowed `MediaType`s, including wildcard support
- an authorizer
- an `onUploadComplete` handler

Duplicate route names must fail at application startup. Route validation should also reject empty/blank values, non-positive limits, and malformed media types.

Suggested public concepts:

- `FileRoute` — immutable route definition
- `FileRouter` / `FileRouteRegistry` — collects and validates routes
- `UploadAuthorizer` — route-level auth/policy hook
- `UploadCompletedHandler` — route-level completion callback
- `UploadContext` — route, file metadata, request info, principal
- `UploadPolicy` — effective limits after auth narrowing
- `StoredFile` — provider-neutral result of verification
- `FileKeyGenerator` — optional SPI for custom object keys
- `StorageProvider` — storage SPI
- `UploadTokenService` — token signing/verification SPI

### 4.2 Authorization design

The authorizer should return a result, not a boolean. The result should contain:

- the authenticated subject/tenant (or an explicit anonymous result)
- an optional narrowed policy (for example, free-tier users get 2 MB even if the route allows 10 MB)
- an optional denial reason

The effective policy should be the intersection of the route policy and the authorizer result. Never allow the authorizer to widen the route limits.

The authorizer should receive route information, file metadata, and an HTTP-request abstraction rather than forcing the public API to expose a raw servlet type.

Middleware chains are not necessary in v1. A single authorizer can call multiple services. If ordered validators are needed later, add an SPI rather than inventing a custom filter chain.

### 4.3 Completion callback semantics

Make the callback synchronous by default:

- if it throws, `/complete` fails and the client can retry
- object verification happens before the callback
- invalid objects never reach the callback
- `uploadId` is the idempotency key

Document the guarantee as **at-least-once**, not exactly-once. Without a database, the starter cannot guarantee a callback runs only once across restarts or cluster nodes. Users must make handlers idempotent.

Also publish a Spring application event alongside the route callback. That gives Spring-native users an `@EventListener` option and makes later integrations easier.

An asynchronous callback mode should wait for a later version and an outbox/persistence design. Do not pretend async callbacks are reliable without one.

### 4.4 Multi-file behavior

Recommended v1 semantics:

- one batch presign request containing all files
- validate count and aggregate size before issuing anything
- return one token per file
- invoke the completion callback per file

An “all files in this batch completed” callback requires server-side state and a database. Leave it out of v1 or add an optional persistence SPI later.

A client can call the presign endpoint repeatedly; quotas and rate limiting belong in the authorizer or an API gateway. Document this.

### 4.5 HTTP endpoints

| Endpoint | Purpose |
|---|---|
| `POST {basePath}/{route}` | Batch presign; body contains file name, declared size, declared type |
| `POST {basePath}/{route}/complete` | Verify the object and invoke the callback |
| `GET {basePath}/{route}` | Return route constraints for the frontend (optional; protect if necessary) |

Presign response fields:

- `uploadId`
- upload URL
- HTTP method
- required headers
- expiry
- signed completion token
- route constraints echoed for the frontend

The headers map is essential: if `Content-Type` or metadata headers are signed, the frontend must send exactly those values.

Do not put completion tokens in query strings. Send them as a bearer token or in the JSON body so they do not leak through access logs. Do not log presigned URLs either.

### 4.6 Error model

Use RFC 9457 `ProblemDetail` responses with stable error codes. Suggested codes:

- `ROUTE_NOT_FOUND`
- `FILE_TOO_LARGE`
- `FILE_COUNT_EXCEEDED`
- `TYPE_NOT_ALLOWED`
- `UNAUTHORIZED`
- `TOKEN_EXPIRED`
- `UPLOAD_NOT_FOUND`
- `SIZE_MISMATCH`
- `CONTENT_TYPE_MISMATCH`
- `STORAGE_ERROR`

Suggested status mapping:

- completion before upload: 409
- invalid/expired token: 401 or 410
- actual object mismatch: 422
- policy violation: 400/413/415
- storage failure: 502 or 500 with a safe message

Include the `uploadId` in errors for correlation. Never include tokens or presigned URLs.

---

## 5. Token design

The completion token is the capability that makes the flow stateless. Bind it to:

- token format version
- route name
- upload ID
- exact storage key
- subject/tenant
- expected size
- expected content type
- issuance and expiry timestamps
- key ID (`kid`) for secret rotation — implemented in 0.2.0 with derived `kid` headers and `previous-signing-secrets`
- optional nonce/ID for traceability

Use a short-lived presigned URL (for example 10–15 minutes) but a longer completion-token lifetime (for example 1 hour), because a large upload can outlive the URL. Verify signatures with constant-time comparison.

Use a vetted JWT implementation or a small, versioned HMAC token behind an `UploadTokenService` SPI. Do not invent an ad-hoc serialization format that will be difficult to evolve. Do not roll custom cryptography.

The completion endpoint can be token-only because the token proves the capability and is bound to the key. If a cookie-based session must be re-checked, make that optional. Document CSRF implications for browser session auth.

Tokens may be replayed. Without persistence, callbacks can be retried and may run more than once. Optional mitigations:

- in-memory completion cache (not cluster-safe)
- S3 object tags (requires additional IAM permissions)
- application-level idempotency using `uploadId`

Be honest about which guarantee is provided.

---

## 6. Storage design

### 6.1 One S3-compatible provider

Do not create separate providers for S3, R2, and MinIO. They are one S3-compatible provider configured with:

- endpoint
- region
- bucket
- path-style access
- key prefix
- optional public base URL

Honor user-supplied `S3Client` and `S3Presigner` beans so teams can reuse existing credentials, proxies, retries, and checksum configuration. Build a default client only when none exists.

### 6.2 S3/R2/MinIO practical traps

- **AWS SDK v2 checksum behavior:** recent SDK versions add checksum behavior that can break browser presigned PUTs against R2 and MinIO. Configure request checksum calculation and response checksum validation as `WHEN_REQUIRED` where appropriate, and test against real compatible endpoints.
- **R2:** often requires region `auto`; does not support every S3 feature.
- **MinIO:** usually requires path-style access and a compatible region such as `us-east-1`.
- **HeadObject on a missing key:** may return 403 instead of 404 when list permission is absent. Document the required IAM permissions.

Keep v1 to single PUT, HEAD/stat, and DELETE. 0.2.0 adds opt-in single-request presigned POST and presigned GET download signing; resumable/S3-multipart uploads remain a later feature.

### 6.3 Local provider

Local mode should return the same response shape with a starter-hosted upload URL. Implementation requirements:

- stream to a temporary file
- enforce the byte limit while writing, not only via `Content-Length`
- reject path traversal and symlinks
- write atomically (temp file then move)
- place files under a configurable root outside `src/`
- add the local upload directory to `.gitignore`
- mark local mode as development-only in logs and documentation

### 6.4 Object keys

Generate keys server-side: `{route}/{yyyy}/{MM}/{uuid}` or a custom `FileKeyGenerator` SPI. Never use the original filename in the storage key. Store it as object metadata and return it in the completion event.

Multi-tenant prefixes must come from the authenticated authorizer result, never from client-supplied input.

### 6.5 Visibility

Default to private objects. Return the storage key in completion responses; only return a public URL when a base URL/CDN is explicitly configured. If files are public, document the risks of serving user-uploaded content inline.

---

## 7. Validation and security

- Allowed content types are an allow-list, not content inspection.
- Treat SVG and HTML as dangerous if files can be served inline from the same origin.
- 0.2.0 adds built-in magic-byte checks at completion for supported types. A deeper `UploadInspector` SPI for Tika-based or antivirus scanning remains future work.
- Delete rejected objects on size/type/magic-byte mismatch; deletion remains best-effort.
- Default to private storage and blocked public access. 0.2.0 adds application-issued signed download URLs (`FileRouteStorage`) for private S3/local objects after application authorization.
- Document bucket CORS, SSE, lifecycle rules, and least-privilege IAM; `s3:GetObject` is required for HEAD verification, magic-byte prefix reads, and presigned GET downloads.
- Rate-limit presign issuance; it consumes storage and bandwidth even if uploads fail validation.
- Never log signing secrets, completion tokens, presigned URLs, or object contents.
- Validate the signing secret at startup; require a strong secret outside local development.
- Normalize route names and base paths. Reject path traversal attempts in local mode.
- Consider optional observability hooks and metrics; do not tag metrics with tokens or user PII.

Required IAM permissions to document:

- `s3:PutObject`
- `s3:GetObject` for HEAD verification
- `s3:DeleteObject` if rejected objects are deleted
- list permission if the deployment needs missing-object versus forbidden distinction
- tagging permissions only if object tagging is used for completion state

---

## 8. Configuration

The current three flat properties are a seed; they will not scale. Before 1.0, consider a structure like:

| Property | Purpose |
|---|---|
| `fileroute.enabled` | Enable/disable auto-configuration |
| `fileroute.base-path` | Base path for starter endpoints |
| `fileroute.signing-secret` | HMAC/JWT signing secret |
| `fileroute.upload-url-ttl` | Presigned URL lifetime |
| `fileroute.completion-token-ttl` | Completion-token lifetime |
| `fileroute.storage.provider` | `local` or `s3` |
| `fileroute.storage.s3.bucket` | S3-compatible bucket |
| `fileroute.storage.s3.region` | Region (for example `auto` for R2) |
| `fileroute.storage.s3.endpoint` | Custom endpoint for R2/MinIO |
| `fileroute.storage.s3.path-style-access` | Path-style access toggle |
| `fileroute.storage.s3.prefix` | Object key prefix |
| `fileroute.storage.s3.public-base-url` | Optional public/CDN base URL |
| `fileroute.storage.local.root` | Local upload directory |
| `fileroute.limits.max-file-size` | Global default file size limit |
| `fileroute.limits.max-file-count` | Global default file count limit |
| `fileroute.cors.allowed-origins` | CORS for starter endpoints |

Additional decisions:

- Fail fast if S3 is selected without a bucket or region.
- Fail fast if the signing secret is missing or too short outside local development.
- In local mode, either require the secret or generate an ephemeral one with a loud warning. An ephemeral secret invalidates tokens on restart, which is acceptable for dev.
- Defaulting `provider` to `local` is good DX, but log a prominent “local storage active, not for production” warning.
- Consider `file-route` as the property prefix instead of `fileroute`; it matches the artifact and reads better. Choose one now and do not mix prefixes.
- Prefer an enum for built-in providers, with custom providers handled through the SPI.
- Add Javadoc descriptions so the configuration processor generates useful metadata for IDE completion.

CORS must distinguish between:

- CORS for the starter’s own endpoints
- CORS on the storage bucket for direct browser uploads

Both need documentation and, where possible, sample configuration.

---

## 9. Auto-configuration and observability

Auto-configuration should be:

- conditional on a servlet web application
- conditional on `fileroute.enabled`
- conditional on missing user-defined beans
- ordered explicitly if it depends on web MVC infrastructure

Keep the starter servlet-only for v1. WebFlux support can be a later module or a separate implementation.

Add Micrometer metrics for:

- presign requests
- successful uploads/completions
- validation failures
- token failures
- storage latency
- callback latency/failures

Tags should include route and provider, never tokens, presigned URLs, filenames that may contain PII, or object contents.

An optional Actuator endpoint exposing route names, effective limits, and provider status could be useful later. Do not expose secrets or full storage configuration.

---

## 10. Project structure

```text
file-route/
├─ pom.xml
├─ mvnw / mvnw.cmd / .mvn/
├─ LICENSE
├─ README.md
├─ CONTRIBUTING.md
├─ SECURITY.md
├─ CODE_OF_CONDUCT.md
├─ CHANGELOG.md
├─ .gitignore
├─ .gitattributes
├─ docs/
│  ├─ quickstart.md
│  ├─ configuration.md
│  ├─ s3-setup.md
│  ├─ frontend-integration.md
│  ├─ security.md
│  ├─ HTTP_CONTRACT.md
│  ├─ releasing.md
│  └─ adr/0001-completion-token-and-metadata.md
├─ .github/
│  ├─ workflows/ci.yml
│  ├─ ISSUE_TEMPLATE/
│  └─ pull_request_template.md
├─ frontend/
│  ├─ file-route-client.ts
│  ├─ package.json
│  ├─ package-lock.json
│  └─ tsconfig.json
├─ file-route-spring-boot-starter/
│  ├─ pom.xml
│  └─ src/main/java/io/github/saibende/fileroute/
│     ├─ *.java      # public route, callback, upload, and exception API
│     ├─ config/     # properties, validator, auto-configurations
│     ├─ spi/        # StorageProvider, UploadTokenService, SPI DTOs
│     └─ internal/   # registry, token, storage, and web implementations
└─ sample-app/
   ├─ pom.xml
   └─ src/main/
      ├─ java/com/example/demo/
      └─ resources/  # application*.yml and static browser demo
```

Guidelines:

- Keep the public route and callback API in the top-level `io.github.saibende.fileroute` package.
- Keep configuration properties and auto-configuration in `config`, extension points in `spi`, and implementation types in `internal`.
- Do not publish internal DTOs as API; they become permanent compatibility obligations.
- Keep tests under each module’s `src/test`.
- Keep docs behavior-focused and honest about current limitations.

---

## 11. Open-source and Maven Central readiness

The repository now includes the open-source foundation:

### Repository hygiene

- `.gitignore` for build outputs, IDE files, local uploads, logs, environment secrets, `node_modules`, and local task tracking
- `.gitattributes` for line-ending normalization
- Maven wrapper (`mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`)
- Spotless formatting checks and `maven-enforcer-plugin` rules for Java 17+ and Maven 3.9+
- CI workflow and GitHub issue/PR templates

### Project metadata and community files

- Apache-2.0 `LICENSE`
- `README.md`, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `CHANGELOG.md`
- Parent POM URL, SCM, developer, license, and issue/CI metadata

### Release setup

- `release` profile with sources/Javadoc jars, GPG signing, and the Sonatype Central publishing plugin
- Release-version enforcer rule that fails fast on SNAPSHOT versions
- `sample-app` skipped from publishing; the parent POM and starter artifacts are bundled because the starter inherits the parent
- Dry-run verified against a local Central stub with a throwaway GPG key and fake token credentials: upload/status authentication, manual publishing type, bundle contents, checksums, and signatures all checked without exposing secrets

### Release status

- `0.1.0` was published to Maven Central.
- `0.1.1` is published to Maven Central, upgrading Spring Boot to 4.2.1 and Apache Tomcat to 11.0.30 to address reported transitive Tomcat vulnerabilities.
- `0.2.0` (issue #3) is the prepared hardening release; the POMs are set to `0.2.0` and publication is pending.

See [docs/releasing.md](docs/releasing.md) for the release checklist.

---

## 12. Testing strategy

Add tests before broadening scope.

### Unit tests

- token signing and verification
- token tampering, expiration, wrong route, wrong key
- route validation and duplicate detection
- media type allow-list behavior
- key generation and path-traversal rejection
- policy narrowing (route limits versus authorizer limits)
- completion mismatch handling

### Integration tests

- presign → upload → complete against MinIO via Testcontainers
- local upload with actual byte enforcement
- oversized/mismatched object rejection and deletion
- callback failure and retry behavior
- MockMvc tests for auth denial and ProblemDetail responses
- auto-configuration tests for enabled/disabled and missing-bean conditions

Presigned POST policy signing has unit coverage (path-style/virtual-host targets, session credentials, exact length range, credential failure wrapping) and controller serialization tests. MinIO covers the core S3-compatible PUT path; LocalStack or a live S3 bucket can be added later if AWS-specific POST policy or presigned GET behavior needs end-to-end coverage.

---

## 13. v1 scope

### In scope

- Java route DSL
- auth result with policy narrowing
- batch presign
- single-file PUT
- S3-compatible storage provider
- local storage provider
- HMAC/JWT completion token
- HEAD verification of existence, size, and content type
- synchronous idempotent completion callback plus Spring event
- route metadata endpoint
- RFC 9457 error responses
- metrics
- sample frontend
- documentation
- Maven Central-ready release setup

### Explicit non-goals for v1

- resumable/multipart uploads
- asynchronous outbox callbacks
- built-in virus scanning
- image processing or thumbnails
- per-route public/private bucket separation
- WebFlux support
- JavaScript/React client package
- admin UI
- database-backed quotas
- exactly-once callback guarantees
- user content inspection beyond declared metadata

This scope is already substantial. The presigner is the easy part; token handling, completion verification, validation, local-provider behavior, and documentation are what will make or break the library.

---

## 14. Suggested implementation order (completed for v0.1)

1. Freeze the public API and configuration names.
2. Add repository/release scaffolding: git, wrapper, license, README, CI.
3. Implement route registry and validation.
4. Implement token service and tests.
5. Implement `StorageProvider` SPI.
6. Implement local provider with size enforcement and traversal protection.
7. Implement presign and complete controller endpoints with ProblemDetail errors.
8. Implement S3-compatible provider and test against MinIO.
9. Implement callback/event behavior and idempotency documentation.
10. Add metrics and auto-configuration condition tests.
11. Build the sample app route and static browser demo.
12. Write docs, security notes, and provider setup guides.
13. Add Maven Central release profile and verify a dry-run deployment.

This order keeps the security-critical core testable before S3 integration adds noise.

---

## 15. Decisions settled for v0.1

The original open questions were settled in the frozen contract, ADR, and configuration guides:

- **Spring Boot compatibility:** Spring Boot 4.2 servlet MVC on Java 17+; Boot 3.5 compatibility is deferred.
- **Configuration prefix:** `fileroute.*`.
- **Token format:** standard JWT HS256 behind the `UploadTokenService` SPI; signing secrets must be at least 32 UTF-8 bytes, with an ephemeral local secret warning for local development.
- **Completion model:** synchronous typed callback returning `serverData`; at-least-once semantics with `uploadId` as the idempotency key.
- **Presign model:** batch presign with per-file complete.
- **Provider selection:** configurable `local` or `s3` provider; local is for development only and emits a warning.
- **Rejected uploads:** mismatched or rejected objects are deleted on a best-effort basis, now including magic-byte mismatches.
- **Route config endpoint:** public by default; route middleware is the presign authorization gate.
- **Sample app:** includes a full static browser flow in addition to the route endpoints.
- **0.2.0 hardening decisions:** opt-in S3 presigned POST with exact `content-length-range` (PUT remains default); signed downloads issued server-side via `FileRouteStorage` (S3 presigned GET or local HMAC link, with authorization left to the application); magic-byte validation enabled by default; `kid`-based token rotation with verification-only `previous-signing-secrets`; opt-in local temp sweep plus S3 lifecycle guidance.

See [docs/HTTP_CONTRACT.md](docs/HTTP_CONTRACT.md), [docs/configuration.md](docs/configuration.md), [docs/security.md](docs/security.md), and [ADR-0001](docs/adr/0001-completion-token-and-metadata.md) for the authoritative details.

---

## 16. Action checklist (completed for v0.1)

- [x] Decide Boot version support and property prefix.
- [x] Finalize the public API sketch and route model.
- [x] Finalize endpoint payloads and completion-token claims.
- [x] Decide validation and deletion behavior for rejected uploads.
- [x] Add repository scaffolding and license.
- [x] Add Maven wrapper and enforcer rules.
- [x] Add parent POM project metadata and release profile.
- [x] Add README with an honest scope statement.
- [x] Implement token → storage SPI → local provider → web layer → S3 provider.
- [x] Add unit, integration, and MockMvc tests.
- [x] Add sample route + static demo page.
- [x] Document S3/R2/MinIO setup, CORS, IAM, and security limitations.
- [x] Verify Maven Central release with a dry run.
- [x] Publish `0.1.0` and `0.1.1` to Maven Central.
- [x] Implement the 0.2.0 hardening feature set (issue #3) and document its behavior.

---

## 17. 0.2.0 hardening status

Implemented on the issue #3 branch:

- **Presigned POST:** `fileroute.s3.presigned-post=true` returns signed `POST` form targets with exact `content-length-range`; `PresignedUpload` carries optional `fields` omitted when empty; `AwsCredentialsProvider` auto-configuration signs policies. Default remains presigned PUT.
- **Signed downloads:** `FileRouteStorage` public bean issues `PresignedDownload` targets using `fileroute.download-url-ttl` (15 minutes default, 7-day max); S3 uses `presignGetObject`, local uses HMAC-signed `/local/download/{key}` links with constant-time verification, `403 DOWNLOAD_LINK_INVALID` / `410 DOWNLOAD_LINK_EXPIRED`, and safe serving headers independent of `serve-files`.
- **Magic-byte validation:** `StorageProvider.readPrefix` plus local/S3 ranged reads; `FileSignatures` checks common MIME types at completion with `fileroute.validation.verify-file-signatures` default `true`; mismatches return `422 CONTENT_TYPE_MISMATCH` and trigger best-effort deletion.
- **Signing-key rotation:** derived `kid` in JWT headers; `fileroute.previous-signing-secrets` verifies old tokens only; validation rejects short, blank, duplicate, or active-equal previous secrets; unknown/missing `kid` is rejected.
- **Abandoned upload cleanup:** S3 lifecycle guidance in `docs/s3-setup.md`; optional local sweep (`fileroute.cleanup.enabled=false`, `stale-temp-age=24h`, `interval=1h`) that removes only stale managed temp files, skips active uploads, and is rejected for non-local providers.
- **Docs, sample, frontend, CI:** updated all guides and contract notes, sample callback/signed link and POST handling, TypeScript helper POST/fields/download types, and CI test/type-check steps.

Remaining future work (not in 0.2.0): resumable/S3-multipart uploads, background S3 cleanup, deeper content inspection/antivirus (Tika/`UploadInspector`), asynchronous callbacks/outbox, metrics/Actuator endpoints, WebFlux, Spring Boot 3.5 compatibility, published frontend/React package, end-to-end typed route code generation, and built-in rate limiting/quotas.
