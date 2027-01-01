/**
 * Minimal framework-agnostic browser helper for file-route-spring-boot-starter.
 *
 * <p>This file lives in the repository as sample code; it is not a published npm package. It
 * follows the v0.1 HTTP flow plus its backward-compatible hardening extensions: runtime route
 * config, batch presign, one direct PUT with the exact returned headers or one multipart POST with
 * the returned form fields, and one completion request per file. Route slugs and `serverData`
 * types are not generated; supply the result type at the call site.
 */

export const DEFAULT_BASE_PATH = "/api/uploads";

/** Public upload constraints returned by `GET {basePath}/{slug}/config`. */
export interface RouteConfig {
  slug: string;
  description: string;
  maxSize: number;
  maxFiles: number;
  allowedTypes: string[];
}

/** Route constraints echoed by a presign response. */
export interface RouteLimits {
  slug: string;
  maxSize: number;
  maxFiles: number;
  allowedTypes: string[];
}

/** One upload target returned by a batch presign request. */
export interface PresignedUpload {
  uploadId: string;
  url: string;
  method: string;
  headers: Record<string, string>;
  /** Signed form fields for a POST target; absent for PUT targets. */
  fields?: Record<string, string>;
  expiresAt: string;
  token: string;
}

/**
 * Time-limited download target returned by an application endpoint or callback. Applications issue
 * these with the starter's server-side `FileRouteStorage` bean after authorizing the request.
 */
export interface PresignedDownload {
  url: string;
  expiresAt: string;
}

/** Response from `POST {basePath}/{slug}/presign`. */
export interface PresignResponse {
  route: RouteLimits;
  uploads: PresignedUpload[];
}

/** Verified stored-file description returned by completion. */
export interface StoredFile {
  key: string;
  originalFilename: string;
  size: number;
  contentType: string;
  etag?: string;
  publicUrl?: string;
}

/** Response from `POST {basePath}/{slug}/complete`. */
export interface CompleteResponse<TServerData = unknown> {
  uploadId: string;
  file: StoredFile;
  /** Present only when the route callback returns a value other than `Void`. */
  serverData?: TServerData;
}

/** RFC 9457 problem body returned by the starter, including its stable `code`. */
export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  code?: string;
  route?: string | null;
  uploadId?: string | null;
  [key: string]: unknown;
}

export interface FileRouteErrorOptions {
  status: number;
  code?: string;
  detail?: string;
  problem?: ProblemDetail;
}

/** Error for non-2xx starter responses, parsed from the RFC 9457 body when present. */
export class FileRouteError extends Error {
  readonly status: number;
  readonly code: string | undefined;
  readonly detail: string | undefined;
  readonly problem: ProblemDetail | undefined;

  constructor(message: string, options: FileRouteErrorOptions) {
    super(message);
    this.name = "FileRouteError";
    this.status = options.status;
    this.code = options.code;
    this.detail = options.detail;
    this.problem = options.problem;
  }
}

/** Error raised when client-side validation fails before a presign request is sent. */
export class FileRouteValidationError extends Error {
  readonly issues: string[];

  constructor(issues: readonly string[]) {
    super(issues.join(" "));
    this.name = "FileRouteValidationError";
    this.issues = [...issues];
  }
}

/** Extra headers for starter endpoint calls; a function is resolved before every call. */
export type HeaderSource = HeadersInit | (() => HeadersInit | Promise<HeadersInit>);

export interface FileRouteClientOptions {
  /**
   * Base path of the starter endpoints. Defaults to `/api/uploads`. An absolute URL is also
   * accepted.
   */
  basePath?: string;
  /**
   * Origin of the starter when it is not same-origin, for example `http://localhost:8080`.
   * Relative endpoint and local upload URLs are resolved against this value.
   */
  baseUrl?: string;
  /**
   * Headers added only to starter endpoint requests, such as auth or tenant headers. They are
   * never added to the storage PUT or POST; PUT uses only the presign response's exact headers and
   * POST sends only the signed form fields plus the file part.
   */
  headers?: HeaderSource;
  /**
   * Fetch credentials mode for starter endpoint requests (for example `"include"` for
   * cross-origin cookie auth). Never applied to the storage PUT or POST.
   */
  credentials?: RequestCredentials;
  /** Fetch implementation; defaults to `globalThis.fetch`. */
  fetch?: typeof globalThis.fetch;
}

