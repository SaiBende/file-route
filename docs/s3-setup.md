# S3, R2, and MinIO Setup

The `s3` provider works with AWS S3, Cloudflare R2, MinIO, and other S3-compatible services. By default it uses presigned `PUT` requests; `fileroute.s3.presigned-post=true` opts into presigned `POST` policy uploads with an exact `content-length-range`. The browser uploads bytes directly to the bucket; the starter signs the upload target, later verifies the stored object with a HEAD request and a short ranged read for magic-byte validation, and can issue presigned `GET` download URLs for private objects.

## What the starter needs

```yaml
fileroute:
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  # Optional during signing-secret rotation; verification only.
  # previous-signing-secrets: ${FILEROUTE_PREVIOUS_SIGNING_SECRETS}
  upload-url-ttl: 15m
  completion-token-ttl: 1h
  download-url-ttl: 15m
  s3:
    bucket: ${S3_BUCKET}
    region: ${S3_REGION}
    # endpoint: ...
    path-style-access: false
    prefix: uploads/
    public-base-url: ${S3_PUBLIC_BASE_URL:}
    presigned-post: false
  validation:
    verify-file-signatures: true
```

- `bucket` and `region` are required.
- `signing-secret` is required in S3 mode and must be at least 32 bytes. It signs completion tokens; it is not an AWS secret key. `previous-signing-secrets` only verifies tokens issued before a rotation; see [Security and limitations](security.md#signing-secret-hygiene-and-rotation).
- `endpoint` is optional for AWS S3 and required for R2/MinIO unless your environment routes the SDK another way.
- `prefix` is optional. It is applied to the stored object key, not returned in the API's unprefixed `key`.
- `public-base-url` is optional and only formats a URL. It does not grant read access or make a bucket public.
- `presigned-post` is optional and defaults to `false` (presigned `PUT`). When enabled, upload targets use `POST` form fields with an exact size policy.
- `download-url-ttl` is optional and defaults to `15m`; it controls `FileRouteStorage.presignDownload(key)` and is capped at 7 days. S3 presigned `GET` URLs use storage credentials.
- `verify-file-signatures` defaults to `true`. Completion reads up to 64 leading bytes with a ranged GET for supported MIME types; this requires `s3:GetObject` on the prefix.
- Storage credentials come from the AWS default credentials chain or custom `S3Client` / `S3Presigner` / `AwsCredentialsProvider` beans. There are no credential properties in the starter configuration. Presigned `POST` policy signing resolves credentials from `AwsCredentialsProvider`; a custom `S3Presigner` alone does not configure it.

Never put `AWS_SECRET_ACCESS_KEY`, R2 tokens, MinIO secrets, or the completion signing secret in YAML, source control, screenshots, or logs.

## Credentials

The default S3 client uses the AWS SDK default credentials chain. Depending on the environment, that can include:

- AWS environment variables (`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, and optionally `AWS_SESSION_TOKEN`);
- a shared AWS profile selected with `AWS_PROFILE`;
- an IAM role attached to an EC2 instance, ECS task, or EKS pod;
- web identity / workload identity federation;
- an SSO profile.

For R2 or MinIO, put the service's S3 access key and secret in the same default-chain mechanism, usually environment variables or a dedicated profile. For example, the names are the same; the values are issued by R2 or MinIO, not AWS.

The browser does not receive storage credentials. It receives a time-limited presigned URL whose query string contains the signature, or a set of signed POST form fields. Do not log signed URLs, form fields, or their signatures, and do not add them to analytics.

## Bucket CORS for browser uploads

The browser's direct PUT or POST goes to the bucket, so the bucket needs CORS permission independent of the starter's `fileroute.cors.allowed-origins` setting.

For AWS S3, a minimal policy that supports both upload modes (allow only the methods your application uses) looks like this:

```json
[
  {
    "AllowedOrigins": [
      "https://app.example.com",
      "http://localhost:5173"
    ],
    "AllowedMethods": [
      "PUT",
      "POST"
    ],
    "AllowedHeaders": [
      "Content-Type"
    ],
    "ExposeHeaders": [
      "ETag"
    ],
    "MaxAgeSeconds": 3600
  }
]
```

Presigned POST uploads use a browser-managed `multipart/form-data` request with the signed fields and a file part; bucket CORS must allow `POST`. Default PUT uploads require `PUT`. If frontend JavaScript fetches signed download URLs cross-origin with `fetch`, also allow `GET` and expose any response headers your code reads; navigating directly to a presigned download URL does not require bucket CORS. See [Presigned POST uploads](#presigned-post-uploads).

Apply it with the AWS CLI:

```bash
aws s3api put-bucket-cors \
  --bucket my-app-bucket \
  --cors-configuration file://bucket-cors.json
```

Guidelines:

- `AllowedOrigins` must contain exact origins, including scheme and port, with no path or trailing slash.
- Allow the methods your frontend actually uses: `PUT` for the default upload target, `POST` when `fileroute.s3.presigned-post=true`, and `GET` only if JavaScript fetches presigned download URLs cross-origin.
- Allow every header returned in each `uploads[].headers` value for PUT. For the default PUT provider this is normally `Content-Type`; if you customize the presigner, inspect the response and add the signed headers.
- Do not add the completion token to the bucket request. It is used only for the starter's complete endpoint. Presigned POST does not use the completion token as a header; its authorization is inside the signed policy fields.
- `ExposeHeaders` is optional for the bundled helper because it checks the PUT response status rather than reading the ETag. It may be useful for custom clients.
- A CORS failure happens in the browser before the request reaches storage. The exact error text varies by browser.
- Bucket CORS is not authentication. Keep the bucket private unless you intentionally publish read access.

For R2, configure the equivalent CORS policy in the bucket's dashboard settings. For MinIO, configure CORS through the MinIO Console, `mc`, or your deployment tooling; the same origin, method, and header rules apply.

## Presigned POST uploads

Set `fileroute.s3.presigned-post=true` to return SigV4 `POST` form targets instead of presigned `PUT` URLs. This is opt-in and backward compatible: the default remains `PUT`, and local storage always uses `PUT`.

- Each upload target has `method: "POST"`, empty `headers`, and a `fields` map containing `key`, `Content-Type`, `x-amz-algorithm`, `x-amz-credential`, `x-amz-date`, optional `x-amz-security-token`, `policy`, and `x-amz-signature`.
- The signed policy fixes the bucket, key, `Content-Type`, signing fields, and exact `["content-length-range", size, size]`. Storage rejects an oversized or truncated body at upload time instead of waiting for completion to notice.
- The browser must submit `multipart/form-data`: append every field in `fields` first, then append the file part named `file` last. Do not set a manual `Content-Type` header; the browser generates the multipart boundary.
- Signing resolves credentials from the `AwsCredentialsProvider` bean (the AWS default credentials chain by default), not from `S3Presigner`. If you provide only a custom `S3Presigner`, create an `AwsCredentialsProvider` bean too.
- Bucket CORS must allow `POST`. Verify that your S3-compatible provider supports browser POST policies and behaves correctly with `content-length-range`; not every provider implements identical POST semantics.
- Completion still verifies the token, stored size, stored `Content-Type`, and magic bytes, and callbacks remain at-least-once. A POST target can be reused to overwrite the same key until its policy expires, and a client can still upload without calling complete; lifecycle rules remain the abandoned-upload backstop.

The repository frontend helper and sample app automatically use the multipart path when `upload.method` is `POST` and `upload.fields` is present. See [Frontend integration](frontend-integration.md#manual-fetch-flow) for the manual equivalent.

## IAM permissions for AWS S3

The application's credentials need the operations used by presign, verification, and cleanup. A bucket-scoped policy for a prefix such as `uploads/` looks like this:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "UploadObjects",
      "Effect": "Allow",
      "Action": [
        "s3:PutObject",
        "s3:GetObject",
        "s3:DeleteObject"
      ],
      "Resource": "arn:aws:s3:::my-app-bucket/uploads/*"
    },
    {
      "Sid": "ReadBucketForMissingObjectStatus",
      "Effect": "Allow",
      "Action": "s3:ListBucket",
      "Resource": "arn:aws:s3:::my-app-bucket"
    }
  ]
}
```

Why each permission is needed:

- `s3:PutObject`: the presigned PUT URL or POST policy grants a write under the signer's permissions.
- `s3:GetObject`: HEAD verification reads object metadata, magic-byte validation uses a ranged GET for up to 64 leading bytes, and presigned GET download URLs require read permission on the prefix.
- `s3:DeleteObject`: rejected mismatched objects (including magic-byte mismatches) are deleted best-effort.
- `s3:ListBucket`: without it, a HEAD request for a missing object can return 403 instead of 404. The starter maps 404 to `UPLOAD_NOT_FOUND` (409); a 403 becomes a storage error. Scope this permission as narrowly as your security model allows.

If your bucket policy or account uses additional controls, such as explicit TLS-only access, KMS permissions, or VPC endpoints, test presign, PUT or POST, HEAD, ranged GET, DELETE, and presigned GET together. The starter does not request object ACLs.

## AWS S3 example

```yaml
fileroute:
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  s3:
    bucket: ${S3_BUCKET}
    region: ${S3_REGION}
    prefix: uploads/
```

- Omit `endpoint`.
- Keep `path-style-access: false` unless your environment requires otherwise.
- Use the bucket's actual region.
- Configure bucket CORS for the browser origin (`PUT` by default, `POST` when presigned POST is enabled).
- Add `presigned-post: true` only after confirming your bucket permits browser POST policies.
- If you want a public preview, configure `public-base-url` to a bucket/CDN URL that actually allows reads. Otherwise leave it empty and treat uploads as private, issuing time-limited links with `FileRouteStorage.presignDownload(key)`.

## Cloudflare R2 example

```yaml
fileroute:
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  s3:
    bucket: ${R2_BUCKET}
    region: auto
    endpoint: https://${R2_ACCOUNT_ID}.r2.cloudflarestorage.com
    path-style-access: false
    prefix: uploads/
    public-base-url: ${R2_PUBLIC_BASE_URL:}
```

Setup outline:

1. Create an R2 bucket.
2. Create an R2 API token with object read/write access for that bucket.
3. Make the token's access key ID and secret access key available through the AWS default chain (for example, environment variables or a dedicated profile).
4. Use `region: auto` and the account-specific R2 S3 endpoint.
5. Configure bucket CORS for the browser origin and the signed PUT headers (or POST if your R2 setup supports presigned POST policies; verify provider support before enabling `fileroute.s3.presigned-post`).
6. Set `public-base-url` only if the bucket has a public `r2.dev` URL or custom domain that is intended for direct reads. Otherwise use signed download URLs.

R2 is S3-compatible but not identical to AWS. If a custom `S3Client` or `S3Presigner` is used, verify that it does not require checksum headers that the browser is not sending. The starter's default S3 client uses `WHEN_REQUIRED` checksum calculation and validation to avoid unnecessary browser incompatibilities. Test presigned GET downloads and magic-byte ranged reads against R2; both use standard S3 GET operations.

## MinIO example

```yaml
fileroute:
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  s3:
    bucket: ${MINIO_BUCKET}
    region: us-east-1
    endpoint: http://localhost:9000
    path-style-access: true
    prefix: uploads/
    public-base-url: ${MINIO_PUBLIC_BASE_URL:}
```

Setup outline:

1. Start MinIO with a region that matches your configuration (the common local default is `us-east-1`).
2. Create the bucket and an access key with object read/write/delete permission on the bucket or prefix.
3. Put the MinIO access key and secret in the AWS default chain.
4. Set `path-style-access: true`.
5. Configure bucket CORS for the browser origin and the signed PUT headers (or `POST` when using presigned POST).
6. Use HTTPS and a real secret manager outside local development.
7. If previews use a public bucket URL, configure `public-base-url`; otherwise leave it empty and use signed downloads.

The sample application has a MinIO-friendly profile:

```powershell
$env:SAMPLE_S3_BUCKET = "uploads"
$env:SAMPLE_S3_REGION = "us-east-1"
$env:SAMPLE_S3_ENDPOINT = "http://localhost:9000"
$env:SAMPLE_S3_PATH_STYLE_ACCESS = "true"
$env:SAMPLE_S3_PREFIX = "sample-app/uploads/"
# Optional: return presigned POST targets instead of PUT URLs.
# $env:SAMPLE_S3_PRESIGNED_POST = "true"
.\mvnw.cmd -pl sample-app spring-boot:run "-Dspring-boot.run.profiles=s3"
```

Provide MinIO credentials and `FILEROUTE_SIGNING_SECRET` through your environment or secret manager.

## Object keys, prefixes, and public URLs

The starter generates a safe provider-neutral key per file:

```text
{slug}/{yyyy}/{MM}/{uploadId}{safe-extension}
```

`uploadId` is server-generated. The extension is derived from the client filename only if it is short and alphanumeric; otherwise it is omitted. The extension is not a security boundary and is not used to trust the content type.

With `fileroute.s3.prefix: uploads/`, the actual bucket object becomes:

```text
uploads/{slug}/{yyyy}/{MM}/{uploadId}{safe-extension}
```

The API's `file.key` remains the unprefixed provider-neutral key. The optional `publicUrl` is built from `public-base-url` plus the URL-encoded full prefixed key. The base URL may include a path, but it must match the bucket/CDN routing you actually configured.

A public URL does not imply public access. For private objects, omit `public-base-url` and issue time-limited signed download URLs from your application with the auto-configured `FileRouteStorage` bean:

```java
// Authorize the current user for the key first.
// FileRouteStorage is in io.github.saibende.fileroute; PresignedDownload is in
// io.github.saibende.fileroute.spi.
PresignedDownload download = storage.presignDownload(fileKey);
```

For S3, the result is a presigned `GET` URL for the prefixed object, expiring after `fileroute.download-url-ttl` (default 15 minutes) or a per-call TTL up to 7 days. The signing credentials need `s3:GetObject` on the prefix. The URL is a bearer capability: return it with `Cache-Control: no-store`, do not log it, and do not treat issuing it as authorization. The starter does not add a public download-issuing endpoint. See [Security and limitations](security.md#signed-download-urls-and-private-access).

## Verification and cleanup behavior

On completion, the starter:

1. Verifies the completion token signature, key ID (`kid`), expiry, route, upload ID, key, size, and content type.
2. Issues a HEAD request for the exact stored key.
3. Requires the object to exist with the declared size and matching MIME type.
4. When `fileroute.validation.verify-file-signatures` is enabled (default), reads up to the first 64 bytes with a ranged GET and checks them against known signatures for the declared MIME type. Types without a rule are skipped.
5. Attempts to delete the object when size, type, or magic bytes do not match.
6. Invokes the route callback only after verification succeeds.

Size, type, and magic-byte mismatches all attempt deletion best-effort. If deletion fails, the starter logs a warning without the signed URL or credentials, and the object can remain in the bucket. Use a lifecycle rule as a backstop.

By default a presigned PUT does not enforce a maximum size. The declared size is bound into the completion token and checked after the upload. An oversized object can consume upload bandwidth and temporary storage before completion rejects it. With `fileroute.s3.presigned-post=true`, the signed POST policy includes `["content-length-range", size, size]`, so storage rejects oversized or truncated bodies at upload time; completion still performs the HEAD and magic-byte checks. See [Security and limitations](security.md).

## Operational guidance

### Keep buckets private by default

The starter never changes bucket ACLs or policies. A private bucket is the safe default. If you need public delivery, use an explicit bucket policy or a CDN with the appropriate origin access controls, and put the delivery base URL in `fileroute.s3.public-base-url`.

### Add lifecycle cleanup

Bucket lifecycle rules are the primary backstop for abandoned uploads in S3-compatible storage. Objects can exist without a successful completion:

- the browser uploads but never calls complete;
- completion fails and the client never retries;
- a size/type mismatch deletion fails;
- the application crashes between upload and complete.

Presigned `POST` policies with `content-length-range` prevent oversized uploads in that mode, and presigned `PUT` targets expire, but neither stops a client from uploading an object and never calling complete. The starter has no background S3 cleanup job and cannot tell which objects your application considers committed.

Configure a lifecycle rule scoped to the upload prefix that:

- expires abandoned objects after a retention period that matches your application;
- cleans up noncurrent versions when bucket versioning is enabled;
- aborts incomplete multipart uploads if anything other than the starter's single-request PUT/POST uploads can write to the bucket.

If committed objects share the upload prefix, the lifecycle rule also expires them once they reach the configured age. Coordinate the rule with your application's retention or move committed objects to a separate prefix. Always test lifecycle behavior in a non-production bucket first.

### Consider encryption

Use bucket default encryption (SSE-S3, SSE-KMS, or the provider's equivalent) for data at rest. The starter does not add encryption headers to presigned PUT, POST, or GET requests. If your bucket policy requires specific `x-amz-server-side-encryption` headers, confirm that the browser flow sends them, or customize the presigner/policy and bucket CORS together.

### Keep clocks synchronized

Presigned URLs have a short validity window. Server and client clock skew can cause `RequestTimeTooSkewed`, `AccessDenied`, or an immediately expired URL. Use NTP and reasonable TTLs.

### Custom clients

If you provide an `S3Client`, `S3Presigner`, or `AwsCredentialsProvider` bean:

- use the same region, endpoint, path-style setting, and credentials as the starter configuration;
- keep checksum behavior compatible with browser PUTs;
- remember that presigned POST policy signing resolves credentials from `AwsCredentialsProvider`, not from `S3Presigner`; provide an `AwsCredentialsProvider` bean when customizing credentials for POST;
- ensure HEAD, ranged GET, DELETE, and presigned GET downloads use credentials that can see and read the uploaded object;
- do not log presigned URLs, POST fields, or authorization headers.

## Troubleshooting

| Symptom | Likely cause |
|---|---|
| Browser CORS error before PUT or POST | Bucket CORS is missing, has the wrong origin, does not allow `PUT` (default) or `POST` (presigned POST), or does not allow a returned signed header for PUT. |
| `SignatureDoesNotMatch` on PUT | A signed header was changed or added, the wrong URL was used, or the request method/body was altered. Send `uploads[].method` and `uploads[].headers` exactly. |
| Presigned POST rejected with a policy or signature error | `fields` were changed or omitted, a manual `Content-Type` header was set, the file part was not last/named `file`, or credentials/region/endpoint do not match. |
| POST rejected for size (`EntityTooLarge` / `EntityTooSmall` or policy condition) | The uploaded byte count differs from the declared size; the POST policy enforces the exact `content-length-range`. Read the browser error body; storage errors are not starter problem JSON. |
| `403` on presign or PUT | Credentials are missing/expired, the IAM policy lacks `s3:PutObject`, the bucket is in another account, or the endpoint/region is wrong. |
| `502 STORAGE_ERROR` during completion with magic-byte validation enabled | Credentials may lack `s3:GetObject` for the ranged prefix read, or the object body cannot be read. |
| `403` on download-URL creation or browser GET of a presigned download | Credentials/signing principal may lack `s3:GetObject` on the prefixed object, or the URL expired. |
| `403` instead of `409 UPLOAD_NOT_FOUND` on complete | The credential may lack `s3:ListBucket`, so HEAD on a missing object is forbidden rather than 404. |
| `502 STORAGE_ERROR` | The application cannot reach the endpoint, credentials are invalid, HEAD/GET/DELETE permissions are missing, or the bucket/prefix is wrong. |
| R2 PUT fails after signing | Check `region: auto`, the account endpoint, path-style, and checksum compatibility. |
| MinIO PUT fails or resolves the wrong host | Set `path-style-access: true`, use the reachable endpoint, and ensure the configured region matches MinIO. |
| Public URL returns 403 | `public-base-url` points at a private bucket or an incorrectly configured CDN path. Formatting the URL does not grant read access. |
| Object is missing after a rejected completion | The starter attempted deletion. Check bucket versioning and lifecycle rules if you need to investigate the rejected object. |
| `422 CONTENT_TYPE_MISMATCH` even though the uploaded type looks correct | Magic-byte validation found a header mismatch or a truncated/invalid file. Confirm the file's real type, or disable `fileroute.validation.verify-file-signatures` only with an alternative content check. |

For the complete error code list, see [HTTP contract](HTTP_CONTRACT.md). For frontend configuration and the difference between starter CORS and bucket CORS, see [Frontend integration](frontend-integration.md).
