# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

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
