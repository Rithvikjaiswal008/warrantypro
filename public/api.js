let csrfToken = null;

export function setCsrfToken(tok) {
  csrfToken = tok || null;
}

async function resyncCsrfToken() {
  try {
    const r = await fetch("/api/auth/me", { method: "GET", credentials: "same-origin" });
    if (!r.ok) return false;
    const d = await r.json();
    if (d && d.ok && d.csrfToken) {
      csrfToken = d.csrfToken;
      return true;
    }
  } catch {}
  return false;
}

export async function api(path, opts = {}, _retriedCsrf = false) {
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
  let resp;
  try {
    resp = await fetch(path, {
      method,
      headers,
      body,
      credentials: "same-origin",
    });
  } catch (e) {
    return { status: 0, ok: false, data: { ok: false, error: "Network error — server may be waking up. Please retry in a moment." } };
  }
  const ct = resp.headers.get("Content-Type") || "";
  if (ct.includes("application/json")) {
    const data = await resp.json();
    if (resp.status === 403 && !_retriedCsrf && typeof data?.error === "string" && data.error.includes("CSRF") && path !== "/api/auth/me") {
      if (await resyncCsrfToken()) return api(path, opts, true);
    }
    if (!resp.ok && !data.error) data.error = `Request failed (${resp.status})`;
    return { status: resp.status, ok: resp.ok && data.ok !== false, data };
  }
  const text = await resp.text();
  if (!resp.ok) {
    const msg = (resp.status === 502 || resp.status === 503 || resp.status === 504)
      ? "Server is waking up — please wait a few seconds and retry."
      : `Request failed (${resp.status}).`;
    return { status: resp.status, ok: false, data: { ok: false, error: msg } };
  }
  return { status: resp.status, ok: resp.ok, data: text };
}

export async function uploadRaw(path, file, extraHeaders = {}, _retriedCsrf = false) {
  const headers = {
    "X-Filename": encodeURIComponent(file.name || "invoice"),
    ...extraHeaders,
  };
  if (csrfToken) headers["X-CSRF-Token"] = csrfToken;
  let resp;
  try {
    resp = await fetch(path, {
      method: "POST",
      headers,
      body: file,
      credentials: "same-origin",
    });
  } catch (e) {
    return { status: 0, ok: false, data: { ok: false, error: "Upload interrupted — check your connection or retry in a moment." } };
  }
  const ct = resp.headers.get("Content-Type") || "";
  if (ct.includes("application/json")) {
    const data = await resp.json();
    if (resp.status === 403 && !_retriedCsrf && typeof data?.error === "string" && data.error.includes("CSRF")) {
      if (await resyncCsrfToken()) return uploadRaw(path, file, extraHeaders, true);
    }
    if (!resp.ok && !data.error) data.error = `Upload failed (${resp.status})`;
    return { status: resp.status, ok: resp.ok && data.ok !== false, data };
  }
  const msg = (resp.status === 502 || resp.status === 503 || resp.status === 504)
    ? "Server is waking up — please wait a few seconds and re-upload."
    : (resp.status === 413 ? "File exceeds maximum allowed size (20 MB)." : `Upload failed (${resp.status}).`);
  return { status: resp.status, ok: false, data: { ok: false, error: msg } };
}
