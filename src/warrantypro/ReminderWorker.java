package warrantypro;

import java.time.*;
import java.util.*;

/**
 * Durable DB job queue scheduler & runner for warranty expiry reminders
 * across In-App, Email (Resend), SMS (Twilio/MSG91), and WhatsApp (Meta Cloud API).
 * Guarantees:
 * - Evaluated in the user's local timezone (Asia/Kolkata by default).
 * - Unknown dates NEVER schedule expiry notifications.
 * - Unique delivery key per (recipient, warranty_id, revision, threshold, channel).
 * - Eligibility rechecked immediately before delivery.
 * - Never fakes live delivery when provider keys are missing — captures honest sandbox previews in `sandbox_outbox`.
 */
public final class ReminderWorker {
    private final SqliteDb db;
    private final EmailAdapter email;
    private final SmsAdapter sms;
    private final WhatsAppAdapter whatsapp;
    private final AppConfig config;

    public ReminderWorker(SqliteDb db, EmailAdapter email, SmsAdapter sms, WhatsAppAdapter whatsapp, AppConfig config) {
        this.db = db;
        this.email = email;
        this.sms = sms;
        this.whatsapp = whatsapp;
        this.config = config;
    }

    public ReminderWorker(SqliteDb db, EmailAdapter email, SmsAdapter sms, AppConfig config) {
        this(db, email, sms, new WhatsAppAdapter(config), config);
    }

    public ReminderWorker(SqliteDb db, EmailAdapter email, AppConfig config) {
        this(db, email, new SmsAdapter(config), new WhatsAppAdapter(config), config);
    }

    public Map<String, Object> runOnce() {
        return runOnceAt(Instant.now());
    }

    public Map<String, Object> runOnceAt(Instant nowInstant) {
        int enqueued = scheduleDueReminders(nowInstant);
        Map<String, Object> processed = processQueuedJobs(nowInstant);
        return Json.map(
                "ranAt", nowInstant.toString(),
                "enqueued", enqueued,
                "processed", processed.get("processed"),
                "delivered", processed.get("delivered"),
                "accepted", processed.get("accepted"),
                "failed", processed.get("failed"),
                "cancelled", processed.get("cancelled")
        );
    }

