# ADR-0001: Completion Token and Metadata Transport

- **Status:** Accepted for v0.1.0; amended for 0.2.0 key rotation
- **Date:** 2026-12-10
- **Updated:** 2027-01-01
- **Deciders:** Maintainers
- **Related:** `docs/HTTP_CONTRACT.md`

## Context

The starter must carry typed middleware metadata from the presign request to the completion request without requiring a database. The metadata is produced before the upload and is needed inside `onUploadComplete` after the upload.

The completion token must be verifiable without server-side state, bound to the route and storage key, and safe to send from a browser.

## Decision

Use a **JWT signed with HS256** as the completion token.

- Implementation: a vetted JOSE/JWT library (`com.nimbusds:nimbus-jose-jwt`), not a hand-rolled token format.
- Token transport: `Authorization: Bearer <token>`. Never in a query parameter.
- Signature secret: configured through `fileroute.signing-secret`, minimum 32 bytes. The active secret signs new tokens.
- Local development: if `provider=local` and no secret is configured, generate an ephemeral random secret at startup and log a warning.
- S3 mode: fail startup when the secret is missing or too short.
- Token TTL: `fileroute.completion-token-ttl`, default 1 hour.
- Presigned URL TTL: `fileroute.upload-url-ttl`, default 15 minutes.
- The completion token may outlive the upload URL so large uploads can still be completed.
- JWT header key ID (`kid`): derived from the signing secret (first 8 bytes of SHA-256, base64url encoded). Tokens with an unknown or missing `kid` are rejected, including tokens issued by 0.1.x; drain in-flight uploads before upgrading. During rotation, `fileroute.previous-signing-secrets` lists verification-only secrets (each at least 32 bytes, non-blank, unique, and different from the active secret); new tokens never use them. Retire a previous secret after at least the completion-token TTL has elapsed since the new active secret reached all instances.
- Local signed download URLs derive their HMAC key from the active signing secret with a separate domain-separated derivation; previous signing secrets never verify local download links, so changing the active secret immediately invalidates outstanding local links. S3 presigned upload/download URLs use storage credentials and are unaffected by signing-secret rotation.

### Claims

| Claim | Purpose |
|---|---|
| `iss` | `fileroute` |
| `sub` | Authenticated principal ID, or omitted for anonymous uploads |
| `route` | Route slug |
| `uploadId` | Server-generated upload identifier |
| `key` | Exact storage object key |
| `size` | Expected object size in bytes |
| `type` | Expected content type |
| `name` | Original client filename, used in the completion response |
| `meta` | JSON object returned by middleware |
| `iat` | Issued-at time |
| `exp` | Expiry time |

### Metadata handling

- The route registry captures the metadata type from `FileRouteHandler<M, R>` at startup using Spring's `ResolvableType`.
- Metadata is serialized to JSON with a dedicated Jackson mapper and deserialized only after signature and expiry verification.
- Metadata must serialize to a JSON object. The declared metadata type is resolved from `FileRouteHandler<M, R>` at startup.
- Metadata is capped at **4 KB** serialized size. Presign fails with a clear error when exceeded.
- The token is signed, **not encrypted**. Metadata is visible to the browser. It must not contain secrets, passwords, access tokens, or sensitive PII. Store only IDs when possible.
- If confidential metadata is required, applications should store an ID in the token and resolve the record from their own database.
- A future version may add JWE, encrypted metadata, or an `UploadSessionStore` SPI.

### Replay and idempotency

The token can be replayed until it expires. Completion is therefore **at-least-once**. The callback must treat `uploadId` as its idempotency key. The starter does not claim exactly-once delivery.

## Alternatives considered

1. **Server-side session store**
   - Pros: metadata confidentiality, single-use tokens, quota tracking.
   - Cons: introduces state and clustering concerns; conflicts with the zero-database drop-in goal.
   - Deferred to an optional SPI.

2. **Re-run middleware at completion**
   - Pros: no metadata in the token.
   - Cons: middleware may have side effects, may depend on request data that has changed, and may not be safe to run twice.

3. **Custom HMAC token**
   - Pros: no JWT dependency.
   - Cons: non-standard, easier to get wrong, and harder for users to inspect or replace.
   - Rejected.

4. **JWE / encrypted token**
   - Pros: metadata confidentiality.
   - Cons: larger tokens and more crypto surface for v0.1.
   - Deferred.

## Consequences

- The flow remains stateless and works across application instances without shared storage.
- Typed metadata works with the target DX, but users must keep it small and non-sensitive.
- Token verification is centralized behind an `UploadTokenService` SPI so applications can replace the default implementation.
- A token can be replayed; callbacks must be idempotent.
- The JWT library adds a small runtime dependency to the starter.
