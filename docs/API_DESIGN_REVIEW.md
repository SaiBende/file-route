# File Route Starter — DX Review, v0.1/v0.2 Scope, and Contract Changes

- **Status:** Historical design review — v0.1 decisions implemented
- **Date:** 2026-12-10
- **Updated:** 2026-12-20
- **Project:** `io.github.saibende:file-route-spring-boot-starter`

> **Historical context:** This review shaped the v0.1 contract and scope. The authoritative current behavior is in [HTTP_CONTRACT.md](HTTP_CONTRACT.md), [ADR-0001](adr/0001-completion-token-and-metadata.md), and the guides in this directory. Proposals here that are not reflected there were deferred or rejected for v0.1.

---

## Part 1 — DX Critique

The annotation-based DX is the right shape. The friction is concentrated in the HTTP contract and upload lifecycle, not in the annotations themselves.

1. **The presign response returns too little.** A URL and token are not enough. The frontend also needs `uploadId`, `method`, the exact `headers` that were signed (`Content-Type`, metadata headers), and `expiresAt`. Without the headers map, presigned S3 PUTs will fail signature validation or bypass content-type enforcement.

2. **`maxFiles` cannot be enforced with a singular presign call.** Make `/presign` always accept a `files[]` array and return an `uploads[]` array. Validate the count and total declared size before issuing any URL. Complete remains per file. Otherwise `maxFiles` is only client-side decoration.

3. **`onUploadComplete` cannot return data.** UploadThing-style callbacks return `serverData` to the client. Here the callback returns `void`, so a React app must make another request after completion. Change it to return a typed result and include it in the completion response.

4. **Typed metadata has no defined lifetime.** `AvatarMeta` is produced at presign time but needed at completion time. The starter must carry it somewhere:
   - signed into the completion token (simple, but client-visible and size-limited)
   - encrypted into the token
   - stored server-side, requiring an SPI and a default store

   This is the biggest hidden design issue. For v0.1, signed token claims are acceptable if metadata is small and contains only IDs, not secrets or sensitive PII. The route registry must capture the metadata type at startup, and the token size must be capped.

5. **`file.publicUrl()` assumes a public bucket.** The default should be private. A private S3 object has no public URL, and local mode needs a served URL for previews. Expose `file.key()`, `file.size()`, `file.contentType()`, and `Optional<String> publicUrl()`. Add a storage service for presigned download URLs. The sample callback should rely on a configured public base URL, not an implicit one.

6. **Principal handling is fragile.** `principal == null` is not a reliable auth check. Spring Security can supply an anonymous authentication token, and apps without Spring Security have no principal. Pass an `UploadRequestContext` with `principal()` returning an optional `UploadPrincipal` (`id`, `name`, `isAuthenticated()`). Define built-in `UploadUnauthorizedException` and `UploadForbiddenException` with 401/403 mapping.

7. **Local development still has friction.** `signing-secret: ${FILEROUTE_SECRET}` means the app will not start until an environment variable is set, which contradicts “offline dev without AWS keys.” When `provider=local` and no secret is supplied, generate an ephemeral secret and log a loud warning. Also define a local root directory and a safe local file-serving URL so previews work consistently.

8. **CORS is the first React failure.** There are two separate CORS layers:
   - React dev server → presign/complete endpoints
   - browser → S3/R2/MinIO bucket

   Add `fileroute.cors.allowed-origins` for the starter endpoints, document the bucket CORS configuration, and show a Vite proxy setup. If cookie auth is used, CSRF and `credentials: include` must be documented. Bearer-token auth avoids CSRF but needs explicit CORS headers.

9. **Storage configuration is missing operational knobs.** The YAML needs `path-style-access` for MinIO, region `auto` guidance for R2, an optional key prefix, a public base URL or CDN URL, and TTLs. Credentials should come from the AWS default chain or environment variables, not YAML; also honor a user-provided `S3Client` bean. Test the AWS SDK checksum behavior against R2/MinIO before shipping.

10. **TypeScript type safety will not match UploadThing.** UploadThing benefits from a shared TypeScript router. Java + React cannot infer route slugs and payload types across the network. For v0.1, provide a generic TS helper plus a runtime config endpoint. Full codegen or OpenAPI-based typed clients belong in v0.2. Do not advertise end-to-end typed routes yet.

11. **Size limits are post-upload verification, not prevention.** A presigned PUT does not enforce `maxSize`. `/complete` can reject and delete an oversized object, but storage and bandwidth were already consumed. Document this honestly; add lifecycle cleanup and rate limiting. Presigned POST policies with `content-length-range` are a v0.2 improvement.

