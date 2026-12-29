# WarrantyPro — Handover Report & Verification Matrix

**Project directory:** `/Users/rithvikjaiswal/.gemini/antigravity/scratch/warrantypro`  
**Stack note:** Because this environment has **Java 27 (`oracleJdk-27.jdk`), SQLite 3.51.0, and Google Chrome 159** installed (and no Node.js, npm, Python 3, Docker, Postgres, or Tesseract binaries), the runnable application is implemented cleanly in **Java 27 + SQLite 3.51.0 + vanilla ES modules (zero `innerHTML`, zero inline handlers, strict CSP)** so it compiles, runs, and passes real tests right here. Equivalent **Supabase / PostgreSQL + RLS + Storage SQL migrations** are included in `migrations/supabase/` ready for cloud deployment.

## Test Results Actually Executed

- **Build (`./scripts/build.sh`)**: **PASS** (Java 27 `javac -Xlint:deprecation`, zero errors, zero warnings)
- **Automated Test Suite (`./scripts/test.sh`)**: **78 passed, 0 failed** covering:
  - Calendar date math (`31 Jan 2026 + 1 mo = 28 Feb 2026`, leap years, IST/EDT midnight rollover, explicit precedence, unknown terms, boundaries `31/30/1/0/-1`, future start)
  - Crypto & security (PBKDF2-SHA256, RFC 6238 TOTP MFA, AES-256-GCM secret encryption, PII/key redaction, safe URL checks, hex-encoded SQL injection immunity)
  - Auth, isolation, sharing & revocation (empty new account, logout revocation, unrelated user blocked on read/edit/download, product share does NOT leak invoice, explicit doc grant, immediate revoke, single-use recipient-bound household invite)
  - Real scanning pipeline (empty rejected, fake-PDF/HTML rejected, PDF `/JavaScript` rejected, image OCR honestly reports `ocr_unavailable`, real Sony PDF parsed, multi-item bill parsed into 2 items, missing warranty marked `unknown`, prompt-injection text ignored, draft edits persist, commit idempotency prevents duplicates)
  - Reminder worker & webhooks (scheduler run twice → strictly 1 in-app notification, unconfigured email records `failed`, end-date edit cancels queued jobs, invalid webhook sig rejected `401`, valid signed webhook moves `accepted → delivered`, replay deduplicated)
  - OpenLLM adapter (missing keys returns `ai_unavailable` + honest screen-damage database lookup; loopback OpenAI-compatible HTTP stub parsed + unauthorized citation IDs stripped)
  - Support, Ops & Stage 3 sandbox (service record cost, claim draft vs `filed_externally`, ticket persists linked product, Ops denied without MFA & allowed with TOTP MFA, booking stays `pending_partner`, double booking prevented `409`, extension inactive until paid+issued, account deletion requires password)
- **Secret & Safety Scan (`./scripts/test.sh`)**: **PASS** (zero hardcoded secrets, zero `innerHTML`, zero browser Anthropic calls)
- **Live Server HTTP Smoke Checks**: **PASS** (`/api/health` 200, `/robots.txt` disallows private routes, strict CSP + `X-Robots-Tag: noindex, nofollow` on `/app`, unauthenticated `/api/dashboard` 401, missing CSRF header 403, demo login/dashboard consistent counts + auto-generated 7-day notification, logout revokes session → 401)
- **Headless Chrome CDP Layout & Screenshots (`CdpVerify.java`)**: **0 failures** (`scrollWidth === innerWidth` verified at **1440px**, **768px**, **390px**, **360px** on public landing, desktop light/dark dashboard, mobile dashboard, mobile products, and scan page).
  - Screenshots saved in `screenshots/`: `landing-1440x900.png`, `landing-768x1024.png`, `landing-390x844.png`, `landing-360x780.png`, `login-1440x900.png`, `help-390x844.png`, `dashboard-desktop-light.png`, `dashboard-desktop-dark.png`, `dashboard-mobile-390.png`, `products-mobile-360.png`, `scan-desktop-1440.png`.

## Feature Readiness Matrix

