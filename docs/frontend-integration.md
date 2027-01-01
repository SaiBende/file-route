# Frontend Integration

The frontend flow is deliberately small and framework-agnostic:

```text
GET  {basePath}/{slug}/config       public route limits
POST {basePath}/{slug}/presign      batch targets, tokens, and upload fields/headers
PUT  {upload.url}                   raw bytes with exact headers (default target)
  or
POST {upload.url}                   multipart form fields + file part (presigned POST target)
POST {basePath}/{slug}/complete     Authorization: Bearer {upload.token}
```

For private files, your application authorizes a request and returns a time-limited download URL issued with the server-side `FileRouteStorage` bean:

```text
GET  {your-app download endpoint}  application authorizes and calls FileRouteStorage
GET  {download.url}                S3 presigned GET or local signed download link
```

The v0.1 wire format remains frozen; 0.2.0 hardening additions are backward compatible and documented in [HTTP_CONTRACT.md](HTTP_CONTRACT.md). This page covers the repository helper, a manual `fetch` flow, signed downloads, authentication, CORS, and current limitations.

## Repository helper

The helper is [frontend/file-route-client.ts](../frontend/file-route-client.ts). It is repository/sample code, **not a published npm package**. It has no framework dependency and uses the standard browser `fetch`, `FormData`, `File`, and `Headers` APIs.

To type-check it:

```bash
cd frontend
npm install
npm run typecheck
```

The helper exports:

- `FileRouteClient` with `getRouteConfig`, `presign`, `complete`, `resolveUrl`, `upload`, and `uploadOne`;
- `validateFiles` for client-side route-config validation;
- `FileRouteError` for non-2xx starter responses;
- `FileRouteValidationError` for validation failures before presign;
- TypeScript interfaces matching the JSON payloads, including `PresignedUpload` with optional `fields` for POST targets and `PresignedDownload` for application-issued download links.

Route slugs and callback result types are not generated. Supply the result type at the call site.

## Basic usage

```ts
import {
  FileRouteClient,
  FileRouteError,
  FileRouteValidationError,
} from "./file-route-client";

interface AvatarServerData {
  uploadId: string;
  userId: string;
  key: string;
  avatarUrl: string | null;
}

const client = new FileRouteClient({
  // Defaults to "/api/uploads".
  basePath: "/api/uploads",

  // Optional headers for the starter's config/presign/complete requests.
  // These are never sent on the storage PUT or POST.
  // headers: async () => ({ Authorization: `Bearer ${await getSessionToken()}` }),

  // Optional cross-origin cookie mode for the starter's requests.
  // credentials: "include",
});

async function uploadAvatar(file: File) {
  try {
    const result = await client.uploadOne<AvatarServerData>("user-avatar", file);

    console.log(result.file.key, result.file.size, result.file.contentType);
    if (result.serverData) {
      console.log(result.serverData.userId, result.serverData.avatarUrl);
    }
    return result;
  } catch (error) {
    if (error instanceof FileRouteValidationError) {
      // Render these near the file picker.
      console.error(error.issues);
    } else if (error instanceof FileRouteError) {
      if (error.code === "UNAUTHORIZED") {
        // Send the user to sign in.
      }
      console.error(error.status, error.code, error.detail);
    } else {
      // Network failure, abort, or another fetch error.
      console.error(error);
    }
    throw error;
  }
}
```

`uploadOne` and `upload` perform this sequence:

1. Fetch the route's public config.
2. Validate file count, size, and MIME type locally.
3. Presign the whole batch once.
4. Upload each file with the returned method and URL: a `PUT` with the exact returned `headers`, or a multipart `POST` with the returned `fields` followed by the `file` part.
5. Complete each upload sequentially with its token and upload ID.
6. Return the complete responses in request order.

The helper automatically selects the multipart POST path when `upload.method` is `POST` (or `post`) and requires `upload.fields` to be present. Otherwise it preserves the v0.1 PUT behavior.

For a batch route, use `upload`:

```ts
const results = await client.upload<MyServerData>("documents", [fileA, fileB]);
```

`FileRouteValidationError.issues` is an array of human-readable strings. The helper's validation is a UX optimization; the server still validates every request.

## Base URL and local upload URLs

The default `basePath` is `/api/uploads` and the default origin is the current page.

The local provider returns a relative upload URL such as:

```text
/api/uploads/local/user-avatar/{uploadId}
```

The helper resolves that URL against the **API origin**, not against an arbitrary page URL:

```ts
const client = new FileRouteClient({
  baseUrl: "http://localhost:8080", // starter origin
  basePath: "/api/uploads",
});
```

`baseUrl` is useful when the frontend runs on another origin, for example a Vite dev server on port 5173. If you use a same-origin proxy, leave `baseUrl` unset and keep the default path.