12. **Callback transactions and retries need an explicit contract.** A lambda cannot carry `@Transactional`. Document that users should delegate to a transactional service method. Completion is at-least-once; `uploadId` is the idempotency key. Callback failure should fail `/complete` so the client can retry, and retries must be safe.

---

## Part 2 — v0.1.0 vs v0.2.0

UploadThing’s real advantages are the frontend package, shared TypeScript types, progress UX, presets, and hosted ingest. The server-side route/presign/callback model is the part we can match in v0.1.

### Must-have for v0.1.0

- Annotation route DSL with startup validation and duplicate detection
- Auth context with optional principal, 401/403 exceptions, and route-level middleware
- Typed metadata carried to completion, with documented limits
- Typed completion result returned as `serverData`
- Batch presign endpoint with URL, method, headers, token, expiry, and upload IDs
- Complete endpoint with token verification, HEAD existence/size/type checks, rejection/deletion
- S3-compatible provider (S3/R2/MinIO) and local provider, switchable by config
- Local mode without AWS keys; ephemeral secret; local file-serving URL
- Route config endpoint for frontend validation
- CORS configuration for starter endpoints and documented bucket CORS
- Stable RFC 9457 error responses with error codes
- Sample app with a working browser flow: presign → PUT → complete → callback result
- Tests: tokens, local end-to-end, MinIO integration, endpoint errors
- Maven Central-ready release setup
- A minimal framework-agnostic TS helper in the repo/sample, even if not separately published

### Move to v0.2.0

- Published React/TypeScript package with hooks, components, progress, drag-and-drop, retries
- Code generation or OpenAPI-based typed clients
- Multipart/resumable uploads and presigned POST size enforcement
- Async callbacks/outbox and optional persistent upload sessions
- File-inspection/AV hooks, file-type presets, `onUploadError`
- Per-route public/private visibility and multiple buckets/providers
- WebFlux support and, if desired, Boot 3.5 compatibility
- Quota/rate-limit integrations, Actuator/admin route inspection

---

## Part 3 — Concrete Changes Before Milestone 1

### Java API

Use a two-type route definition:

```java
FileRouteHandler<AvatarMeta, AvatarResult> avatarUpload()
```

- `AvatarMeta` = middleware output, carried to completion.
- `AvatarResult` = `serverData` returned to the frontend.
- Middleware receives `UploadRequestContext`, not `(request, principal)`.
- `ctx.principal()` returns `Optional<UploadPrincipal>`.
- `ctx.files()`, `ctx.request()`, and `ctx.route()` cover validation needs.
- `StoredFile` exposes `uploadId`, `key`, `size`, `contentType`, `originalFilename`, and `Optional<String> publicUrl()`.
- Add a `FileRouteStorage` bean for presigned download URLs.
- Make `@FileRouter` meta-annotated with `@Component`; document proxy/bean requirements and validate routes at startup.

### HTTP contract

- `POST /{slug}/presign` with `files` array
  - response: `route` constraints plus `uploads[]`, each containing `uploadId`, `url`, `method`, `headers`, `expiresAt`, `token`
- `POST /{slug}/complete` with bearer token and `uploadId`
  - response: `file` plus `serverData`
- `GET /{slug}/config`
  - returns `maxSize`, `maxFiles`, `allowedTypes`, optional description
- Use `Authorization` for the completion token, not a query parameter.
- Use `application/problem+json` with `code`, `route`, `uploadId`, and safe `detail`.

### Configuration additions

Keep the flat `fileroute.s3` block for DX, but add:

- `upload-url-ttl`
- `completion-token-ttl`
- `cors.allowed-origins`
- `limits.max-file-size`
- `s3.path-style-access`
- `s3.prefix`
- `s3.public-base-url`
- `local.root`
- `local.public-base-url`

For `provider=local`, allow the secret to be omitted and generate one at startup. For `provider=s3`, fail fast if the bucket, region, or secret is missing. Document credentials as environment/default-chain configuration.

### Open decisions at review time (settled for v0.1)

- Metadata: signed token claims for v0.1 (signed, not encrypted, with a 4 KB cap and guidance not to store secrets or sensitive PII).
- Local file serving: optional starter endpoint under `basePath` with safe headers.
- TS helper: sample-only framework-agnostic helper for v0.1; a published package is deferred.
- Callback: synchronous only in v0.1, at-least-once with `uploadId` idempotency.
- Boot compatibility: Spring Boot 4.2 servlet MVC on Java 17+.
- Size limits: presigned PUT with post-upload HEAD verification and rejection cleanup in v0.1; presigned POST policies are deferred to v0.2.

These decisions were settled in the frozen [HTTP_CONTRACT.md](HTTP_CONTRACT.md), [ADR-0001](adr/0001-completion-token-and-metadata.md), and the configuration/security guides. The local vertical slice and S3/MinIO integration are implemented and verified.
