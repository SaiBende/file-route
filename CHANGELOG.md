# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

Planned hardening release; the POMs are set to `0.2.0`. The v0.1 HTTP contract remains backward compatible.

### Added

- Opt-in S3 presigned `POST` upload targets through `fileroute.s3.presigned-post=true` (default `false`). The signed SigV4 policy fixes the bucket, key, `Content-Type`, and exact `["content-length-range", size, size]`; presign responses add an optional `fields` map and omit it for `PUT` targets. Added `AwsCredentialsProvider` auto-configuration for POST policy signing.
- Signed download URLs for private objects through the auto-configured `FileRouteStorage` bean (`presignDownload(key)` and `presignDownload(key, ttl)`) with `fileroute.download-url-ttl` (default `15m`, maximum 7 days). S3 returns presigned `GET` URLs for prefixed keys; local mode serves HMAC-signed links from `GET {basePath}/local/download/{key}` with constant-time verification, safe serving headers, `403 DOWNLOAD_LINK_INVALID`, and `410 DOWNLOAD_LINK_EXPIRED`, independent of `serve-files`.
- Magic-byte validation at completion for common image, document, archive, audio, and video MIME types, enabled by default through `fileroute.validation.verify-file-signatures`. Added the `StorageProvider.readPrefix` SPI extension and local/S3 ranged prefix reads; mismatches return `422 CONTENT_TYPE_MISMATCH` and attempt best-effort deletion.
- Completion-token signing-key rotation: tokens carry a derived `kid` header, the active `fileroute.signing-secret` signs new tokens, and `fileroute.previous-signing-secrets` verifies older tokens. Unknown `kid` values are rejected; previous secrets are validated for length, blanks, duplicates, and equality with the active secret.
- Optional disabled-by-default local stale temporary-file cleanup (`fileroute.cleanup.enabled`, `stale-temp-age=24h`, `interval=1h`). The sweep removes only old managed `upload-*.part`/`metadata-*.part` files, skips active uploads, never deletes completed objects, and is rejected for non-local providers.
- Documentation for S3 bucket lifecycle rules as the abandoned-upload backstop, presigned POST, signed downloads, magic-byte validation, key rotation, and local cleanup.

### Changed

- Completion tokens now require the derived `kid` header. Tokens minted by 0.1.x without `kid` are rejected as `TOKEN_INVALID`; drain in-flight uploads before a rolling 0.2.0 upgrade. `previous-signing-secrets` only verifies tokens that carry a known `kid`.
- Updated the sample application to return and display a signed download link, handle presigned POST targets with `FormData`, and cover magic-byte rejection in tests.
- Updated the repository-only TypeScript helper with optional `PresignedUpload.fields`, multipart POST upload handling, `resolveUrl`, and `PresignedDownload` types.
- Updated configuration metadata Javadoc, startup diagnostics (`downloadUrlTtl`), and CI to run tests and frontend type-checking.

### Security

- Presigned POST policies now allow S3-compatible storage to enforce exact upload sizes at the bucket instead of relying only on post-upload verification.
- Magic-byte validation rejects declared MIME types whose leading bytes do not match, while continuing to document that it is not malware scanning or full file validation.
- Signed download URLs keep buckets private and give applications a server-side way to issue short-lived access links after authorization.
- Signing-key rotation allows retiring completion-token secrets without immediately invalidating in-flight tokens; local download links are tied to the active secret and invalidate on rotation.
- Documented remaining limitations: default presigned PUT post-upload size verification, at-least-once callbacks with `uploadId` idempotency, signed-not-encrypted metadata, separate starter and bucket CORS, bearer download links, no built-in rate limiting or S3 cleanup job, and no end-to-end typed route code generation.

## [0.1.1] - 2026-12-25

### Security

- Upgrade Spring Boot from 4.2.0 to 4.2.1, which manages Apache Tomcat 11.0.30 and addresses reported embedded Tomcat vulnerabilities inherited through `spring-boot-starter-webmvc`.

## [0.1.0] - 2026-12-20

First public release.

### Added

- `file-route-spring-boot-starter` for Spring Boot 4.2 servlet MVC applications on Java 17+.
- Declarative `@FileRouter` and `@FileRoute` route registration with startup validation for slugs, size and count limits, media type rules, duplicate routes, metadata types, and handler completeness.
- Batch presign endpoint and per-file complete endpoint, plus a public route config endpoint.
- Typed `FileRouteHandler<M, R>` middleware and completion callbacks; callback results are returned as typed `serverData`.
- Signed JWT HS256 completion tokens with route, upload ID, file metadata, and middleware metadata claims; configurable upload-URL and completion-token TTLs, a 4 KB metadata cap, and signing-secret validation.
- Local development provider with streaming size enforcement, atomic writes, path-traversal and symlink protections, an ephemeral-secret warning, and optional file serving with safe response headers.
- S3-compatible provider for AWS S3, Cloudflare R2, and MinIO with presigned PUT targets, HEAD verification, rejection cleanup, path-style access, key prefixes, public URL resolution, and support for custom `S3Client` and `S3Presigner` beans.
- RFC 9457 `ProblemDetail` error responses with stable error codes, `Cache-Control: no-store` on presign and complete responses, and safe error details.
- `fileroute.*` configuration properties, startup validation, auto-configuration metadata, provider selection, CORS support, and startup diagnostics.
- Runnable `sample-app` with a `user-avatar` route, development `X-Dev-User` auth filter, typed callback result, local and S3 profiles, and a static browser upload demo.
- Repository-only framework-agnostic TypeScript helper in `frontend/file-route-client.ts` with strict type checking.
- Documentation covering the quickstart, configuration reference, S3/R2/MinIO setup, frontend integration, security limitations, HTTP contract, release process, and ADR-0001 for completion tokens and metadata.
- Open-source project files: Apache-2.0 license, README, contributing guide, security policy, code of conduct, changelog, CI workflow, and GitHub issue and pull request templates.
- Sonatype Central release profile with GPG signing, attached sources and Javadoc jars, manual publishing approval, and a release-version guard that rejects SNAPSHOT versions.
- Unit, MockMvc, sample-app, and MinIO Testcontainers tests covering route validation, token handling, storage providers, web errors, auto-configuration, and the end-to-end upload flow.

### Security

- Storage credentials are never required in YAML; they come from the AWS default credential chain or user-provided beans, and documentation examples use environment placeholders or local development fallbacks only.
- Completion metadata is signed, not encrypted, and is documented as visible to the browser and unsuitable for secrets or sensitive personal data.
- v0.1 limitations are documented explicitly: post-upload S3 size verification rather than prevention, at-least-once callbacks with `uploadId` idempotency, separate starter and bucket CORS configuration, and no built-in malware scanning or download-URL signing.
- The release profile refuses to publish SNAPSHOT versions, and release credentials, GPG keys, and tokens are kept outside the repository.
