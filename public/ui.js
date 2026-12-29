import { icon } from "./icons.js";

/**
 * Safe DOM element builder — NEVER uses innerHTML.
 * All text content is inserted strictly as Text nodes, preventing XSS.
 */
export function el(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  if (attrs) {
    for (const [k, v] of Object.entries(attrs)) {
      if (v === null || v === undefined || v === false) continue;
      if (k === "class") node.className = v;
      else if (k === "text") node.textContent = String(v);
      else if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2).toLowerCase(), v);
      else if (v === true) node.setAttribute(k, "");
      else node.setAttribute(k, String(v));
    }
  }
  for (const child of children.flat(Infinity)) {
    if (child === null || child === undefined || child === false) continue;
    node.appendChild(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return node;
}

export function clear(node) {
  while (node.firstChild) node.removeChild(node.firstChild);
  return node;
}

export function toast(message, kind = "info") {
  const region = document.getElementById("toast-region");
  if (!region) return;
  const node = el("div", { class: `toast ${kind}`, text: message });
  region.appendChild(node);
  setTimeout(() => node.remove(), 4200);
}

export function statusBadge(status, label) {
  const cls = ["active", "expiring", "expires_today", "expired", "future", "unknown"].includes(status) ? status : "neutral";
  return el("span", { class: `badge badge-${cls}`, text: label || status || "Unknown" });
}

export function btnIcon(label, iconName, onClick, opts = {}) {
  return el("button", {
    type: "button",
    class: `btn-icon ${opts.class || ""}`,
    "aria-label": label,
    title: label,
    onClick,
  }, icon(iconName, 20), opts.badge > 0 ? el("span", { class: "badge-count", text: opts.badge > 99 ? "99+" : String(opts.badge) }) : null);
}

export function openModal({ title, body, footer, sheet = false, onClose }) {
  const prevFocus = document.activeElement;
  const backdrop = el("div", { class: `modal-backdrop${sheet ? " sheet" : ""}`, role: "presentation" });
  const dialog = el("div", { class: "modal-dialog", role: "dialog", "aria-modal": "true", "aria-label": title });

  function close() {
    document.removeEventListener("keydown", onKey);
    backdrop.remove();
    if (prevFocus && typeof prevFocus.focus === "function") prevFocus.focus();
    if (onClose) onClose();
  }
  function onKey(e) {
    if (e.key === "Escape") close();
  }
  backdrop.addEventListener("click", (e) => {
    if (e.target === backdrop) close();
  });
  document.addEventListener("keydown", onKey);

  dialog.append(
    el("div", { class: "modal-head" },
      el("h2", { style: "font-size:1.125rem;font-weight:700", text: title }),
      btnIcon("Close dialog", "x", close)
    ),
    el("div", { class: "modal-body" }, body),
    footer ? el("div", { class: "modal-foot" }, footer(close)) : null
  );
  backdrop.appendChild(dialog);
  document.body.appendChild(backdrop);

  const firstFocusable = dialog.querySelector("button, [href], input, select, textarea");
  if (firstFocusable) firstFocusable.focus();
  return close;
}

export function confirmDialog({ title, message, confirmLabel = "Confirm", danger = false, onConfirm }) {
  openModal({
    title,
    body: el("p", { class: "text-muted", text: message }),
    footer: (close) => [
      el("button", { type: "button", class: "btn btn-secondary", text: "Cancel", onClick: close }),
      el("button", {
        type: "button",
        class: `btn ${danger ? "btn-danger" : "btn-primary"}`,
        text: confirmLabel,
        onClick: async () => { close(); await onConfirm(); },
      }),
    ],
  });
}

export function fieldGroup({ id, label, hint, error, control }) {
  return el("div", { class: "field" },
    label ? el("label", { for: id, text: label }) : null,
    control,
    hint ? el("div", { class: "field-hint", text: hint }) : null,
    error ? el("div", { class: "field-error", role: "alert", text: error }) : null
  );
}

export function loadingCard(text = "Loading…") {
  return el("div", { class: "card" }, el("div", { class: "empty-state" }, el("p", { text })));
}

/**
 * Real in-browser camera capture modal using getUserMedia (environment camera preferred).
 * Returns a real PNG File via onCapture(file) — handles permission denial & missing camera cleanly.
 */
export function openCameraModal(onCapture) {
  let stream = null;
  const video = el("video", { autoplay: true, playsinline: true, muted: true, style: "width:100%;max-height:55vh;border-radius:8px;background:#0b192e;object-fit:cover" });
  const canvas = el("canvas", { style: "display:none" });
  const preview = el("img", { alt: "Captured invoice preview", style: "display:none;width:100%;max-height:55vh;border-radius:8px;object-fit:contain;background:#0b192e" });
  const status = el("p", { class: "text-sm text-muted", text: "Requesting camera permission…" });
  const captureBtn = el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Capture photo", disabled: true });
  const retakeBtn = el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Retake", style: "display:none" });
  const useBtn = el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Use photo & scan", style: "display:none" });
  let capturedBlob = null;

  function stopStream() {
    if (stream) {
      stream.getTracks().forEach((t) => t.stop());
      stream = null;
    }
  }

  const close = openModal({
    title: "Capture bill with camera",
    body: el("div", { class: "stack" }, video, preview, canvas, status),
    footer: (closeFn) => [
      captureBtn,
      retakeBtn,
      useBtn,
      el("button", { type: "button", class: "btn btn-ghost btn-sm", text: "Cancel", onClick: () => { stopStream(); closeFn(); } }),
    ],
    onClose: stopStream,
  });

  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    status.textContent = "Live camera API is unavailable in this browser/context (use HTTPS or localhost). Choose a photo file instead.";
    video.style.display = "none";
    return;
  }

  navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: "environment" }, width: { ideal: 1600 }, height: { ideal: 1200 } } })
    .then((s) => {
      stream = s;
      video.srcObject = s;
      status.textContent = "Align your receipt inside the frame and tap Capture photo.";
      captureBtn.disabled = false;
    })
    .catch((err) => {
      video.style.display = "none";
      status.textContent = `Camera permission denied or unavailable (${err.name || "error"}). You can still upload a photo file or paste text.`;
    });

  captureBtn.addEventListener("click", () => {
    const w = video.videoWidth || 1280;
    const h = video.videoHeight || 720;
    canvas.width = w; canvas.height = h;
    canvas.getContext("2d").drawImage(video, 0, 0, w, h);
    canvas.toBlob((blob) => {
      if (!blob) return;
      capturedBlob = blob;
      preview.src = URL.createObjectURL(blob);
      video.style.display = "none";
      preview.style.display = "block";
      captureBtn.style.display = "none";
      retakeBtn.style.display = "inline-flex";
      useBtn.style.display = "inline-flex";
      status.textContent = "Check that the bill text is sharp and readable.";
    }, "image/png");
  });

  retakeBtn.addEventListener("click", () => {
    capturedBlob = null;
    preview.style.display = "none";
    video.style.display = "block";
    captureBtn.style.display = "inline-flex";
    retakeBtn.style.display = "none";
    useBtn.style.display = "none";
    status.textContent = "Align your receipt and tap Capture photo.";
  });

  useBtn.addEventListener("click", () => {
    if (!capturedBlob) return;
    const file = new File([capturedBlob], `camera-bill-${Date.now()}.png`, { type: "image/png" });
    stopStream();
    close();
    onCapture(file);
  });
}
