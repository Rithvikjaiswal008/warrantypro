# WarrantyPro

Household warranty vault, invoice OCR scanner, expiry reminder engine, and claim-preparation workspace built for India (`en-IN`, INR, `Asia/Kolkata` default, configurable timezone).

> **Find your invoice before you need a repair.** Keep receipts together, check warranty dates and get a reminder before coverage ends.

## Key Features

- **Private product vault**: Authenticated server persistence with empty new accounts, manual entry, duplicate detection, archive/restore, URL-persisted filters, search, stacked mobile cards, and desktop tables.
- **Single deterministic `DateService`**: Clamped calendar-month math (`31 Jan 2026 + 1 month → 28 Feb 2026`), leap years, local timezone rollover, explicit end-date precedence, unknown terms (never assumed 12 months), and consistent status labels across UI, notifications, and AI (`Active`, `Expiring soon`, `Expires today`, `Expired`, `Future start`, `Unknown`).
- **Real invoice scanning & AI Autofill**:
  - Camera capture, browse, and drag-and-drop for JPG, PNG, and PDF (up to 20 MB) with server-side validation and private storage.
  - Selectable PDF text extraction, layout-grouped **Apple Vision OCR** on macOS (`scripts/macos_vision_ocr.js`) or Tesseract fallback, multi-item invoice parsing, evidence snippets, and manual paste/entry fallback.
  - Optional server-side OpenLLM structured extraction and editable draft confirmation with atomic, idempotent commits.
- **Server-side OpenLLM warranty assistant**: OpenAI-compatible adapter (`LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL`), deterministic DB queries for counts/dates, redaction, prompt-injection hardening, citation allow-listing, quotas, and an honest fallback when AI is unavailable.
- **Expiry reminders & notification outbox**: Durable SQLite job queue, deduplication across retries, reconciliation on edit/renewal/opt-out, signed webhook replay protection, in-app notification inbox, plus Resend Email, Twilio/MSG91 SMS, and Meta WhatsApp adapters (sandbox outbox when live credentials are not configured).
- **Service history, claims & support**: Repair logs with cost tracking, brand-specific service centre directory tab, interactive claim checklists (with downloadable summary & `.ics` calendar export), CSV export, and product-linked support tickets.
- **Household sharing & security**: Recipient-bound single-use invitations, explicit per-product and per-document access grants with immediate revocation, CSRF protection, PBKDF2-SHA256 passwords, strict CSP, `X-Robots-Tag: noindex`, RFC 6238 **TOTP MFA** for the aggregate Operations Console, data export, and reauthenticated account deletion.
- **Public site & responsive UI**: Light/dark themes, keyboard Command Palette (`Cmd+K`), accessible bottom navigation on mobile (`360px`–`390px`), sidebar navigation on desktop (`768px`–`1440px`), SVG favicon/OG preview, `robots.txt`, and sitemap.

## Architecture

- **Backend**: Java 27 (`src/warrantypro/`), built-in HTTP server, SQLite 3 (`data/warrantypro.db`)
- **Frontend**: Vanilla ES modules (`public/`), zero `innerHTML` interpolation, zero inline event handlers, strict CSP
- **Database migrations**:
  - `migrations/sqlite/` — local runnable SQLite schema (`0001`–`0005`)
  - `migrations/supabase/` — matching PostgreSQL + Row-Level Security (RLS) + private Storage policies for cloud deployment
- **OCR**: Selectable PDF extraction + `scripts/macos_vision_ocr.js` (macOS Apple Vision) / optional Tesseract CLI

## Quick Start

1. **Copy the environment template** (keep real keys only in `.env`, which is gitignored):

   ```bash
   cp .env.example .env
   ```

2. **Build and run tests**:

   ```bash
   ./scripts/build.sh
   ./scripts/test.sh
   ```

3. **Seed local demo data** (development only — refused in production):

   ```bash
   ./scripts/run.sh seed-demo
   ```

4. **Start the server**:

   ```bash
   ./scripts/run.sh serve
   ```

   Open `http://127.0.0.1:8080`.

5. **Optional — configure notification channels** (writes only to local `.env`):

   ```bash
   ./scripts/configure-channels.sh
   ```

## Environment Variables

See [.env.example](.env.example) for the full template. Never commit `.env` or live credentials:

- `LLM_PROVIDER`, `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL`, `LLM_TIMEOUT_MS`, `AI_ENABLED`
- `RESEND_API_KEY`, `RESEND_FROM_EMAIL`, `RESEND_WEBHOOK_SECRET`
- `TWILIO_ACCOUNT_SID`, `TWILIO_AUTH_TOKEN`, `TWILIO_FROM_NUMBER` / MSG91 settings
- `WHATSAPP_API_TOKEN`, `WHATSAPP_PHONE_NUMBER_ID`

Manual entry, document retrieval, search, reminders, and local exports work independently of AI and external messaging providers.

## Screenshots

| Landing (1440px) | Dashboard (Light) | Dashboard (Dark) |
|---|---|---|
| ![Landing](screenshots/landing-1440x900.png) | ![Dashboard Light](screenshots/dashboard-desktop-light.png) | ![Dashboard Dark](screenshots/dashboard-desktop-dark.png) |

| AI Autofill | Brand Centres | Reminders & Outbox |
|---|---|---|
| ![AI Autofill](screenshots/v4-ai-autofill-form.png) | ![Brand Centres](screenshots/v6-brand-centers-tab.png) | ![Reminders Outbox](screenshots/v6-whatsapp-outbox.png) |

| Mobile Dashboard (390px) | Command Palette | Integrations Hub |
|---|---|---|
| ![Mobile Dashboard](screenshots/dashboard-mobile-390.png) | ![Command Palette](screenshots/v3-command-palette.png) | ![Integrations Hub](screenshots/v3-integrations-hub.png) |

## Docs

- [INVENTORY.md](INVENTORY.md) — Mapping from prototype views to routes/features
- [DEPLOYMENT.md](DEPLOYMENT.md) — Staging/production deployment checklist
- [DEMO_SCRIPT.md](DEMO_SCRIPT.md) — 90-second founder demo walkthrough
- [HANDOVER.md](HANDOVER.md) — Verification matrix & external dependency notes

## Security & Secrets

- `.env`, `build/`, `data/`, and SQLite `*.db*` files are excluded via `.gitignore`.
- Partner bookings, extensions, and community reviews remain sandboxed/gated off until live partner APIs, payment verification, and moderation are operational.
- Review India-specific privacy, consumer, and partner terms with qualified counsel before public launch.