export interface FileRouteCallOptions {
  signal?: AbortSignal;
}

/** Input used for client-side validation against the runtime route config. */
export type RouteValidationConfig = Pick<
  RouteConfig,
  "maxSize" | "maxFiles" | "allowedTypes"
>;

/**
 * Minimal client for the starter HTTP contract.
 *
 * <p>`upload` and `uploadOne` fetch the route config, validate the files locally, presign the
 * batch, upload each file with the returned PUT or POST target, and complete each upload
 * sequentially. There are no automatic retries and no upload progress events. Use `presign` and
 * `complete` directly for a custom flow.
 */
export class FileRouteClient {
  private readonly apiBase: string;
  private readonly apiOrigin: string;
  private readonly headerSource: HeaderSource | undefined;
  private readonly credentials: RequestCredentials | undefined;
  private readonly fetchImpl: typeof globalThis.fetch;

  constructor(options: FileRouteClientOptions = {}) {
    const basePath = options.basePath ?? DEFAULT_BASE_PATH;
    const fallback =
      options.baseUrl ??
      (typeof globalThis.location !== "undefined" ? globalThis.location.href : undefined);
    if (fallback === undefined && !/^[a-z][a-z0-9+.-]*:\/\//i.test(basePath)) {
      throw new TypeError("FileRouteClient requires options.baseUrl outside a browser");
    }

    const resolved = fallback === undefined ? new URL(basePath) : new URL(basePath, fallback);
    if (resolved.protocol !== "http:" && resolved.protocol !== "https:") {
      throw new TypeError("FileRouteClient base URL must use http or https");
    }
    resolved.search = "";
    resolved.hash = "";

    this.apiBase = resolved.toString().replace(/\/+$/, "");
    this.apiOrigin = resolved.origin;
    this.headerSource = options.headers;
    this.credentials = options.credentials;
    this.fetchImpl = options.fetch ?? defaultFetch;
  }

  /** Fetches the public runtime constraints for a route. */
  async getRouteConfig(
    slug: string,
    options: FileRouteCallOptions = {},
  ): Promise<RouteConfig> {
    return this.requestJson<RouteConfig>(
      this.routeUrl(slug, "config"),
      { method: "GET" },
      options,
      "Route configuration request failed",
    );
  }

  /**
   * Requests upload targets for a batch. The starter validates the batch and runs route middleware;
   * `upload` performs client-side route-config validation before calling this method.
   */
  async presign(
    slug: string,
    files: readonly File[],
    options: FileRouteCallOptions = {},
  ): Promise<PresignResponse> {
    const body = JSON.stringify({
      files: files.map((file) => ({ name: file.name, size: file.size, type: file.type })),
    });
    return this.requestJson<PresignResponse>(
      this.routeUrl(slug, "presign"),
      { method: "POST", body },
      options,
      "Presign request failed",
    );
  }

  /**
   * Completes one upload with its bearer completion token. Retries may invoke the route callback
   * again; the server treats `uploadId` as the idempotency key.
   */
  async complete<TServerData = unknown>(
    slug: string,
    uploadId: string,
    token: string,
    options: FileRouteCallOptions = {},
  ): Promise<CompleteResponse<TServerData>> {
    return this.requestJson<CompleteResponse<TServerData>>(
      this.routeUrl(slug, "complete"),
      {
        method: "POST",
        body: JSON.stringify({ uploadId }),
        authorization: `Bearer ${token}`,
      },
      options,
      "Completion request failed",
    );
  }

  /**
   * Resolves a starter-relative URL, such as a local upload or local signed download link, against
   * the API origin. Absolute storage URLs are returned unchanged.
   */
  resolveUrl(url: string): string {
    if (/^https?:\/\//i.test(url)) {
      return url;
    }
    return new URL(url, this.apiOrigin + "/").toString();
  }

