# WarrantyPro Deployment Guide & Production Checklist

> **Do NOT release publicly without explicit owner sign-off.** Separate `development`, `staging`, and `production` environments completely (separate databases, storage buckets, webhook secrets, API keys, and domains).

## 1. Local / Self-Hosted Runtime (Verified Locally)

Requirements:
- JDK 27 (or compatible Java 21+ with `com.sun.net.httpserver` & `java.net.http`)
- SQLite 3.51+ (`/usr/bin/sqlite3` or on `PATH`)
- Optional for image/scanned-PDF OCR: `tesseract` and `pdftoppm` (`poppler-utils`)

```bash
cd /Users/rithvikjaiswal/.gemini/antigravity/scratch/warrantypro
cp .env.example .env          # fill only non-committed local values
./scripts/test.sh             # compile, run 78 tests, secret scan
./scripts/run.sh migrate      # apply versioned SQLite migrations
./scripts/run.sh seed-demo    # optional synthetic local demo account only (blocked in production)
./scripts/run.sh serve        # start server + background reminder worker on http://127.0.0.1:8080
```

## 2. Production Hosting & Separation

| Layer | Staging | Production |
|---|---|---|
| Domain / HTTPS | `staging.warrantypro.<domain>` (TLS via host/Cloudflare) | `warrantypro.<domain>` (HSTS, `COOKIE_SECURE=true`) |
| Database | Separate Supabase project / SQLite volume | Separate Supabase Postgres with PITR backups |
| Storage | Private `warranty-quarantine` + `warranty-private` | Separate private buckets (public access OFF) |
| Email (Resend) | Sandbox domain / test recipients | Verified DNS domain (SPF, DKIM, DMARC) |
| OpenLLM | Staging endpoint + low quota + synthetic bills | Operator-controlled endpoint + secret manager key |
| Ops Allowlist | Founder test email + TOTP MFA | Explicit founder emails + mandatory TOTP MFA |

## 3. Supabase / PostgreSQL Migration & Storage Policies

SQL migrations ready for Postgres are in `migrations/supabase/`:
1. `0001_initial_schema.sql` — UUID tables, DATE calendar columns, foreign keys, constraints, indexes.
2. `0002_rls_and_storage.sql` — Row-Level Security (owner/grant scoped; no general founder invoice browser) + private storage bucket policies (`warranty-quarantine`, `warranty-private`).
3. `0003_partner_gates.sql` — Stage 3 partner tables with double-booking partial unique index.

Apply to a **clean staging database** first and verify RLS isolation with two unrelated test JWTs before running in production.

## 4. Worker & OCR Binary Setup (Docker Recipe)

For scanned image/PDF OCR in production, run the worker on a container runtime with `tesseract-ocr` and `poppler-utils` installed:

```dockerfile
FROM eclipse-temurin:25-jdk-jammy
RUN apt-get update && apt-get install -y --no-install-recommends sqlite3 tesseract-ocr poppler-utils && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY . .
RUN javac -d build src/warrantypro/*.java
ENV OCR_TESSERACT_PATH=/usr/bin/tesseract OCR_PDFTOPPM_PATH=/usr/bin/pdftoppm
CMD ["java", "-cp", "build", "warrantypro.Main", "serve"]
```

Schedule `java -cp build warrantypro.Main worker` via cron/platform scheduler if running stateless web instances separately (e.g., every 5–15 minutes). The database `dedup_key` ensures safe concurrent/repeated runs.

## 5. OpenLLM Configuration

Set via deployment secret manager only (never in HTML, JS bundles, logs, or git):

```dotenv
LLM_PROVIDER=openllm
LLM_BASE_URL=https://<operator-endpoint>/v1
LLM_API_KEY=<secret-manager-only>
LLM_MODEL=<verified-model-id>
LLM_TIMEOUT_MS=20000
AI_ENABLED=true
AI_DAILY_QUOTA_PER_USER=30
AI_MAX_INPUT_CHARS=16000
AI_EST_COST_PER_1K_INPUT_USD=<actual-rate>
AI_EST_COST_PER_1K_OUTPUT_USD=<actual-rate>
```

