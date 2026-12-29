let csrfToken = null;

export function setCsrfToken(tok) {
  csrfToken = tok || null;
}

export async function api(path, opts = {}) {
  const method = (opts.method || "GET").toUpperCase();
  const headers = { ...(opts.headers || {}) };
  if (csrfToken && method !== "GET" && method !== "HEAD") {
    headers["X-CSRF-Token"] = csrfToken;
  }
  let body = opts.body;
  if (body && !(body instanceof Blob) && !(body instanceof ArrayBuffer) && typeof body === "object" && !opts.raw) {
    headers["Content-Type"] = "application/json";
    body = JSON.stringify(body);
  }
  const resp = await fetch(path, {
    method,
    headers,
    body,
    credentials: "same-origin",
  });
  const ct = resp.headers.get("Content-Type") || "";
  if (ct.includes("application/json")) {
    const data = await resp.json();
    if (!resp.ok && !data.error) data.error = `Request failed (${resp.status})`;
    return { status: resp.status, ok: resp.ok && data.ok !== false, data };
  }
  return { status: resp.status, ok: resp.ok, data: await resp.text() };
}

export async function uploadRaw(path, file, extraHeaders = {}) {
  const headers = {
    "X-Filename": encodeURIComponent(file.name || "invoice"),
    ...extraHeaders,
  };
  if (csrfToken) headers["X-CSRF-Token"] = csrfToken;
  const resp = await fetch(path, {
    method: "POST",
    headers,
    body: file,
    credentials: "same-origin",
  });
  const data = await resp.json();
  return { status: resp.status, ok: resp.ok && data.ok !== false, data };
}