  /**
   * Runs the full flow for one or more files and returns completion responses in request order.
   *
   * <p>Each storage PUT sends only the presign response's `headers`, method, and target URL. Each
   * storage POST sends the returned `fields` as multipart form fields followed by the `file` part,
   * letting the browser set the multipart content type. Client-level auth headers and credentials
   * are intentionally not applied to storage requests.
   */
  async upload<TServerData = unknown>(
    slug: string,
    files: readonly File[],
    options: FileRouteCallOptions = {},
  ): Promise<CompleteResponse<TServerData>[]> {
    if (files.length === 0) {
      throw new FileRouteValidationError(["Select at least one file to upload."]);
    }

    const route = await this.getRouteConfig(slug, options);
    const issues = validateFiles(files, route);
    if (issues.length > 0) {
      throw new FileRouteValidationError(issues);
    }

    const presign = await this.presign(slug, files, options);
    if (!Array.isArray(presign.uploads) || presign.uploads.length !== files.length) {
      throw new FileRouteError("Presign response did not include one upload per file", {
        status: 200,
      });
    }

    const results: CompleteResponse<TServerData>[] = [];
    for (let index = 0; index < files.length; index += 1) {
      const file = files[index];
      const upload = presign.uploads[index];
      if (file === undefined || upload === undefined) {
        throw new FileRouteError("Presign response did not include one upload per file", {
          status: 200,
        });
      }
      if (
        !upload.uploadId ||
        !upload.url ||
        !upload.method ||
        !upload.token ||
        upload.headers === null ||
        typeof upload.headers !== "object"
      ) {
        throw new FileRouteError("Presign response contained an incomplete upload target", {
          status: 200,
        });
      }

      const targetUrl = this.resolveUrl(upload.url);
      const uploadInit = buildUploadInit(upload, file);
      if (options.signal !== undefined) {
        uploadInit.signal = options.signal;
      }

      const fetchImpl = this.fetchImpl;
      const uploadResponse = await fetchImpl(targetUrl, uploadInit);
      if (!uploadResponse.ok) {
        throw await errorFromResponse(
          uploadResponse,
          `Upload failed for ${file.name || "file"}`,
        );
      }

      const completed = await this.complete<TServerData>(
        slug,
        upload.uploadId,
        upload.token,
        options,
      );
      results.push(completed);
    }
    return results;
  }

  /** Convenience wrapper for a single-file route. */
  async uploadOne<TServerData = unknown>(
    slug: string,
    file: File,
    options?: FileRouteCallOptions,
  ): Promise<CompleteResponse<TServerData>> {
    const results = await this.upload<TServerData>(slug, [file], options);
    const first = results[0];
    if (first === undefined) {
      throw new FileRouteError("Upload completed without a response", { status: 0 });
    }
    return first;
  }

  private routeUrl(slug: string, action: "config" | "presign" | "complete"): string {
    return `${this.apiBase}/${encodeURIComponent(slug)}/${action}`;
  }

  private async buildHeaders(
    extraHeaders?: HeadersInit,
    authorization?: string,
  ): Promise<Headers> {
    const headers = new Headers();
    const apply = (source: HeadersInit): void => {
      new Headers(source).forEach((value, key) => {
        headers.set(key, value);
      });
    };

    if (this.headerSource !== undefined) {
      const source =
        typeof this.headerSource === "function" ? await this.headerSource() : this.headerSource;
      apply(source);
    }
    if (extraHeaders !== undefined) {
      apply(extraHeaders);
    }
    if (!headers.has("Accept")) {
      headers.set("Accept", "application/json");
    }
    if (authorization !== undefined) {
      headers.set("Authorization", authorization);
    }
    return headers;
  }

  private async requestJson<T>(
    url: string,
    request: {
      method: "GET" | "POST";
      body?: string;
      headers?: HeadersInit;
      authorization?: string;
    },
    options: FileRouteCallOptions,
    fallbackMessage: string,
  ): Promise<T> {
    const headers = await this.buildHeaders(request.headers, request.authorization);
    if (request.body !== undefined) {
      headers.set("Content-Type", "application/json");
    }

    const init: RequestInit = { method: request.method, headers };
    if (request.body !== undefined) {
      init.body = request.body;
    }
    if (this.credentials !== undefined) {
      init.credentials = this.credentials;
    }
    if (options.signal !== undefined) {
      init.signal = options.signal;
    }

    const fetchImpl = this.fetchImpl;
    const response = await fetchImpl(url, init);
    if (!response.ok) {
      throw await errorFromResponse(response, fallbackMessage);
    }

    try {
      return (await response.json()) as T;
    } catch {
      throw new FileRouteError(`${fallbackMessage}: the server returned invalid JSON`, {
        status: response.status,
      });
    }
  }
}