Before enabling `AI_ENABLED=true`:
1. Confirm your OpenLLM endpoint exposes OpenAI-compatible `POST {LLM_BASE_URL}/chat/completions` with Bearer auth.
2. Confirm model ID, context length, and JSON-only output adherence.
3. Run one real staging test with a **synthetic** invoice and one warranty chat query; verify missing-key/timeout fallback returns `AI unavailable` + database lookup.
4. Note: This adapter does **not** assume vision/OCR support — Tesseract handles image OCR separately.

## 6. Domain, HTTPS, Sender Verification & Auth Redirects

- **HTTPS**: Terminate TLS at reverse proxy/load balancer; set `TRUST_PROXY_HEADERS=true`, `COOKIE_SECURE=true`, `APP_BASE_URL=https://<your-domain>`.
- **Resend email**: Verify domain DNS (`TXT` SPF, `CNAME`/`TXT` DKIM, `TXT` DMARC). Set `RESEND_API_KEY`, `RESEND_FROM_EMAIL`, `EMAIL_ENABLED=true`, and configure webhook endpoint `POST https://<your-domain>/api/webhooks/resend` with `RESEND_WEBHOOK_SECRET`.
- **Auth redirects**: Allow only exact origin callback URLs in `AUTH_REDIRECT_URL` (and Google OAuth console if `GOOGLE_OAUTH_ENABLED=true`).
- **Support contact**: Set `SUPPORT_CONTACT_EMAIL` so `/contact` displays a real address.

## 7. Security, Monitoring, Backups & Rollback

- **Secrets**: Generate `AUTH_SECRET` with `openssl rand -base64 36`. Rotate if exposed.
- **Error monitoring & logs**: Forward stderr to your monitoring provider; `SecurityUtil.redactPii()` strips emails, phones, serial numbers, and API/Bearer keys before logging.
- **Job failure alerts**: Alert when `delivery_attempts.state = 'failed'` or `scheduled_jobs.status = 'failed'` exceeds threshold.
- **Backups & restore drill**: Snapshot DB daily + version private storage bucket. Run a quarterly restore into an isolated test DB and verify row counts + sample document download.
- **Rollback plan**: Keep the prior build artifact tagged. Schema migrations are additive (`CREATE TABLE IF NOT EXISTS` / new nullable columns). On bad release: redeploy prior artifact, keep `AI_ENABLED=false` / `EMAIL_ENABLED=false` if provider issue, verify `/api/health` and login smoke test.

## 8. Smoke Tests After Every Deploy

1. `GET /api/health` returns `200 {"ok":true}`.
2. `GET /robots.txt` disallows `/app`, `/products`, `/scan`, `/api/`, `/ops`.
3. `GET /app` returns `X-Robots-Tag: noindex, nofollow` and strict `Content-Security-Policy`.
4. `GET /api/dashboard` unauthenticated returns `401`.
5. Sign up fresh test account → confirm vault is empty → add product → upload synthetic PDF → reload → logout → confirm `401`.
6. Confirm unrelated second account receives `404`/`403` for the first account's product and document.
7. Run worker twice → confirm strictly 1 notification per channel/threshold.

## 9. India-Specific Pre-Launch Legal & Compliance Review

Have qualified legal counsel review before public launch:
- **DPDP Act 2023 (India)**: Privacy notice language, explicit consent wording for email reminders & AI processing, grievance officer contact details, breach notification workflow, and data retention/erasure timelines.
- **Consumer Protection Act 2019**: Warranty tracking disclaimers ("informational only; does not guarantee claim approval"), distinction between draft claim checklist and manufacturer filing.
- **Partner Terms (before enabling Stage 3)**: Service-centre listing verification SLA, booking cancellation/liability, extended warranty insurer/provider authorisation, GST invoicing, and refund policy.
- **Community Moderation (before enabling `COMMUNITY_ENABLED`)**: IT Rules intermediary obligations, reporting/takedown SLA, spam controls, and PII scrubbing.