| Capability | Status | Exact Verification / Missing External Dependency |
|---|---|---|
| Public site, labelled preview, 3-step guide, privacy, terms, FAQ, robots, sitemap, favicon, OG SVG | **Verified** | Live server + Chrome CDP screenshots at 360/390/768/1440px. Legal copy flagged for India counsel review. |
| Auth (signup empty, login, logout revoke, verify-email, reset-password, session renewal, CSRF, rate limit) | **Verified** | Tested in `TestSuite` + live curl. Live email link dispatch requires `RESEND_API_KEY`. |
| Google OAuth sign-in | **Blocked** | Needs `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, and registered redirect URI. Hidden when disabled. |
| Private product vault, manual entry, duplicate warning, archive/delete, URL filters, stacked mobile cards | **Verified** | Tested end-to-end in `TestSuite` + live server + Chrome CDP screenshots. |
| Single `DateService` (clamped months, IST timezone, explicit precedence, unknown terms) | **Verified** | All boundary & timezone tests passed in `TestSuite`; live dashboard counts match. |
| Private documents (quarantine, magic-byte & JS PDF checks, download/view/delete) | **Verified** | Tested in `TestSuite` with local private storage backend. |
| Selectable PDF text extraction + multi-item parser + evidence + editable draft + atomic idempotent commit | **Verified** | Verified on real synthetic PDFs & multi-item/prompt-injection PDFs in `TestSuite`. |
| Image / scanned-PDF OCR (Tesseract) | **Blocked** | `tesseract` and `pdftoppm` binaries are not installed in this environment. Server reports `ocr_unavailable` honestly and preserves the file for manual entry. |
| Household sharing (recipient-bound single-use invites, explicit per-product & per-document grants, immediate revoke) | **Verified** | Tested in `TestSuite`. |
| In-app expiry reminders + durable queue + dedup + reconciliation on edit/opt-out | **Verified** | Tested in `TestSuite` and live background worker. |
| Live Email delivery (Resend) + live webhook callback | **Implemented, unverified** | Adapter + `Idempotency-Key` + HMAC signature verifier verified against unit/replay tests. Needs real `RESEND_API_KEY`, verified sender domain (`RESEND_FROM_EMAIL`), and `RESEND_WEBHOOK_SECRET` in staging. |
| Push / SMS / WhatsApp notifications | **Blocked** | Disabled by default. Requires provider accounts, user permissions, and approved WhatsApp templates. |
| OpenLLM adapter (server-side, redaction, quotas, prompt-injection hardening, citation allow-list, honest fallback) | **Implemented, unverified** | Missing-key fallback + loopback OpenAI-compatible HTTP stub verified. Needs operator-supplied `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL`, and `AI_ENABLED=true` for a real hosted staging call. |
| Service history + cost tracking + Claim preparation checklist & `.txt` summary | **Verified** | Tested in `TestSuite`. |
| Support tickets (linked product, thread, reply, resolve, reopen) | **Verified** | Tested in `TestSuite`. |
| MFA (RFC 6238 TOTP) + restricted aggregate Ops console | **Verified** | Verified non-operator 403, no-MFA 403, TOTP-verified 200. |
| Data export (JSON) + account deletion with password reauthentication | **Verified** | Tested in `TestSuite`. |
| Supabase PostgreSQL migrations + RLS + private Storage policies | **Implemented, unverified** | Written in `migrations/supabase/`. Needs a live Supabase/Postgres staging project to execute and run cross-JWT RLS tests. |
| Stage 3 Partner service-centre booking & warranty extensions | **Blocked (sandbox verified)** | Gated OFF from navigation (`PARTNERS_ENABLED=false`). Sandbox state machine & double-booking index tested. Needs real authorised partner APIs, payment provider, and policy issuance references. |
| Community reviews | **Blocked (gated OFF)** | Disabled (`COMMUNITY_ENABLED=false`) until moderation, reporting, and spam controls are operational. |
| Real domain, HTTPS, error-monitoring DSN, automated backup/restore drill | **Blocked** | Requires deployment host, TLS cert, `ERROR_MONITORING_DSN`, and scheduled snapshot job. |
| 200% zoom & screen-reader manual audit | **Implemented, unverified** | Semantic HTML, ARIA labels, focus outlines, 44px targets, and skip link implemented; manual VoiceOver/NVDA walkthrough recommended before public release. |
