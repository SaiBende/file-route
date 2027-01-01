# S3, R2, and MinIO Setup

The `s3` provider works with AWS S3, Cloudflare R2, MinIO, and other S3-compatible services that support presigned `PUT` requests. The browser uploads bytes directly to the bucket; the starter only signs the upload target and later verifies the stored object with a HEAD request.

## What the starter needs

```yaml
fileroute:
  provider: s3
  signing-secret: ${FILEROUTE_SIGNING_SECRET}
  upload-url-ttl: 15m
  completion-token-ttl: 1h
  s3:
    bucket: ${S3_BUCKET}
    region: ${S3_REGION}
    # endpoint: ...
    path-style-access: false
    prefix: uploads/
    public-base-url: ${S3_PUBLIC_BASE_URL:}
```

- `bucket` and `region` are required.
- `signing-secret` is required in S3 mode and must be at least 32 bytes. It signs completion tokens; it is not an AWS secret key.
- `endpoint` is optional for AWS S3 and required for R2/MinIO unless your environment routes the SDK another way.
- `prefix` is optional. It is applied to the stored object key, not returned in the API's unprefixed `key`.
- `public-base-url` is optional and only formats a URL. It does not grant read access or make a bucket public.
- Storage credentials come from the AWS default credentials chain or custom `S3Client` / `S3Presigner` beans. There are no credential properties in the starter configuration.

Never put `AWS_SECRET_ACCESS_KEY`, R2 tokens, MinIO secrets, or the completion signing secret in YAML, source control, screenshots, or logs.

## Credentials

The default S3 client uses the AWS SDK default credentials chain. Depending on the environment, that can include:

- AWS environment variables (`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, and optionally `AWS_SESSION_TOKEN`);
- a shared AWS profile selected with `AWS_PROFILE`;
- an IAM role attached to an EC2 instance, ECS task, or EKS pod;
- web identity / workload identity federation;
- an SSO profile.

For R2 or MinIO, put the service's S3 access key and secret in the same default-chain mechanism, usually environment variables or a dedicated profile. For example, the names are the same; the values are issued by R2 or MinIO, not AWS.

The browser does not receive storage credentials. It receives a time-limited presigned URL whose query string contains the signature. Do not log that URL or add it to analytics.

## Bucket CORS for browser uploads

The browser's PUT goes directly to the bucket, so the bucket needs CORS permission independent of the starter's `fileroute.cors.allowed-origins` setting.

For AWS S3, a minimal policy looks like this:

```json
[
  {
    "AllowedOrigins": [
      "https://app.example.com",
      "http://localhost:5173"
    ],
    "AllowedMethods": [
      "PUT"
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

Apply it with the AWS CLI:

```bash
aws s3api put-bucket-cors \
  --bucket my-app-bucket \
  --cors-configuration file://bucket-cors.json
```

Guidelines:

- `AllowedOrigins` must contain exact origins, including scheme and port, with no path or trailing slash.
- Allow the methods your frontend actually uses. The starter's upload flow uses `PUT`.
- Allow every header returned in each `uploads[].headers` value. For the default provider this is normally `Content-Type`; if you customize the presigner, inspect the response and add the signed headers.
- Do not add the completion token to the bucket request. It is used only for the starter's complete endpoint.
- `ExposeHeaders` is optional for the bundled helper because it checks the PUT response status rather than reading the ETag. It may be useful for custom clients.
- A CORS failure happens in the browser before the request reaches storage. The exact error text varies by browser.
- Bucket CORS is not authentication. Keep the bucket private unless you intentionally publish read access.

For R2, configure the equivalent CORS policy in the bucket's dashboard settings. For MinIO, configure CORS through the MinIO Console, `mc`, or your deployment tooling; the same origin, method, and header rules apply.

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

- `s3:PutObject`: the presigned URL grants a PUT under the signer's permissions.
- `s3:GetObject`: HEAD verification reads object metadata.
- `s3:DeleteObject`: rejected mismatched objects are deleted best-effort.
- `s3:ListBucket`: without it, a HEAD request for a missing object can return 403 instead of 404. The starter maps 404 to `UPLOAD_NOT_FOUND` (409); a 403 becomes a storage error. Scope this permission as narrowly as your security model allows.

If your bucket policy or account uses additional controls, such as explicit TLS-only access, KMS permissions, or VPC endpoints, test presign, PUT, HEAD, and DELETE together. The starter does not request object ACLs.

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
- Configure bucket CORS for the browser origin.
- If you want a public preview, configure `public-base-url` to a bucket/CDN URL that actually allows reads. Otherwise leave it empty and treat uploads as private.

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
5. Configure bucket CORS for the browser origin and the signed PUT headers.
6. Set `public-base-url` only if the bucket has a public `r2.dev` URL or custom domain that is intended for direct reads.

R2 is S3-compatible but not identical to AWS. If a custom `S3Client` or `S3Presigner` is used, verify that it does not require checksum headers that the browser is not sending. The starter's default S3 client uses `WHEN_REQUIRED` checksum calculation and validation to avoid unnecessary browser incompatibilities.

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
5. Configure bucket CORS for the browser origin and the signed PUT headers.
6. Use HTTPS and a real secret manager outside local development.
7. If previews use a public bucket URL, configure `public-base-url`; otherwise leave it empty.

The sample application has a MinIO-friendly profile:

```powershell
$env:SAMPLE_S3_BUCKET = "uploads"
$env:SAMPLE_S3_REGION = "us-east-1"
$env:SAMPLE_S3_ENDPOINT = "http://localhost:9000"
$env:SAMPLE_S3_PATH_STYLE_ACCESS = "true"
$env:SAMPLE_S3_PREFIX = "sample-app/uploads/"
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

A public URL does not imply public access. For private objects, omit `public-base-url` and create download URLs in your application when needed. v0.1 does not provide a download-URL API.

## Verification and cleanup behavior

On completion, the starter:

1. Verifies the completion token signature, expiry, route, upload ID, key, size, and content type.
2. Issues a HEAD request for the exact stored key.
3. Requires the object to exist with the declared size and matching MIME type.
4. Attempts to delete the object when size or type does not match.
5. Invokes the route callback only after verification succeeds.

Deletion after a mismatch is best-effort. If it fails, the starter logs a warning without the signed URL or credentials, and the object can remain in the bucket. Use a lifecycle rule as a backstop.

A presigned PUT does not enforce a maximum size. The declared size is bound into the completion token and checked after the upload. An oversized object can consume upload bandwidth and temporary storage before completion rejects it. See [Security and limitations](security.md).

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

Use bucket default encryption (SSE-S3, SSE-KMS, or the provider's equivalent) for data at rest. The starter does not add encryption headers to the presigned PUT. If your bucket policy requires specific `x-amz-server-side-encryption` headers, confirm that the browser flow sends them, or customize the presigner and bucket CORS together.

### Keep clocks synchronized

Presigned URLs have a short validity window. Server and client clock skew can cause `RequestTimeTooSkewed`, `AccessDenied`, or an immediately expired URL. Use NTP and reasonable TTLs.

### Custom clients

If you provide an `S3Client` or `S3Presigner` bean:

- use the same region, endpoint, path-style setting, and credentials as the starter configuration;
- keep checksum behavior compatible with browser PUTs;
- ensure HEAD and DELETE are performed by the same client that can see the uploaded object;
- do not log presigned URLs or authorization headers.

## Troubleshooting

| Symptom | Likely cause |
|---|---|
| Browser CORS error before PUT | Bucket CORS is missing, has the wrong origin, does not allow `PUT`, or does not allow a returned signed header. |
| `SignatureDoesNotMatch` on PUT | A signed header was changed or added, the wrong URL was used, or the request method/body was altered. Send `uploads[].method` and `uploads[].headers` exactly. |
| `403` on presign or PUT | Credentials are missing/expired, the IAM policy lacks `s3:PutObject`, the bucket is in another account, or the endpoint/region is wrong. |
| `403` instead of `409 UPLOAD_NOT_FOUND` on complete | The credential may lack `s3:ListBucket`, so HEAD on a missing object is forbidden rather than 404. |
| `502 STORAGE_ERROR` | The application cannot reach the endpoint, credentials are invalid, HEAD/DELETE permissions are missing, or the bucket/prefix is wrong. |
| R2 PUT fails after signing | Check `region: auto`, the account endpoint, path-style, and checksum compatibility. |
| MinIO PUT fails or resolves the wrong host | Set `path-style-access: true`, use the reachable endpoint, and ensure the configured region matches MinIO. |
| Public URL returns 403 | `public-base-url` points at a private bucket or an incorrectly configured CDN path. Formatting the URL does not grant read access. |
| Object is missing after a rejected completion | The starter attempted deletion. Check bucket versioning and lifecycle rules if you need to investigate the rejected object. |

For the complete error code list, see [HTTP contract](HTTP_CONTRACT.md). For frontend configuration and the difference between starter CORS and bucket CORS, see [Frontend integration](frontend-integration.md).