S3/R2/MinIO return absolute storage URLs. The helper preserves them and does not send them through the application origin. Local signed download URLs returned by `FileRouteStorage` are relative for the same reason; resolve them against the API origin before using them:

```ts
const downloadUrl = client.resolveUrl(serverData.downloadUrl);
```

## Authentication

The starter's endpoints are ordinary HTTP endpoints. The route middleware is the authentication gate for presign. The completion endpoint is protected by the signed completion token. Signed download URLs are bearer capabilities; your application must authorize the request before issuing one.

### Bearer or custom headers

Use the helper's `headers` option for headers that should accompany config, presign, and complete requests:

```ts
const client = new FileRouteClient({
  basePath: "/api/uploads",
  headers: () => ({
    Authorization: `Bearer ${getAccessToken()}`,
    "X-Tenant": getCurrentTenant(),
  }),
});
```

The helper intentionally does **not** apply these headers to the storage PUT or POST. A presigned S3 PUT has a fixed signed-header set. Adding a header can break the signature; omitting or changing one can also break it. The upload request must use only:

```ts
// Default PUT target
{
  method: upload.method,
  headers: upload.headers,
  body: file,
}
```

For a presigned POST target, send only the signed form fields and the file part. Let the browser set the multipart `Content-Type` boundary:

```ts
const form = new FormData();
for (const [name, value] of Object.entries(upload.fields ?? {})) {
  form.append(name, value);
}
// S3-compatible POST policies expect the file part last.
form.append("file", file);
await fetch(targetUrl, { method: "POST", body: form });
```

For the complete request, the helper overrides `Authorization` with the completion token. Do not use a long-lived application token there.

### Cookies and CSRF

If the starter endpoints use same-origin session cookies, the browser sends them by default. If they are cross-origin, pass `credentials: "include"` and configure CORS to allow credentials. The starter's built-in `fileroute.cors.allowed-origins` mapping does **not** enable credentialed CORS, so cookie-based cross-origin auth needs an explicit Spring Security/CORS configuration.

Cookie-authenticated `POST` requests also need CSRF protection. Send the CSRF token in the header your Spring Security configuration expects and allow that header in CORS. Bearer-token auth avoids CSRF but must protect the token from XSS; keep it in memory where practical and do not put it in URLs or logs.

The sample's `X-Dev-User` header is a development-only demonstration. It is trivially spoofable and must be replaced by real authentication.

## Starter CORS versus bucket CORS

There are two independent browser boundaries:

| Boundary | Requests | Configuration |
|---|---|---|
| Frontend → starter | `GET /config`, `POST /presign`, `POST /complete`, local-mode uploads, and local signed download links | `fileroute.cors.allowed-origins`, or a custom Spring CORS setup |
| Frontend → your download endpoint | `GET`/`POST` to issue signed download URLs | Your application's own CORS and authentication |
| Frontend → bucket | Direct S3/R2/MinIO `PUT` (default) or multipart `POST` (presigned POST) | Bucket CORS policy |

Configuring one does not configure the other. In S3 mode, both are normally needed when the frontend and API are on different origins. S3 presigned `GET` download URLs are usually opened directly (navigation/download) and do not need bucket CORS; if JavaScript fetches them cross-origin and reads the response, bucket CORS must also allow `GET`.

The starter's built-in mapping allows `GET`, `POST`, `PUT`, and `OPTIONS`, with `Authorization`, `Content-Type`, and `Accept`. If you use an additional custom header such as `X-Dev-User`, cross-origin requests need custom CORS configuration that allows it.

### Vite proxy

A same-origin proxy is the simplest development setup:

```ts
// vite.config.ts
import { defineConfig } from "vite";

export default defineConfig({
  server: {
    proxy: {
      "/api/uploads": {
        target: "http://localhost:8080",
        changeOrigin: true,
      },
    },
  },
});
```

Then use the helper's default `basePath`. Presign, complete, local uploads, local file previews, and local signed downloads all go through the Vite proxy, so starter CORS is not involved. The S3 PUT or POST still goes directly to the bucket and still needs bucket CORS.

Without a proxy, use a cross-origin configuration:

```ts
const client = new FileRouteClient({
  baseUrl: "http://localhost:8080",
  basePath: "/api/uploads",
});
```

```yaml
fileroute:
  cors:
    allowed-origins:
      - http://localhost:5173
```

For S3, add the same origin to the bucket CORS policy as described in [S3, R2, and MinIO setup](s3-setup.md).

## Manual fetch flow

Use this when you do not want the helper or need a custom retry/progress implementation. It uses one file for clarity; a batch repeats the upload and complete steps for each `uploads[]` entry.

