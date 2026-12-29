import { el, clear, toast, loadingCard } from "./ui.js";
import { api } from "./api.js";

function statusPill(ok, onLabel, offLabel, warn = false) {
  const cls = ok ? "badge-active" : warn ? "badge-warn" : "badge-neutral";
  return el("span", { class: `badge ${cls}`, text: ok ? onLabel : offLabel });
}

function intCard(title, badge, desc, details = [], action = null) {
  return el("article", { class: "card", style: "margin-bottom:0" },
    el("div", { class: "card-body stack" },
      el("div", { class: "row-between" },
        el("h2", { style: "font-size:1.05rem;font-weight:700", text: title }),
        badge
      ),
      el("p", { class: "text-sm text-muted", text: desc }),
      details.length ? el("div", { class: "evidence-box stack", style: "gap:4px" },
        ...details.map((d) => el("div", { class: "text-sm", text: d }))
      ) : null,
      action
    )
  );
}

export async function renderIntegrations(app) {
  const wrap = el("div", {}, loadingCard("Checking external integrations…"));
  const [res, dbRes] = await Promise.all([api("/api/integrations/status"), api("/api/db/stats")]);
  clear(wrap);
  if (!res.ok) {
    wrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load integration status." }));
    return wrap;
  }
  const d = res.data.data;
  const dbTables = dbRes.ok ? dbRes.data.tables || {} : {};

  // Live LLM Ping widget
  const pingOut = el("div", { class: "text-sm" });
  const pingBtn = el("button", { type: "button", class: "btn btn-primary btn-sm", style: "width:fit-content", text: "Run live LLM ping test" });
  pingBtn.addEventListener("click", async () => {
    pingBtn.disabled = true;
    clear(pingOut);
    pingOut.textContent = "Testing live OpenLLM endpoint…";
    const r = await api("/api/integrations/test-llm", { method: "POST" });
    pingBtn.disabled = false;
    clear(pingOut);
    if (r.ok && r.data.ok) {
      pingOut.appendChild(el("div", { class: "callout callout-ok", style: "margin:0", text: `Connected to ${r.data.host || "endpoint"} (${r.data.model}) in ${r.data.latencyMs} ms.` }));
      toast(`LLM ping succeeded (${r.data.latencyMs} ms).`, "ok");
    } else {
      pingOut.appendChild(el("div", { class: "callout callout-danger", style: "margin:0", text: r.data.message || "LLM ping failed." }));
    }
  });

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {},
        el("h1", { class: "page-title", text: "Integrations & Exports" }),
        el("p", { class: "page-sub", text: "Live connection status for external providers and one-click data exports. API keys are never exposed to the browser." })
      ),
      el("div", { class: "row" },
        el("a", { href: "/api/calendar/export.ics", class: "btn btn-secondary btn-sm", text: "Download Calendar (.ics)" }),
        el("a", { href: "/api/products/export.csv", class: "btn btn-secondary btn-sm", text: "Export CSV" })
      )
    ),
    el("div", { class: "grid-2" },
      intCard(
        "OpenLLM / Groq AI",
        statusPill(d.llm.configured, "Connected", "Not configured", !d.llm.configured),
        "Server-side OpenAI-compatible model adapter for warranty Q&A, insights briefs, checklist tailoring, and optional invoice structuring.",
        [
          `Host: ${d.llm.host || "—"}`,
          `Model: ${d.llm.model || "—"}`,
          `24h Quota used: ${d.llm.dailyUsed} / ${d.llm.dailyQuota}`,
        ],
        el("div", { class: "stack" }, pingBtn, pingOut)
      ),
      intCard(
        "Calendar Sync (.ics) & CSV",
        statusPill(true, "Ready", "Off"),
        "Standard RFC 5545 iCalendar exports with 30d, 7d, and 1d alarms for Apple Calendar, Google Calendar, and Outlook — plus formula-safe CSV for Excel/Sheets.",
        [
          "Skips unknown warranty dates automatically",
          "Neutralizes spreadsheet formula injection (=, +, -, @)",
        ],
        el("div", { class: "row" },
          el("a", { href: "/api/calendar/export.ics", class: "btn btn-secondary btn-sm", text: "All Renewals (.ics)" }),
          el("a", { href: "/api/products/export.csv", class: "btn btn-secondary btn-sm", text: "Products (.csv)" }),
          el("a", { href: "/api/account/export", class: "btn btn-secondary btn-sm", text: "Full JSON" })
        )
      ),
      intCard(
        "Email Delivery (Resend)",
        statusPill(d.email.configured, "Configured", "Not configured", true),
        "Transactional email reminders with Idempotency-Key deduplication and HMAC-SHA256 webhook verification (queued → accepted → delivered / failed).",
        [
          `Sender domain configured: ${d.email.fromConfigured ? "Yes" : "No (set RESEND_FROM_EMAIL)"}`,
          `Webhook secret configured: ${d.email.webhookSecretConfigured ? "Yes" : "No (set RESEND_WEBHOOK_SECRET)"}`,
        ],
        el("button", { type: "button", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: "Manage reminder preferences", onClick: () => app.navigate("/settings") })
      ),
      intCard(
        "Document Scanning & OCR",
        statusPill(d.ocr.imageOcrAvailable, d.ocr.tesseractInstalled ? "Tesseract Ready" : "Apple Vision Active", "PDF Text Only", !d.ocr.imageOcrAvailable),
        "Private quarantine upload, magic-byte & PDF script screening, pure-Java PDF text extraction, plus native Apple Vision OCR (on macOS) / Tesseract (on Linux/Docker) for real JPG/PNG photos and scanned PDFs.",
        [
          `Selectable PDF text extraction: Built-in (Active)`,
          `Apple Vision on-device OCR (macOS): ${d.ocr.visionOcrAvailable ? "Active (JPG, PNG, Scanned PDF)" : "Not available"}`,
          `Tesseract binary (Linux/Docker): ${d.ocr.tesseractInstalled ? "Detected" : "Not installed on host"}`,
        ],
        el("button", { type: "button", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: "Open Scan Invoice", onClick: () => app.navigate("/scan") })
      ),
      intCard(
        "SMS Expiry Alerts (Twilio / MSG91)",
        statusPill(d.sms?.configured, "Live Carrier", "Sandbox Outbox", true),
        "Real typed SMS adapter supporting Twilio REST API & MSG91 (India DLT templates). Captures exact SMS previews into your local outbox until carrier credentials are added.",
        [
          `Provider adapter: ${d.sms?.provider || "twilio"} (Twilio & MSG91 ready)`,
          `Status: ${d.sms?.configured ? "Live credentials configured" : "Set SMS_ENABLED=true + TWILIO_* or MSG91_* in .env"}`,
        ],
        el("button", { type: "button", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: "Test in Reminders Outbox", onClick: () => app.navigate("/reminders") })
      ),
      intCard(
        "WhatsApp Alerts (Meta Cloud API)",
        statusPill(d.whatsapp?.configured, "Live Cloud API", "Sandbox + wa.me", true),
        "Sends product registration & warranty expiry alerts via Meta WhatsApp Cloud API v21.0, plus instant one-click wa.me links inside the Outbox.",
        [
          `Template configured: ${d.whatsapp?.templateConfigured ? "Yes" : "No (optional — set WHATSAPP_TEMPLATE_NAME)"}`,
          `Status: ${d.whatsapp?.configured ? "Live credentials configured" : "Set WHATSAPP_ENABLED=true + WHATSAPP_API_TOKEN + WHATSAPP_PHONE_NUMBER_ID"}`,
        ],
        el("button", { type: "button", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: "Open WhatsApp Outbox", onClick: () => app.navigate("/reminders") })
      ),
      intCard(
        "Database & Cloud Migrations",
        statusPill(true, "SQLite Active", "Error"),
        "Persistent ACID SQLite 3.51 database stored on disk (data/warrantypro.db, WAL + foreign keys + 5 versioned migrations). Equivalent Supabase PostgreSQL + RLS policies are ready for cloud deployment.",
        [
          `Products saved: ${dbTables.products ?? 0} · Warranties: ${dbTables.warranties ?? 0} · Files: ${dbTables.documents ?? 0}`,
          `Tickets: ${dbTables.tickets ?? 0} · Notifications: ${dbTables.notifications ?? 0} · Outbox: ${dbTables.sandbox_outbox ?? 0}`,
          `Supabase SQL + RLS: migrations/supabase/0001..0005`,
        ]
      ),
      intCard(
        "Auth, MFA & Messaging",
        statusPill(d.auth.totpMfa, "TOTP Ready", "Off"),
        "Local PBKDF2-SHA256 + CSRF + HttpOnly sessions + RFC 6238 TOTP MFA. Optional OAuth and messaging channels stay off until credentials and templates are verified.",
        [
          `Google OAuth: ${d.auth.googleOauthEnabled ? "Enabled" : "Disabled (GOOGLE_OAUTH_ENABLED=false)"}`,
          `Push / SMS / WhatsApp: ${[d.channels.pushEnabled && "Push", d.channels.smsEnabled && "SMS", d.channels.whatsappEnabled && "WhatsApp"].filter(Boolean).join(", ") || "Disabled until providers approved"}`,
        ],
        el("button", { type: "button", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: "Security & MFA Settings", onClick: () => app.navigate("/settings") })
      )
    )
  );
  return wrap;
}