    public int scheduleDueReminders(Instant nowInstant) {
        List<Map<String, Object>> warranties = db.query(
                "SELECT w.id AS warranty_id, w.product_id, w.owner_id, w.term_mode, w.start_date, "
                        + "w.duration_months, w.explicit_end_date, w.effective_end_date, w.date_source, w.revision, "
                        + "p.name AS product_name, p.brand, p.archived_at, p.deleted_at, "
                        + "pr.email, pr.email_verified_at, pr.timezone, pr.deleted_at AS user_deleted, "
                        + "rp.in_app_enabled, rp.email_enabled, rp.sms_enabled, rp.whatsapp_enabled, rp.threshold_30, rp.threshold_14, rp.threshold_7, rp.threshold_1 "
                        + "FROM warranties w "
                        + "JOIN products p ON p.id = w.product_id "
                        + "JOIN profiles pr ON pr.id = w.owner_id "
                        + "LEFT JOIN reminder_preferences rp ON rp.user_id = w.owner_id "
                        + "WHERE p.deleted_at IS NULL AND p.archived_at IS NULL AND pr.deleted_at IS NULL "
                        + "AND w.effective_end_date IS NOT NULL;"
        );

        int enqueued = 0;
        String nowIso = nowInstant.toString();

        for (Map<String, Object> w : warranties) {
            String tz = DateService.validZoneOrDefault(Json.strOrEmpty(w, "timezone"));
            LocalDate today = DateService.localTodayAt(nowInstant, tz);
            DateService.WarrantyEvaluation eval = DateService.evaluate(
                    Json.strOrEmpty(w, "term_mode"),
                    Json.strVal(w, "start_date"),
                    Json.intVal(w, "duration_months"),
                    Json.strVal(w, "explicit_end_date"),
                    Json.strVal(w, "date_source"),
                    today
            );
            if (eval.daysRemaining() == null || "unknown".equals(eval.status()) || "future".equals(eval.status())) {
                continue;
            }
            long daysLeft = eval.daysRemaining();
            if (daysLeft < 0 || daysLeft > 30) continue;

            Integer matchedThreshold = matchThreshold(daysLeft, w);
            if (matchedThreshold == null) continue;

            String ownerId = String.valueOf(w.get("owner_id"));
            String warrantyId = String.valueOf(w.get("warranty_id"));
            String productId = String.valueOf(w.get("product_id"));
            long revision = Json.longVal(w, "revision") == null ? 1L : Json.longVal(w, "revision");
            boolean inAppEnabled = w.get("in_app_enabled") == null || Json.boolVal(w, "in_app_enabled", true);
            boolean emailEnabled = Json.boolVal(w, "email_enabled", false) && w.get("email_verified_at") != null;
            boolean smsEnabled = Json.boolVal(w, "sms_enabled", false);
            boolean waEnabled = Json.boolVal(w, "whatsapp_enabled", false);

            List<String> channels = new ArrayList<>();
            if (inAppEnabled) channels.add("in_app");
            if (emailEnabled) channels.add("email");
            if (smsEnabled) channels.add("sms");
            if (waEnabled) channels.add("whatsapp");

            for (String channel : channels) {
                String deliveryKey = ownerId + ":" + warrantyId + ":v" + revision + ":t" + matchedThreshold + ":" + channel;
                String payload = Json.stringify(Json.map(
                        "deliveryKey", deliveryKey,
                        "recipientUserId", ownerId,
                        "productId", productId,
                        "warrantyId", warrantyId,
                        "warrantyRevision", revision,
                        "thresholdDays", matchedThreshold,
                        "channel", channel
                ));
                try {
                    db.exec("INSERT INTO scheduled_jobs (id, job_type, dedup_key, owner_id, payload_json, run_after, status, attempts, max_attempts, created_at, updated_at) VALUES ("
                            + SqliteDb.sqlText(SecurityUtil.uuid()) + ", 'reminder_delivery', "
                            + SqliteDb.sqlText(deliveryKey) + ", " + SqliteDb.sqlText(ownerId) + ", "
                            + SqliteDb.sqlText(payload) + ", " + SqliteDb.sqlText(nowIso) + ", 'queued', 0, 3, "
                            + SqliteDb.sqlText(nowIso) + ", " + SqliteDb.sqlText(nowIso) + ");");
                    enqueued++;
                } catch (SqliteDb.DbException e) {
                    if (!e.isUniqueConstraint()) throw e;
                }
            }
        }
        return enqueued;
    }

    private Integer matchThreshold(long daysLeft, Map<String, Object> w) {
        if (daysLeft <= 1 && isThresholdEnabled(w, 1)) return 1;
        if (daysLeft <= 7 && isThresholdEnabled(w, 7)) return 7;
        if (daysLeft <= 14 && isThresholdEnabled(w, 14)) return 14;
        if (daysLeft <= 30 && isThresholdEnabled(w, 30)) return 30;
        return null;
    }

    private boolean isThresholdEnabled(Map<String, Object> w, int t) {
        String col = "threshold_" + t;
        return w.get(col) == null || Json.boolVal(w, col, true);
    }