```ts
const basePath = "/api/uploads";
const slug = "user-avatar";
const apiBase = new URL(basePath, window.location.origin);

// Sample-only auth header. Replace with your real auth mechanism.
const apiHeaders = { "X-Dev-User": "demo-user" };

async function problemMessage(response: Response): Promise<string> {
  const type = response.headers.get("content-type") ?? "";
  if (type.includes("json")) {
    try {
      const problem = await response.json();
      return problem.code
        ? `${problem.code}: ${problem.detail ?? problem.title ?? "request failed"}`
        : problem.detail ?? `HTTP ${response.status}`;
    } catch {
      // Fall through to a generic message.
    }
  }
  return `HTTP ${response.status}`;
}

async function upload(file: File) {
  const presignResponse = await fetch(`${basePath}/${slug}/presign`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/json",
      ...apiHeaders,
    },
    body: JSON.stringify({
      files: [{ name: file.name, size: file.size, type: file.type }],
    }),
  });
  if (!presignResponse.ok) {
    throw new Error(await problemMessage(presignResponse));
  }

  const presign = await presignResponse.json();
  const upload = presign.uploads[0];
  if (!upload) {
    throw new Error("The presign response did not contain an upload.");
  }

  // Resolve a local-mode relative URL against the API origin, not the page origin.
  const target = new URL(upload.url, apiBase.origin).toString();
  let uploadResponse;
  if (String(upload.method).toUpperCase() === "POST") {
    if (!upload.fields || typeof upload.fields !== "object") {
      throw new Error("The presigned POST target did not include form fields.");
    }
    const form = new FormData();
    for (const [name, value] of Object.entries(upload.fields)) {
      form.append(name, String(value));
    }
    // S3-compatible POST policies expect the file part last.
    form.append("file", file);
    // Do not set Content-Type: the browser must supply the multipart boundary.
    uploadResponse = await fetch(target, { method: "POST", body: form });
  } else {
    uploadResponse = await fetch(target, {
      method: upload.method,
      headers: upload.headers, // exact headers, no additions
      body: file,
    });
  }
  if (!uploadResponse.ok) {
    throw new Error(await problemMessage(uploadResponse));
  }

  const completeResponse = await fetch(`${basePath}/${slug}/complete`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/json",
      Authorization: `Bearer ${upload.token}`,
    },
    body: JSON.stringify({ uploadId: upload.uploadId }),
  });
  if (!completeResponse.ok) {
    throw new Error(await problemMessage(completeResponse));
  }

  return completeResponse.json();
}
```

Important details:

- `uploads[]` is always an array, even for a one-file route.
- Use `upload.method` and `upload.url` exactly. For PUT, send `upload.headers` exactly and do not merge ambient auth headers into the request.
- For POST targets (`presigned-post` mode), append every entry from `upload.fields` in order, then the `file` part last. Do not set a manual `Content-Type` header, merge ambient auth headers, or include `upload.headers` (it is empty for POST).
- Keep the completion token out of query strings, logs, analytics, and page URLs.
- Complete each file separately with its own token and `uploadId`.
- `serverData` is omitted when the route callback returns `Void`.
- Successful presign and complete responses use `Cache-Control: no-store`; do not cache them in a service worker or application state longer than necessary.
- The completion token is signed, not encrypted. Do not put secrets or sensitive personal data in route metadata.

## Signed downloads

The starter exposes no public endpoint that issues download links. Your application authorizes the request in its own controller/endpoint, then calls the auto-configured `FileRouteStorage` bean:

```java
// Spring MVC controller on your application
@GetMapping("/api/avatars/{key}/download-link")
ResponseEntity<Map<String, String>> downloadLink(@PathVariable String key) {
  // Authorize the current user for this key first.
  PresignedDownload download = storage.presignDownload(key);
  return ResponseEntity.ok()
      .cacheControl(CacheControl.noStore())
      .body(Map.of(
          "url", download.url().toString(),
          "expiresAt", download.expiresAt().toString()));
}
```

The response matches the `PresignedDownload` TypeScript interface (`url`, `expiresAt`). Then in the browser:

```ts
const response = await fetch(`/api/avatars/${encodeURIComponent(key)}/download-link`, {
  headers: await sessionHeaders(),
});
if (!response.ok) {
  throw new Error(await response.text());
}
const download = (await response.json()) as PresignedDownload;
// Resolve local relative URLs against the starter/API origin.
const href = client.resolveUrl(download.url);
```

