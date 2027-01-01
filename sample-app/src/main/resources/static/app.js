(() => {
  "use strict";

  const BASE_PATH = "/api/uploads";
  const ROUTE_SLUG = "user-avatar";
  const DEV_USER_HEADER = "X-Dev-User";
  const STEP_ORDER = ["presign", "put", "complete", "callback"];

  const elements = {
    form: document.getElementById("uploadForm"),
    config: document.getElementById("routeConfig"),
    devUser: document.getElementById("devUser"),
    fileInput: document.getElementById("fileInput"),
    button: document.getElementById("uploadButton"),
    status: document.getElementById("status"),
    steps: document.getElementById("steps"),
    resultCard: document.getElementById("resultCard"),
    resultSummary: document.getElementById("resultSummary"),
    resultJson: document.getElementById("resultJson"),
    previewArea: document.getElementById("previewArea"),
    avatarPreview: document.getElementById("avatarPreview"),
    avatarLink: document.getElementById("avatarLink"),
  };

  let routeConfig = null;

  elements.form.addEventListener("submit", handleSubmit);
  elements.fileInput.addEventListener("change", () => {
    if (elements.status.dataset.kind === "error") {
      setStatus("", "");
    }
  });

  loadConfig();

  async function loadConfig() {
    try {
      const response = await fetch(`${BASE_PATH}/${ROUTE_SLUG}/config`, {
        headers: { Accept: "application/json" },
      });
      if (!response.ok) {
        throw await apiError(response, "Route configuration could not be loaded");
      }
      routeConfig = await response.json();
      elements.config.textContent = describeConfig(routeConfig);
      elements.config.classList.add("ready");
    } catch (error) {
      routeConfig = null;
      elements.config.textContent = `Route configuration unavailable: ${error.message}`;
      elements.config.classList.add("error");
    }
  }

  async function handleSubmit(event) {
    event.preventDefault();
    const file = elements.fileInput.files && elements.fileInput.files[0];
    if (!file) {
      setStatus("Choose an image before uploading.", "error");
      return;
    }
    const validationError = validateFile(file);
    if (validationError) {
      setStatus(validationError, "error");
      return;
    }

    const devUser = elements.devUser.value.trim();
    elements.button.disabled = true;
    resetSteps();
    hideResult();
    setStatus("Requesting a presigned upload…", "working");

    let activeStep = "presign";
    try {
      setStep("presign", "active");
      const presignHeaders = {
        "Content-Type": "application/json",
        Accept: "application/json",
      };
      if (devUser) {
        presignHeaders[DEV_USER_HEADER] = devUser;
      }
      const presign = await requestJson(
        `${BASE_PATH}/${ROUTE_SLUG}/presign`,
        {
          method: "POST",
          headers: presignHeaders,
          body: JSON.stringify({
            files: [{ name: file.name, size: file.size, type: file.type }],
          }),
        },
        "Presign failed",
      );
      const upload = Array.isArray(presign.uploads) ? presign.uploads[0] : null;
      if (!upload || !upload.url || !upload.token || !upload.uploadId) {
        throw new Error("Presign response did not include a usable upload.");
      }
      setStep("presign", "done");

      activeStep = "put";
      setStep("put", "active");
      setStatus(`Uploading ${file.name} (${formatBytes(file.size)})…`, "working");
      const targetUrl = /^https?:\/\//i.test(upload.url)
        ? upload.url
        : new URL(upload.url, window.location.origin).toString();
      let uploadResponse;
      try {
        if (String(upload.method || "PUT").toUpperCase() === "POST") {
          const form = new FormData();
          const fields = upload.fields && typeof upload.fields === "object" ? upload.fields : {};
          Object.entries(fields).forEach(([name, value]) => {
            form.append(name, String(value));
          });
          // S3-compatible POST policies expect the file part last.
          form.append("file", file);
          uploadResponse = await fetch(targetUrl, { method: "POST", body: form });
        } else {
          uploadResponse = await fetch(targetUrl, {
            method: upload.method || "PUT",
            headers: upload.headers || {},
            body: file,
          });
        }
      } catch (networkError) {
        throw new Error(`Upload request failed: ${networkError.message}`);
      }
      if (!uploadResponse.ok) {
        throw await apiError(
          uploadResponse,
          `Upload failed with HTTP ${uploadResponse.status}`,
        );
      }
      setStep("put", "done");

      activeStep = "complete";
      setStep("complete", "active");
      setStatus("Verifying the uploaded object and running the callback…", "working");
      const complete = await requestJson(
        `${BASE_PATH}/${ROUTE_SLUG}/complete`,
        {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Accept: "application/json",
            Authorization: `Bearer ${upload.token}`,
          },
          body: JSON.stringify({ uploadId: upload.uploadId }),
        },
        "Completion failed",
      );
      setStep("complete", "done");

      activeStep = "callback";
      setStep("callback", "active");
      renderResult(complete);
      setStep("callback", "done");
      setStatus(
        `Upload complete: ${complete.file.originalFilename} (${formatBytes(complete.file.size)}).`,
        "success",
      );
    } catch (error) {
      setStep(activeStep, "error");
      setStatus(error.message || "Upload failed.", "error");
    } finally {
      elements.button.disabled = false;
    }
  }

  async function requestJson(url, options, fallbackMessage) {
    let response;
    try {
      response = await fetch(url, options);
    } catch (networkError) {
      throw new Error(`${fallbackMessage}: ${networkError.message}`);
    }
    if (!response.ok) {
      throw await apiError(response, fallbackMessage);
    }
    try {
      return await response.json();
    } catch {
      throw new Error(`${fallbackMessage}: the server returned an invalid JSON response.`);
    }
  }

  async function apiError(response, fallbackMessage) {
    let detail = "";
    const contentType = response.headers.get("content-type") || "";
    try {
      if (contentType.includes("json")) {
        const body = await response.json();
        const code = body.code ? `${body.code}: ` : "";
        detail = `${code}${body.detail || body.title || ""}`.trim();
      } else if (contentType.includes("text/plain")) {
        const text = (await response.text()).trim();
        if (text && text.length <= 300) {
          detail = text;
        }
      }
    } catch {
      detail = "";
    }
    return new Error(detail || fallbackMessage);
  }

  function validateFile(file) {
    if (!file.type) {
      return "The browser could not determine this file's MIME type.";
    }
    if (!routeConfig) {
      return null;
    }
    if (typeof routeConfig.maxSize === "number" && file.size > routeConfig.maxSize) {
      return `${file.name} is ${formatBytes(file.size)}; the route limit is ${formatBytes(routeConfig.maxSize)}.`;
    }
    const allowed = Array.isArray(routeConfig.allowedTypes)
      ? routeConfig.allowedTypes
      : [];
    if (allowed.length > 0 && !allowed.some((type) => mediaTypeMatches(file.type, type))) {
      return `This route accepts ${allowed.join(", ")}.`;
    }
    return null;
  }

  function mediaTypeMatches(actual, allowed) {
    const [actualType, actualSubtype] = String(actual).toLowerCase().split("/");
    const [allowedType, allowedSubtype] = String(allowed).toLowerCase().split("/");
    return (
      (allowedType === "*" || allowedType === actualType) &&
      (allowedSubtype === "*" || allowedSubtype === actualSubtype)
    );
  }

  function describeConfig(config) {
    const types = Array.isArray(config.allowedTypes) ? config.allowedTypes : [];
    const typeText = types.length > 0 ? types.join(", ") : "any content type";
    const fileText = config.maxFiles === 1 ? "1 file" : `${config.maxFiles} files`;
    const description = config.description ? `${config.description}. ` : "";
    return `${description}Route ${config.slug} accepts ${typeText}, up to ${formatBytes(config.maxSize)} per file, ${fileText}.`;
  }

  function setStatus(message, kind) {
    elements.status.textContent = message;
    elements.status.dataset.kind = kind || "";
  }

  function setStep(step, state) {
    const item = elements.steps.querySelector(`[data-step="${step}"]`);
    if (item) {
      item.dataset.state = state;
    }
  }

  function resetSteps() {
    STEP_ORDER.forEach((step) => {
      const item = elements.steps.querySelector(`[data-step="${step}"]`);
      if (item) {
        delete item.dataset.state;
      }
    });
  }

  function hideResult() {
    elements.resultCard.hidden = true;
    elements.resultSummary.replaceChildren();
    elements.resultJson.textContent = "";
    elements.previewArea.hidden = true;
    elements.avatarPreview.removeAttribute("src");
    elements.avatarLink.hidden = true;
    elements.avatarLink.removeAttribute("href");
  }

  function renderResult(complete) {
    const file = complete.file || {};
    const serverData = complete.serverData || {};
    const avatarUrl = serverData.avatarUrl || file.publicUrl || "";
    const downloadUrl = serverData.downloadUrl || "";

    elements.resultSummary.replaceChildren();
    appendSummary("Upload ID", complete.uploadId || serverData.uploadId || "—");
    appendSummary("Dev user", serverData.userId || "—");
    appendSummary("Storage key", file.key || serverData.key || "—");
    appendSummary(
      "Original filename",
      file.originalFilename || serverData.originalFilename || "—",
    );
    appendSummary(
      "Verified size",
      typeof file.size === "number"
        ? `${formatBytes(file.size)} (${file.size} bytes)`
        : "—",
    );
    appendSummary("Content type", file.contentType || serverData.contentType || "—");
    if (file.etag) {
      appendSummary("ETag", file.etag);
    }
    appendSummary(
      "Public URL",
      avatarUrl || "Not configured (private storage)",
    );
    appendSummary("Signed download URL", downloadUrl || "—");
    if (serverData.downloadExpiresAt) {
      appendSummary("Download expires", serverData.downloadExpiresAt);
    }
    elements.resultJson.textContent = JSON.stringify(complete, null, 2);

    const safeUrl = safeHttpUrl(downloadUrl || avatarUrl);
    if (safeUrl) {
      elements.avatarPreview.onerror = () => {
        elements.previewArea.hidden = true;
      };
      elements.avatarPreview.src = safeUrl;
      elements.previewArea.hidden = false;
      elements.avatarLink.href = safeUrl;
      elements.avatarLink.hidden = false;
    }

    elements.resultCard.hidden = false;
    elements.resultCard.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }

  function appendSummary(label, value) {
    const term = document.createElement("dt");
    term.textContent = label;
    const description = document.createElement("dd");
    description.textContent = String(value);
    elements.resultSummary.append(term, description);
  }

  function safeHttpUrl(value) {
    if (!value) {
      return null;
    }
    try {
      const url = new URL(value, window.location.origin);
      return url.protocol === "http:" || url.protocol === "https:" ? url.toString() : null;
    } catch {
      return null;
    }
  }

  function formatBytes(bytes) {
    if (typeof bytes !== "number" || !Number.isFinite(bytes)) {
      return "—";
    }
    if (bytes < 1024) {
      return `${bytes} B`;
    }
    if (bytes < 1024 * 1024) {
      return `${(bytes / 1024).toFixed(1).replace(/\.0$/, "")} KB`;
    }
    return `${(bytes / (1024 * 1024)).toFixed(1).replace(/\.0$/, "")} MB`;
  }
})();
