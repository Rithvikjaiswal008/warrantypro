# WarrantyPro — 90-Second Founder Demo Script

Use the isolated local demo account (`demo@warrantypro.local` / `DemoVault!2026`, seeded only when `APP_ENV=development` via `./scripts/run.sh seed-demo`).

| Time | Screen | What to say & show |
|---|---|---|
| 0:00–0:15 | Public Landing `/` (desktop & phone) | "WarrantyPro answers three questions quickly on a phone: when does my warranty end, where is the invoice, and what should I take to the service centre." Click **Samsung** and **Sony** inside the labelled **Sample Preview** card. |
| 0:15–0:30 | Sign in → Home `/app` | Sign in to the demo account. Point to the **Needs attention** card: *"LG OLED TV 55" · Expires 5 Jan 2027 · 7 days left."* Every counter (`Active: 1`, `Expiring soon: 1`, `Missing invoice: 4`, `Recorded repairs: ₹0`) comes from the same `DateService` and opens its exact filtered list. |
| 0:30–0:45 | Add product / Scan `/scan` | Show the **Add** sheet (mobile bottom bar) or **+ Add product**. Open **Scan invoice**: upload a real selectable PDF receipt. Explain it validates file signatures, extracts real text with page evidence, flags missing warranty terms as **Needs review** (never guesses 12 months), and keeps manual entry available throughout. |
| 0:45–1:05 | Product Detail `/products/:id` | Open the LG TV. Show **Overview** (date source label + multiple coverage periods), **Documents** (private download), **Service** (repair history & cost), **Prepare claim** (draft checklist + downloadable `.txt` summary, never falsely filed), **Ask about this product** (honest `AI unavailable` + database lookup when OpenLLM isn't configured), and **Sharing** (explicit per-file access — never leaks the full invoice implicitly). |
| 1:05–1:20 | Reminders `/reminders` & Settings `/settings` | Show the bell badge (`1`) created automatically by the background worker for the 7-day threshold (and notice zero alert for Sony's unknown terms). Show `Asia/Kolkata` timezone, configurable `30/14/7/1` thresholds, MFA setup, JSON export, and password-reauthenticated account deletion. |
| 1:20–1:30 | Close (Honest Stage Status) | Mention Stage 3 partner bookings, extensions, and community reviews remain intentionally gated off until real verified partners and moderation are operational. |