/**
 * Validates files against a runtime route config before presigning. Mirrors the public starter
 * rules: non-empty batch, per-file positive size and limit, concrete browser MIME type, and route
 * type allow-list. Server validation remains authoritative.
 */
export function validateFiles(
  files: readonly File[],
  route: RouteValidationConfig,
): string[] {
  const issues: string[] = [];
  if (files.length === 0) {
    return ["Select at least one file to upload."];
  }
  if (files.length > route.maxFiles) {
    issues.push(`This route accepts at most ${route.maxFiles} file(s) per upload.`);
  }

  for (const file of files) {
    const label = file.name ? `"${file.name}"` : "The file";
    if (file.size <= 0) {
      issues.push(`${label} is empty; uploads must contain at least one byte.`);
    } else if (file.size > route.maxSize) {
      issues.push(`${label} is ${file.size} bytes; the route limit is ${route.maxSize} bytes.`);
    }

    const actualType = parseMediaType(file.type);
    if (actualType === null || actualType[0] === "*" || actualType[1] === "*") {
      issues.push(`${label} does not have a concrete browser-detected content type.`);
      continue;
    }
    if (
      route.allowedTypes.length > 0 &&
      !route.allowedTypes.some((allowed) => mediaTypeMatches(actualType, allowed))
    ) {
      issues.push(`${label} has type ${file.type}, which is not allowed for this route.`);
    }
  }
  return issues;
}

function buildUploadInit(upload: PresignedUpload, file: File): RequestInit {
  if (upload.method.toUpperCase() === "POST") {
    const fields = upload.fields;
    if (!isRecord(fields)) {
      throw new FileRouteError("Presigned POST target did not include form fields", {
        status: 200,
      });
    }
    const form = new FormData();
    for (const [name, value] of Object.entries(fields)) {
      if (typeof value !== "string") {
        throw new FileRouteError("Presigned POST target contained an invalid form field", {
          status: 200,
        });
      }
      form.append(name, value);
    }
    // S3-compatible POST policies expect the file part last.
    form.append("file", file);
    return { method: "POST", body: form };
  }

  return { method: upload.method, headers: upload.headers, body: file };
}

function defaultFetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
  return globalThis.fetch(input, init);
}

function parseMediaType(value: string): readonly [string, string] | null {
  const match = /^([^\s/;]+)\/([^\s/;]+)$/.exec(value.trim().toLowerCase());
  if (match === null) {
    return null;
  }
  return [match[1] as string, match[2] as string];
}

function mediaTypeMatches(
  actual: readonly [string, string],
  allowed: string,
): boolean {
  const allowedType = parseMediaType(allowed);
  if (allowedType === null) {
    return false;
  }
  return (
    (allowedType[0] === "*" || allowedType[0] === actual[0]) &&
    (allowedType[1] === "*" || allowedType[1] === actual[1])
  );
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

async function errorFromResponse(
  response: Response,
  fallbackMessage: string,
): Promise<FileRouteError> {
  let problem: ProblemDetail | undefined;
  const contentType = response.headers.get("content-type") ?? "";
  if (contentType.toLowerCase().includes("json")) {
    try {
      const body: unknown = await response.json();
      if (isRecord(body)) {
        problem = body as ProblemDetail;
      }
    } catch {
      problem = undefined;
    }
  }

  const code = typeof problem?.code === "string" ? problem.code : undefined;
  const detail = typeof problem?.detail === "string" ? problem.detail : undefined;
  const title = typeof problem?.title === "string" ? problem.title : undefined;

  let message: string;
  if (code !== undefined) {
    message = `${code}: ${detail ?? title ?? fallbackMessage}`;
  } else if (detail !== undefined) {
    message = detail;
  } else {
    const statusText = response.statusText ? ` ${response.statusText}` : "";
    message = `${fallbackMessage} (HTTP ${response.status}${statusText})`;
  }

  const errorOptions: FileRouteErrorOptions = { status: response.status };
  if (code !== undefined) {
    errorOptions.code = code;
  }
  if (detail !== undefined) {
    errorOptions.detail = detail;
  }
  if (problem !== undefined) {
    errorOptions.problem = problem;
  }
  return new FileRouteError(message, errorOptions);
}
