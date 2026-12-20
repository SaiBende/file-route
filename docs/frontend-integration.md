# Frontend Integration

The v0.1 frontend flow is deliberately small and framework-agnostic:

```text
GET  {basePath}/{slug}/config       public route limits
POST {basePath}/{slug}/presign      batch targets, tokens, and exact upload headers
PUT  {upload.url}                   raw bytes, using the returned method and headers exactly
POST {basePath}/{slug}/complete     Authorization: Bearer {upload.token}
```

The full wire format is frozen in [HTTP_CONTRACT.md](HTTP_CONTRACT.md). This page covers the repository helper, a manual `fetch` flow, authentication, CORS, and the v0.1 limitations.

## Repository helper

The helper is [frontend/file-route-client.ts](../frontend/file-route-client.ts). It is repository/sample code for v0.1, **not a published npm package**. It has no framework dependency and uses the standard browser `fetch`, `File`, and `Headers` APIs.

To type-check it:

```bash
cd frontend
npm install
npm run typecheck
```

The helper exports:

- `FileRouteClient` with `getRouteConfig`, `presign`, `complete`, `upload`, and `uploadOne`;
- `validateFiles` for client-side route-config validation;
- `FileRouteError` for non-2xx starter responses;
- `FileRouteValidationError` for validation failures before presign;
- TypeScript interfaces matching the v0.1 JSON payloads.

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
  // These are never sent on the storage PUT.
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
4. Upload each file with the returned method, URL, and headers.
5. Complete each upload sequentially with its token and upload ID.
6. Return the complete responses in request order.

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

S3/R2/MinIO return absolute storage URLs. The helper preserves them and does not send them through the application origin.

## Authentication

The starter's endpoints are ordinary HTTP endpoints. The route middleware is the authentication gate for presign. The completion endpoint is protected by the signed completion token.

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

The helper intentionally does **not** apply these headers to the storage PUT. A presigned S3 PUT has a fixed signed-header set. Adding a header can break the signature; omitting or changing one can also break it. The upload request must use only:

```ts
{
  method: upload.method,
  headers: upload.headers,
  body: file,
}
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
| Frontend → starter | `GET /config`, `POST /presign`, `POST /complete`, and local-mode uploads | `fileroute.cors.allowed-origins`, or a custom Spring CORS setup |
| Frontend → bucket | Direct S3/R2/MinIO `PUT` | Bucket CORS policy |

Configuring one does not configure the other. In S3 mode, both are normally needed when the frontend and API are on different origins.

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

Then use the helper's default `basePath`. Presign, complete, local uploads, and local file previews all go through the Vite proxy, so starter CORS is not involved. The S3 PUT still goes directly to the bucket and still needs bucket CORS.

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

Use this when you do not want the helper or need a custom retry/progress implementation. It uses one file for clarity; a batch repeats the PUT and complete steps for each `uploads[]` entry.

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
  const putResponse = await fetch(target, {
    method: upload.method,
    headers: upload.headers, // exact headers, no additions
    body: file,
  });
  if (!putResponse.ok) {
    throw new Error(await problemMessage(putResponse));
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
- Use `upload.method`, `upload.url`, and `upload.headers` exactly. Do not merge ambient auth headers into the PUT.
- Keep the completion token out of query strings, logs, analytics, and page URLs.
- Complete each file separately with its own token and `uploadId`.
- `serverData` is omitted when the route callback returns `Void`.
- Successful presign and complete responses use `Cache-Control: no-store`; do not cache them in a service worker or application state longer than necessary.
- The completion token is signed, not encrypted. Do not put secrets or sensitive personal data in route metadata.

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

Client-side validation does not replace server-side validation. Declared filenames, sizes, and MIME types are client-supplied; the server checks the policy and later verifies the stored object's size and content type.

## Errors and retries

Non-2xx responses from the starter are RFC 9457 `application/problem+json` bodies. `FileRouteError` exposes:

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
| `409 UPLOAD_NOT_FOUND` | Ensure the PUT succeeded and the object is visible; then retry complete if appropriate. |
| `422 SIZE_MISMATCH` / `422 CONTENT_TYPE_MISMATCH` | The stored object does not match the declaration. The starter attempts to delete it; do not loop without fixing the source. |
| `502 STORAGE_ERROR` | Investigate storage configuration, credentials, and connectivity. |

The helper does not automatically retry. Completion is at-least-once, so if a complete request fails after the server ran the callback, retrying complete is expected to invoke the callback again. Make the callback idempotent using `uploadId`. If you need per-file retry or partial-batch recovery, use the exposed `presign` and `complete` methods or implement the manual flow.

## v0.1 frontend limitations

- No generated route slugs or `serverData` types. The helper is generic; define result interfaces manually.
- No published React/Vue package, hooks, drag-and-drop, or UI components.
- No upload progress events; the helper uses `fetch`.
- No automatic retry, resumable upload, multipart upload, or pause/resume.
- No built-in download-URL signing or file authorization.
- No built-in file-content inspection, antivirus, or image sanitization.

For production use, add authentication and rate limiting at the presign endpoint, validate and scan files according to your risk model, and follow the guidance in [Security and limitations](security.md).