- `download.url` is an absolute S3 presigned `GET` URL in S3 mode and a relative local URL in local mode.
- Opening the URL retrieves the stored file with its stored content type; the local endpoint forces `Content-Disposition: attachment` only for dangerous inline types. For local links, the server enforces expiry and returns `403 DOWNLOAD_LINK_INVALID` for a tampered/invalid link or `410 DOWNLOAD_LINK_EXPIRED` for an expired one.
- `FileRouteStorage` is in `io.github.saibende.fileroute` and `PresignedDownload` is in `io.github.saibende.fileroute.spi`; the snippet omits the Spring MVC and `Map`/`CacheControl` imports shown in the [configuration reference](configuration.md#signed-download-urls).
- The link is a bearer capability until `expiresAt`. Do not log it, put it in analytics, or persist it beyond the immediate download. Issue it only after authorization.
- Local links derive from the active completion signing secret, so rotating the secret or restarting with the ephemeral local secret invalidates outstanding local links. S3 links expire according to their own signature.
- If the file is public and you configured `public-base-url`, you can use the public URL instead; signed links keep private buckets private.

## Validation and route configuration

The runtime config endpoint lets a UI show limits without duplicating Java annotations:

```ts
const config = await client.getRouteConfig("user-avatar");

// For example, set <input accept> and show the max size in the UI.
console.log(config.maxSize, config.maxFiles, config.allowedTypes);

const issues = validateFiles([file], config);
if (issues.length > 0) {
  console.error(issues);
}
```

`allowedTypes` may contain exact types or wildcards such as `image/*`. An empty array means the route does not add a type restriction beyond the server's general validation. `maxSize` is bytes; `maxFiles` applies to the whole presign batch.

Client-side validation does not replace server-side validation. Declared filenames, sizes, and MIME types are client-supplied; the server checks the policy and at completion verifies the stored object's size, content type, and (by default) leading magic bytes for supported types.

## Errors and retries

Non-2xx responses from the starter are RFC 9457 `application/problem+json` bodies. Direct storage upload errors (S3/R2/MinIO XML/HTML error responses, including presigned POST size-policy rejections) are **not** starter problem JSON; the helper raises `FileRouteError` with the HTTP status and a generic message when no problem body is present. `FileRouteError` exposes:

- `status`: HTTP status;
- `code`: stable error code when present, such as `UNAUTHORIZED`, `FILE_TOO_LARGE`, or `SIZE_MISMATCH`;
- `detail`: safe server detail;
- `problem`: the parsed problem object, when available.

Common frontend responses:

| Status/code | What to do |
|---|---|
| `401 UNAUTHORIZED` | Authenticate; do not retry blindly. |
| `400 FILE_COUNT_EXCEEDED` | Reduce the batch or update the UI limits. |
| `413 FILE_TOO_LARGE` | Reject locally and ask for a smaller file. |
| `415 TYPE_NOT_ALLOWED` | Reject locally and show the allow-list. |
| `409 UPLOAD_NOT_FOUND` | Ensure the upload succeeded and the object is visible; then retry complete if appropriate. |
| `422 SIZE_MISMATCH` / `422 CONTENT_TYPE_MISMATCH` | The stored object does not match the declared size, content type, or magic bytes. The starter attempts to delete it; do not loop without fixing the source. |
| `403 DOWNLOAD_LINK_INVALID` / `410 DOWNLOAD_LINK_EXPIRED` | Request a fresh signed download URL from your application; do not retry the same link. |
| `502 STORAGE_ERROR` | Investigate storage configuration, credentials, permissions, and connectivity. |
| Direct storage upload failure (S3 error) | Check bucket CORS, signed fields/headers, declared size (POST enforces exact `content-length-range`), and credentials. |

The helper does not automatically retry. Completion is at-least-once, so if a complete request fails after the server ran the callback, retrying complete is expected to invoke the callback again. Make the callback idempotent using `uploadId`. If you need per-file retry or partial-batch recovery, use the exposed `presign` and `complete` methods or implement the manual flow.

## Frontend limitations

- No generated route slugs or `serverData` types. The helper is generic; define result interfaces manually.
- No published React/Vue package, hooks, drag-and-drop, or UI components.
- No upload progress events; the helper uses `fetch`.
- No automatic retry, resumable/S3-multipart upload, or pause/resume.
- No built-in download-issuing endpoint or authorization. Your application authorizes and calls `FileRouteStorage`; the helper only resolves relative URLs and types the response.
- No built-in malware scanning, full content decoding, or image sanitization. Server-side magic-byte validation is a consistency check for supported types, not proof of safety.
- Presigned POST is opt-in on the server (`fileroute.s3.presigned-post=true`) and requires bucket CORS `POST`; the default remains PUT.

For production use, add authentication and rate limiting at the presign endpoint and any download-issuing endpoint, validate and scan files according to your risk model, and follow the guidance in [Security and limitations](security.md).