    public Map<String, Object> processQueuedJobs(Instant nowInstant) {
        String nowIso = nowInstant.toString();
        List<Map<String, Object>> due = db.query(
                "SELECT * FROM scheduled_jobs WHERE job_type = 'reminder_delivery' AND status = 'queued' "
                        + "AND run_after <= " + SqliteDb.sqlText(nowIso) + " ORDER BY run_after ASC LIMIT 50;"
        );

        int processed = 0, delivered = 0, accepted = 0, failed = 0, cancelled = 0;

        for (Map<String, Object> job : due) {
            processed++;
            String jobId = String.valueOf(job.get("id"));
            long attempts = (Json.longVal(job, "attempts") == null ? 0L : Json.longVal(job, "attempts")) + 1L;
            long maxAttempts = Json.longVal(job, "max_attempts") == null ? 3L : Json.longVal(job, "max_attempts");
            db.exec("UPDATE scheduled_jobs SET status='processing', attempts=" + SqliteDb.sqlInt(attempts)
                    + ", locked_at=" + SqliteDb.sqlText(nowIso) + ", updated_at=" + SqliteDb.sqlText(nowIso)
                    + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");

            Map<String, Object> payload = Json.parseObject(String.valueOf(job.get("payload_json")));
            String deliveryKey = String.valueOf(payload.get("deliveryKey"));
            String recipientId = String.valueOf(payload.get("recipientUserId"));
            String productId = String.valueOf(payload.get("productId"));
            String warrantyId = String.valueOf(payload.get("warrantyId"));
            long revision = Json.longVal(payload, "warrantyRevision") == null ? 1L : Json.longVal(payload, "warrantyRevision");
            int threshold = Json.intVal(payload, "thresholdDays") == null ? 30 : Json.intVal(payload, "thresholdDays");
            String channel = String.valueOf(payload.get("channel"));

            Map<String, Object> live = db.queryOne(
                    "SELECT w.revision, w.term_mode, w.start_date, w.duration_months, w.explicit_end_date, w.effective_end_date, w.date_source, "
                            + "p.name AS product_name, p.brand, p.archived_at, p.deleted_at, "
                            + "pr.email, pr.phone, pr.email_verified_at, pr.timezone, pr.deleted_at AS user_deleted, "
                            + "rp.in_app_enabled, rp.email_enabled, rp.sms_enabled, rp.whatsapp_enabled, rp.threshold_30, rp.threshold_14, rp.threshold_7, rp.threshold_1 "
                            + "FROM warranties w JOIN products p ON p.id = w.product_id JOIN profiles pr ON pr.id = w.owner_id "
                            + "LEFT JOIN reminder_preferences rp ON rp.user_id = w.owner_id "
                            + "WHERE w.id = " + SqliteDb.sqlText(warrantyId) + " AND p.id = " + SqliteDb.sqlText(productId) + ";"
            );

            boolean channelOk = switch (channel) {
                case "in_app" -> live != null && (live.get("in_app_enabled") == null || Json.boolVal(live, "in_app_enabled", true));
                case "email" -> live != null && Json.boolVal(live, "email_enabled", false) && live.get("email_verified_at") != null;
                case "sms" -> live != null && Json.boolVal(live, "sms_enabled", false);
                case "whatsapp" -> live != null && Json.boolVal(live, "whatsapp_enabled", false);
                default -> false;
            };
            boolean stillEligible = live != null
                    && live.get("deleted_at") == null
                    && live.get("archived_at") == null
                    && live.get("user_deleted") == null
                    && (Json.longVal(live, "revision") != null && Json.longVal(live, "revision") == revision)
                    && live.get("effective_end_date") != null
                    && isThresholdEnabled(live, threshold)
                    && channelOk;

            if (!stillEligible) {
                db.exec("UPDATE scheduled_jobs SET status='cancelled', last_error='Ineligible at delivery time (edited, archived, deleted, or opted out)', updated_at="
                        + SqliteDb.sqlText(DateService.nowIso()) + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                recordDeliveryAttempt(deliveryKey, recipientId, productId, warrantyId, revision, threshold, channel, "cancelled", null, null);
                cancelled++;
                continue;
            }

            String tz = DateService.validZoneOrDefault(Json.strOrEmpty(live, "timezone"));
            LocalDate today = DateService.localTodayAt(nowInstant, tz);
            DateService.WarrantyEvaluation eval = DateService.evaluate(
                    Json.strOrEmpty(live, "term_mode"),
                    Json.strVal(live, "start_date"),
                    Json.intVal(live, "duration_months"),
                    Json.strVal(live, "explicit_end_date"),
                    Json.strVal(live, "date_source"),
                    today
            );
            String productName = String.valueOf(live.get("product_name"));
            String title = eval.daysRemaining() != null && eval.daysRemaining() == 0
                    ? productName + " warranty expires today"
                    : productName + " warranty ends in " + eval.daysRemaining() + (eval.daysRemaining() != null && eval.daysRemaining() == 1 ? " day" : " days");
            String body = "Ends " + eval.formattedEnd() + " (" + eval.dateSourceLabel() + "). Open the product to view your invoice or prepare a claim.";

            if ("in_app".equals(channel)) {
                try {
                    db.exec("INSERT INTO notifications (id, user_id, delivery_key, kind, title, body, link_path, created_at) VALUES ("
                            + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(recipientId) + ", "
                            + SqliteDb.sqlText(deliveryKey) + ", 'warranty_expiry', "
                            + SqliteDb.sqlText(title) + ", " + SqliteDb.sqlText(body) + ", "
                            + SqliteDb.sqlText("/products/" + productId) + ", " + SqliteDb.sqlText(nowIso) + ");");
                } catch (SqliteDb.DbException e) {
                    if (!e.isUniqueConstraint()) throw e;
                }
                recordDeliveryAttempt(deliveryKey, recipientId, productId, warrantyId, revision, threshold, channel, "delivered", null, null);
                db.exec("UPDATE scheduled_jobs SET status='completed', completed_at=" + SqliteDb.sqlText(nowIso)
                        + ", updated_at=" + SqliteDb.sqlText(nowIso) + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                delivered++;
            } else if ("email".equals(channel)) {
                String toEmail = String.valueOf(live.get("email"));
                String safeTitle = SecurityUtil.escapeHtml(title);
                String safeBody = SecurityUtil.escapeHtml(body);
                String link = config.appBaseUrl + "/products/" + productId;
                String html = "<h2>" + safeTitle + "</h2><p>" + safeBody + "</p><p><a href=\"" + link + "\">Open in WarrantyPro</a></p>";
                String plain = title + "\n\n" + body + "\n" + link;
                EmailAdapter.SendResult res = email.sendEmail(toEmail, title, html, plain, deliveryKey);
                recordOutbox(recipientId, "email", toEmail, title, plain, "accepted".equals(res.state()) ? "sent_live" : "sandbox_captured", res.providerMessageId());
                recordDeliveryAttempt(deliveryKey, recipientId, productId, warrantyId, revision, threshold, channel, res.state(), res.providerMessageId(), res.error());
                if ("accepted".equals(res.state())) {
                    db.exec("UPDATE scheduled_jobs SET status='completed', completed_at=" + SqliteDb.sqlText(nowIso)
                            + ", updated_at=" + SqliteDb.sqlText(nowIso) + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                    accepted++;
                } else {
                    String nextStatus = attempts >= maxAttempts ? "failed" : "queued";
                    String retryAfter = Instant.now().plus(Duration.ofMinutes(5L * attempts)).toString();
                    db.exec("UPDATE scheduled_jobs SET status=" + SqliteDb.sqlText(nextStatus)
                            + ", run_after=" + SqliteDb.sqlText(retryAfter)
                            + ", last_error=" + SqliteDb.sqlText(res.error())
                            + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                            + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                    failed++;
                }
            } else if ("sms".equals(channel)) {
                String toPhone = Json.strOrEmpty(live, "phone");
                String smsBody = "WarrantyPro: " + title + ". " + eval.formattedEnd() + ". Open " + config.appBaseUrl + "/products/" + productId;
                SmsAdapter.SmsResult sr = sms.sendSms(toPhone, smsBody, deliveryKey);
                recordOutbox(recipientId, "sms", toPhone.isBlank() ? "(no phone saved)" : toPhone, null, smsBody,
                        "accepted".equals(sr.state()) ? "sent_live" : "sandbox_captured", sr.providerMessageId());
                recordDeliveryAttempt(deliveryKey, recipientId, productId, warrantyId, revision, threshold, channel, sr.state(), sr.providerMessageId(), sr.error());
                if ("accepted".equals(sr.state())) {
                    db.exec("UPDATE scheduled_jobs SET status='completed', completed_at=" + SqliteDb.sqlText(nowIso)
                            + ", updated_at=" + SqliteDb.sqlText(nowIso) + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                    accepted++;
                } else {
                    String nextStatus = attempts >= maxAttempts ? "failed" : "queued";
                    db.exec("UPDATE scheduled_jobs SET status=" + SqliteDb.sqlText(nextStatus)
                            + ", last_error=" + SqliteDb.sqlText(sr.error())
                            + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                            + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                    failed++;
                }
            } else if ("whatsapp".equals(channel)) {
                String toPhone = Json.strOrEmpty(live, "phone");
                String waBody = "WarrantyPro Reminder\n" + title + "\nCoverage ends: " + eval.formattedEnd() + "\nView invoice & claim checklist: " + config.appBaseUrl + "/products/" + productId;
                WhatsAppAdapter.WhatsAppResult wr = whatsapp.sendMessage(toPhone, waBody);
                recordOutbox(recipientId, "whatsapp", toPhone.isBlank() ? "(add phone in Settings)" : toPhone, null, waBody,
                        "accepted".equals(wr.state()) ? "sent_live" : "sandbox_captured", wr.providerMessageId());
                recordDeliveryAttempt(deliveryKey, recipientId, productId, warrantyId, revision, threshold, channel, wr.state(), wr.providerMessageId(), wr.error());
                if ("accepted".equals(wr.state())) {
                    db.exec("UPDATE scheduled_jobs SET status='completed', completed_at=" + SqliteDb.sqlText(nowIso)
                            + ", updated_at=" + SqliteDb.sqlText(nowIso) + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                    accepted++;
                } else {
                    String nextStatus = attempts >= maxAttempts ? "failed" : "queued";
                    db.exec("UPDATE scheduled_jobs SET status=" + SqliteDb.sqlText(nextStatus)
                            + ", last_error=" + SqliteDb.sqlText(wr.error())
                            + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                            + " WHERE id=" + SqliteDb.sqlText(jobId) + ";");
                    failed++;
                }
            }
        }
        return Json.map("processed", processed, "delivered", delivered, "accepted", accepted, "failed", failed, "cancelled", cancelled);
    }

    private void recordDeliveryAttempt(String deliveryKey, String recipientId, String productId, String warrantyId,
                                       long revision, int threshold, String channel, String state, String providerMsgId, String error) {
        String now = DateService.nowIso();
        db.exec("INSERT INTO delivery_attempts (id, delivery_key, recipient_user_id, product_id, warranty_id, warranty_revision, threshold_days, channel, state, provider_message_id, idempotency_key, attempt_count, error_message, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(deliveryKey) + ", "
                + SqliteDb.sqlText(recipientId) + ", " + SqliteDb.sqlText(productId) + ", "
                + SqliteDb.sqlText(warrantyId) + ", " + SqliteDb.sqlInt(revision) + ", "
                + SqliteDb.sqlInt(threshold) + ", " + SqliteDb.sqlText(channel) + ", "
                + SqliteDb.sqlText(state) + ", " + SqliteDb.sqlText(providerMsgId) + ", "
                + SqliteDb.sqlText(deliveryKey) + ", 1, " + SqliteDb.sqlText(error) + ", "
                + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ") "
                + "ON CONFLICT(delivery_key) DO UPDATE SET state=excluded.state, provider_message_id=COALESCE(excluded.provider_message_id, delivery_attempts.provider_message_id), "
                + "attempt_count=delivery_attempts.attempt_count+1, error_message=excluded.error_message, updated_at=excluded.updated_at;");
    }

    public Map<String, Object> listNotifications(AuthService.SessionContext ctx) {
        List<Map<String, Object>> items = db.query("SELECT * FROM notifications WHERE user_id = " + SqliteDb.sqlText(ctx.userId())
                + " ORDER BY created_at DESC LIMIT 100;");
        long unread = db.count("SELECT COUNT(*) FROM notifications WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + " AND read_at IS NULL;");
        List<Map<String, Object>> deliveries = db.query("SELECT d.id, d.channel, d.state, d.threshold_days, d.error_message, d.updated_at, p.name AS product_name "
                + "FROM delivery_attempts d LEFT JOIN products p ON p.id = d.product_id "
                + "WHERE d.recipient_user_id = " + SqliteDb.sqlText(ctx.userId()) + " ORDER BY d.updated_at DESC LIMIT 50;");
        List<Map<String, Object>> outboxRaw = db.query("SELECT id, channel, recipient, subject, body, delivery_mode, created_at FROM sandbox_outbox "
                + "WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + " ORDER BY created_at DESC LIMIT 40;");
        List<Map<String, Object>> outbox = new ArrayList<>();
        for (Map<String, Object> o : outboxRaw) {
            Map<String, Object> m = new LinkedHashMap<>(o);
            if ("whatsapp".equals(o.get("channel"))) {
                m.put("waLink", WhatsAppAdapter.buildWaMeLink(Json.strOrEmpty(o, "recipient"), Json.strOrEmpty(o, "body")));
            }
            outbox.add(m);
        }
        return Json.map("notifications", items, "unreadCount", unread, "deliveryLog", deliveries, "outbox", outbox,
                "emailConfigured", config.isEmailConfigured(), "smsConfigured", config.isSmsConfigured(),
                "whatsappConfigured", config.isWhatsAppConfigured(),
                "pushEnabled", config.pushEnabled, "smsEnabled", config.smsEnabled, "whatsappEnabled", config.whatsappEnabled);
    }

    public Map<String, Object> sendRegistrationConfirmation(AuthService.SessionContext ctx, Map<String, Object> product) {
        if (product == null) return Map.of();
        Map<String, Object> prof = db.queryOne("SELECT email, phone FROM profiles WHERE id=" + SqliteDb.sqlText(ctx.userId()) + ";");
        String toEmail = prof == null ? ctx.email() : String.valueOf(prof.get("email"));
        String toPhone = prof == null ? "" : Json.strOrEmpty(prof, "phone");
        String pid = Json.strOrEmpty(product, "id");
        String pname = Json.strOrEmpty(product, "name");
        String brand = Json.strOrEmpty(product, "brand");
        String endLabel = Json.strOrEmpty(product, "formatted_end").isBlank() ? "Unknown" : Json.strOrEmpty(product, "formatted_end");
        String srcLabel = Json.strOrEmpty(product, "date_source_label");
        String link = config.appBaseUrl + "/products/" + pid;
        String now = DateService.nowIso();

        String title = "Registered: " + pname;
        String body = "Saved in WarrantyPro (" + brand + "). Warranty ends: " + endLabel
                + (srcLabel.isBlank() ? "" : " (" + srcLabel + ")")
                + ". Reminders active at 30, 14, 7 & 1 days before expiry. View invoice & brand service centres: " + link;

        db.exec("INSERT INTO notifications (id, user_id, kind, title, body, link_path, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId())
                + ", 'system', " + SqliteDb.sqlText(title) + ", " + SqliteDb.sqlText(body) + ", "
                + SqliteDb.sqlText("/products/" + pid) + ", " + SqliteDb.sqlText(now) + ");");

        EmailAdapter.SendResult er = email.sendEmail(toEmail, title,
                "<h2>" + SecurityUtil.escapeHtml(title) + "</h2><p>" + SecurityUtil.escapeHtml(body) + "</p>",
                body, "reg-email:" + pid);
        recordOutbox(ctx.userId(), "email", toEmail, title, body,
                "accepted".equals(er.state()) ? "sent_live" : "sandbox_captured", er.providerMessageId());

        String smsMsg = "WarrantyPro: " + pname + " registered. Ends " + endLabel + ". Details: " + link;
        SmsAdapter.SmsResult sr = sms.sendSms(toPhone, smsMsg, "reg-sms:" + pid);
        recordOutbox(ctx.userId(), "sms", toPhone.isBlank() ? "(add phone in Settings)" : toPhone, null, smsMsg,
                "accepted".equals(sr.state()) ? "sent_live" : "sandbox_captured", sr.providerMessageId());

        String waMsg = "WarrantyPro Registration Confirmed\n• Product: " + pname + " (" + brand + ")\n• Warranty ends: " + endLabel
                + "\n• Invoice & brand service centres: " + link;
        WhatsAppAdapter.WhatsAppResult wr = whatsapp.sendMessage(toPhone, waMsg);
        recordOutbox(ctx.userId(), "whatsapp", toPhone.isBlank() ? "(add phone in Settings)" : toPhone, null, waMsg,
                "accepted".equals(wr.state()) ? "sent_live" : "sandbox_captured", wr.providerMessageId());

        return Json.map(
                "inApp", "delivered",
                "email", "accepted".equals(er.state()) ? "sent_live" : "sandbox_captured",
                "sms", "accepted".equals(sr.state()) ? "sent_live" : "sandbox_captured",
                "whatsapp", "accepted".equals(wr.state()) ? "sent_live" : "sandbox_captured",
                "waLink", WhatsAppAdapter.buildWaMeLink(toPhone, waMsg)
        );
    }

    public Map<String, Object> sendTestPreview(AuthService.SessionContext ctx) {
        Map<String, Object> prof = db.queryOne("SELECT email, phone FROM profiles WHERE id=" + SqliteDb.sqlText(ctx.userId()) + ";");
        String toEmail = prof == null ? ctx.email() : String.valueOf(prof.get("email"));
        String toPhone = prof == null ? "" : Json.strOrEmpty(prof, "phone");
        String subj = "Test: WarrantyPro expiry reminder";
        String body = "Sample warranty reminder: your saved item expires soon. Open WarrantyPro to view your invoice or prepare a claim checklist.";
        EmailAdapter.SendResult er = email.sendEmail(toEmail, subj, "<p>" + SecurityUtil.escapeHtml(body) + "</p>", body, "test-email:" + SecurityUtil.uuid());
        recordOutbox(ctx.userId(), "email", toEmail, subj, body, "accepted".equals(er.state()) ? "sent_live" : "sandbox_captured", er.providerMessageId());
        SmsAdapter.SmsResult sr = sms.sendSms(toPhone, "WarrantyPro Test: " + body, "test-sms:" + SecurityUtil.uuid());
        recordOutbox(ctx.userId(), "sms", toPhone.isBlank() ? "(add phone in Settings)" : toPhone, null, "WarrantyPro Test: " + body,
                "accepted".equals(sr.state()) ? "sent_live" : "sandbox_captured", sr.providerMessageId());
        String waMsg = "WarrantyPro Test Alert\n" + body;
        WhatsAppAdapter.WhatsAppResult wr = whatsapp.sendMessage(toPhone, waMsg);
        recordOutbox(ctx.userId(), "whatsapp", toPhone.isBlank() ? "(add phone in Settings)" : toPhone, null, waMsg,
                "accepted".equals(wr.state()) ? "sent_live" : "sandbox_captured", wr.providerMessageId());
        return Json.map("ok", true,
                "emailState", er.state(), "emailMode", "accepted".equals(er.state()) ? "sent_live" : "sandbox_captured", "emailError", er.error(),
                "smsState", sr.state(), "smsMode", "accepted".equals(sr.state()) ? "sent_live" : "sandbox_captured", "smsError", sr.error(),
                "whatsappState", wr.state(), "whatsappMode", "accepted".equals(wr.state()) ? "sent_live" : "sandbox_captured", "whatsappError", wr.error(),
                "waLink", WhatsAppAdapter.buildWaMeLink(toPhone, waMsg));
    }

    private void recordOutbox(String userId, String channel, String recipient, String subject, String body, String mode, String providerMsgId) {
        db.exec("INSERT INTO sandbox_outbox (id, user_id, channel, recipient, subject, body, delivery_mode, provider_message_id, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(userId) + ", "
                + SqliteDb.sqlText(channel) + ", " + SqliteDb.sqlText(recipient) + ", "
                + SqliteDb.sqlText(subject) + ", " + SqliteDb.sqlText(body) + ", "
                + SqliteDb.sqlText(mode) + ", " + SqliteDb.sqlText(providerMsgId) + ", "
                + SqliteDb.sqlText(DateService.nowIso()) + ");");
    }

    public void markAllRead(AuthService.SessionContext ctx) {
        db.exec("UPDATE notifications SET read_at = " + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + " AND read_at IS NULL;");
    }

    public void markRead(AuthService.SessionContext ctx, String notifId) {
        db.exec("UPDATE notifications SET read_at = " + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id = " + SqliteDb.sqlText(notifId) + " AND user_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
    }
}
