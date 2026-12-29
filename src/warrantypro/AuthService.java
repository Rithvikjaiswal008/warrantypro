package warrantypro;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

public final class AuthService {
    private final SqliteDb db;
    private final AppConfig config;
    private final ConcurrentHashMap<String, Deque<Long>> rateBuckets = new ConcurrentHashMap<>();

    public record SessionContext(
            String sessionId,
            String userId,
            String email,
            String fullName,
            String region,
            String locale,
            String currency,
            String timezone,
            String theme,
            boolean emailVerified,
            boolean isOperator,
            boolean mfaEnabled,
            boolean mfaVerified,
            String csrfToken
    ) {}

    public AuthService(SqliteDb db, AppConfig config) {
        this.db = db;
        this.config = config;
    }

    public boolean allowRate(String key, int maxHits, long windowMs) {
        long now = System.currentTimeMillis();
        Deque<Long> q = rateBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > windowMs) q.pollFirst();
            if (q.size() >= maxHits) return false;
            q.addLast(now);
            return true;
        }
    }

    public Map<String, Object> signup(String emailRaw, String password, String fullNameRaw, String regionRaw, String timezoneRaw) {
        String email = normalizeEmail(emailRaw);
        if (email == null || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")) {
            return err(400, "Enter a valid email address.");
        }
        if (password == null || password.length() < 8) {
            return err(400, "Password must be at least 8 characters.");
        }
        String fullName = fullNameRaw == null ? "" : fullNameRaw.trim();
        if (fullName.length() > 100) fullName = fullName.substring(0, 100);
        String region = (regionRaw == null || regionRaw.isBlank()) ? config.defaultRegion : regionRaw.trim().toUpperCase(Locale.ROOT);
        String timezone = DateService.validZoneOrDefault(timezoneRaw == null || timezoneRaw.isBlank() ? config.defaultTimezone : timezoneRaw);
        String userId = SecurityUtil.uuid();
        String now = DateService.nowIso();
        String hash = SecurityUtil.hashPassword(password);
        boolean isOperator = config.opsAllowedEmails.contains(email);

        try {
            db.execTx(
                    "INSERT INTO profiles (id, email, password_hash, full_name, region, locale, currency, timezone, theme, is_operator, mfa_enabled, created_at, updated_at) VALUES ("
                            + SqliteDb.sqlText(userId) + ", " + SqliteDb.sqlText(email) + ", " + SqliteDb.sqlText(hash) + ", "
                            + SqliteDb.sqlText(fullName) + ", " + SqliteDb.sqlText(region) + ", "
                            + SqliteDb.sqlText(config.defaultLocale) + ", " + SqliteDb.sqlText(config.defaultCurrency) + ", "
                            + SqliteDb.sqlText(timezone) + ", 'light', " + SqliteDb.sqlBool(isOperator) + ", 0, "
                            + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")",
                    "INSERT INTO reminder_preferences (user_id, in_app_enabled, email_enabled, push_enabled, sms_enabled, whatsapp_enabled, threshold_30, threshold_14, threshold_7, threshold_1, ai_extraction_consent, ai_chat_consent, updated_at) VALUES ("
                            + SqliteDb.sqlText(userId) + ", 1, 0, 0, 0, 0, 1, 1, 1, 1, 0, 0, " + SqliteDb.sqlText(now) + ")"
            );
        } catch (SqliteDb.DbException e) {
            if (e.isUniqueConstraint()) return err(409, "An account with this email already exists.");
            throw e;
        }

        // Create email verification token (24h TTL)
        String verifyToken = createAuthToken(userId, "email_verify", Duration.ofHours(24));
        recordAnalytics("user_signup", userId, 1);
        recordAudit(userId, "account.signup", "profile", userId, Json.map("region", region));

        // Create active session (user starts completely empty with zero sample records)
        Map<String, Object> sess = createSession(userId, "signup", null);
        return Json.map(
                "ok", true,
                "user", getProfilePublic(userId),
                "sessionToken", sess.get("rawToken"),
                "csrfToken", sess.get("csrfToken"),
                "verificationTokenDev", config.emailEnabled ? null : verifyToken,
                "verificationNote", config.emailEnabled
                        ? "Verification email queued."
                        : "Email delivery is not configured in this environment. Use the verification token shown for local testing."
        );
    }

    public Map<String, Object> login(String emailRaw, String password, String userAgent, String ipPrefix) {
        String email = normalizeEmail(emailRaw);
        if (email == null || password == null || password.isEmpty()) {
            return err(400, "Email and password are required.");
        }
        Map<String, Object> row = db.queryOne(
                "SELECT id, password_hash, deleted_at, mfa_enabled FROM profiles WHERE email = " + SqliteDb.sqlText(email) + ";"
        );
        if (row == null || row.get("deleted_at") != null
                || !SecurityUtil.verifyPassword(password, String.valueOf(row.get("password_hash")))) {
            return err(401, "Invalid email or password.");
        }
        String userId = String.valueOf(row.get("id"));
        Map<String, Object> sess = createSession(userId, userAgent, ipPrefix);
        recordAudit(userId, "account.login", "session", String.valueOf(sess.get("sessionId")), null);
        return Json.map(
                "ok", true,
                "user", getProfilePublic(userId),
                "sessionToken", sess.get("rawToken"),
                "csrfToken", sess.get("csrfToken"),
                "mfaRequired", Json.boolVal(row, "mfa_enabled", false)
        );
    }

    public void logout(String sessionId, String userId) {
        if (sessionId == null) return;
        db.exec("UPDATE sessions SET revoked_at = " + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id = " + SqliteDb.sqlText(sessionId) + ";");
        if (userId != null) recordAudit(userId, "account.logout", "session", sessionId, null);
    }

    public SessionContext resolveSession(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return null;
        String tokenHash = SecurityUtil.sha256Hex(rawToken);
        String now = DateService.nowIso();
        Map<String, Object> row = db.queryOne(
                "SELECT s.id AS session_id, s.csrf_token, s.mfa_verified_at, s.expires_at, s.revoked_at, "
                        + "p.id AS user_id, p.email, p.full_name, p.region, p.locale, p.currency, p.timezone, p.theme, "
                        + "p.email_verified_at, p.is_operator, p.mfa_enabled, p.deleted_at "
                        + "FROM sessions s JOIN profiles p ON p.id = s.user_id "
                        + "WHERE s.token_hash = " + SqliteDb.sqlText(tokenHash) + ";"
        );
        if (row == null) return null;
        if (row.get("revoked_at") != null || row.get("deleted_at") != null) return null;
        Instant exp = Instant.parse(String.valueOf(row.get("expires_at")));
        if (exp.isBefore(Instant.now())) return null;

        // Sliding renewal if < 50% TTL remains
        String sessionId = String.valueOf(row.get("session_id"));
        if (Duration.between(Instant.now(), exp).toHours() < config.sessionTtlHours / 2) {
            String newExp = Instant.now().plus(Duration.ofHours(config.sessionTtlHours)).toString();
            db.exec("UPDATE sessions SET expires_at = " + SqliteDb.sqlText(newExp)
                    + ", last_seen_at = " + SqliteDb.sqlText(now)
                    + " WHERE id = " + SqliteDb.sqlText(sessionId) + ";");
        }

        return new SessionContext(
                sessionId,
                String.valueOf(row.get("user_id")),
                String.valueOf(row.get("email")),
                String.valueOf(row.getOrDefault("full_name", "")),
                String.valueOf(row.getOrDefault("region", config.defaultRegion)),
                String.valueOf(row.getOrDefault("locale", config.defaultLocale)),
                String.valueOf(row.getOrDefault("currency", config.defaultCurrency)),
                DateService.validZoneOrDefault(String.valueOf(row.getOrDefault("timezone", config.defaultTimezone))),
                String.valueOf(row.getOrDefault("theme", "light")),
                row.get("email_verified_at") != null,
                Json.boolVal(row, "is_operator", false),
                Json.boolVal(row, "mfa_enabled", false),
                row.get("mfa_verified_at") != null,
                String.valueOf(row.get("csrf_token"))
        );
    }

    public Map<String, Object> verifyEmail(String rawToken) {
        Map<String, Object> tok = consumeAuthToken(rawToken, "email_verify");
        if (tok == null) return err(400, "Verification link is invalid or expired.");
        String userId = String.valueOf(tok.get("user_id"));
        String now = DateService.nowIso();
        db.exec("UPDATE profiles SET email_verified_at = " + SqliteDb.sqlText(now)
                + ", updated_at = " + SqliteDb.sqlText(now)
                + " WHERE id = " + SqliteDb.sqlText(userId) + ";");
        recordAudit(userId, "account.email_verified", "profile", userId, null);
        return Json.map("ok", true, "message", "Email address verified.");
    }

    public Map<String, Object> requestPasswordReset(String emailRaw) {
        String email = normalizeEmail(emailRaw);
        Map<String, Object> row = email == null ? null : db.queryOne(
                "SELECT id FROM profiles WHERE email = " + SqliteDb.sqlText(email) + " AND deleted_at IS NULL;"
        );
        String devToken = null;
        if (row != null) {
            devToken = createAuthToken(String.valueOf(row.get("id")), "password_reset", Duration.ofHours(1));
        }
        // Always return neutral response to prevent account enumeration
        return Json.map(
                "ok", true,
                "message", "If that email is registered, a password reset link has been prepared.",
                "resetTokenDev", config.emailEnabled ? null : devToken
        );
    }

    public Map<String, Object> resetPassword(String rawToken, String newPassword) {
        if (newPassword == null || newPassword.length() < 8) {
            return err(400, "Password must be at least 8 characters.");
        }
        Map<String, Object> tok = consumeAuthToken(rawToken, "password_reset");
        if (tok == null) return err(400, "Reset token is invalid or expired.");
        String userId = String.valueOf(tok.get("user_id"));
        String hash = SecurityUtil.hashPassword(newPassword);
        String now = DateService.nowIso();
        db.execTx(
                "UPDATE profiles SET password_hash = " + SqliteDb.sqlText(hash) + ", updated_at = " + SqliteDb.sqlText(now) + " WHERE id = " + SqliteDb.sqlText(userId),
                // Revoke all existing sessions on password reset
                "UPDATE sessions SET revoked_at = " + SqliteDb.sqlText(now) + " WHERE user_id = " + SqliteDb.sqlText(userId) + " AND revoked_at IS NULL"
        );
        recordAudit(userId, "account.password_reset", "profile", userId, null);
        return Json.map("ok", true, "message", "Password updated. Please sign in with your new password.");
    }

    public Map<String, Object> enrollMfa(SessionContext ctx) {
        String secret = SecurityUtil.generateTotpSecret();
        String enc = SecurityUtil.encryptSecret(config.authSecret, secret);
        String now = DateService.nowIso();
        db.exec("UPDATE profiles SET mfa_secret_enc = " + SqliteDb.sqlText(enc)
                + ", updated_at = " + SqliteDb.sqlText(now)
                + " WHERE id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        String otpauth = "otpauth://totp/WarrantyPro:" + ctx.email() + "?secret=" + secret + "&issuer=WarrantyPro&digits=6&period=30";
        return Json.map("ok", true, "secret", secret, "otpauthUri", otpauth);
    }

    public Map<String, Object> confirmMfa(SessionContext ctx, String code) {
        Map<String, Object> row = db.queryOne("SELECT mfa_secret_enc FROM profiles WHERE id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (row == null || row.get("mfa_secret_enc") == null) return err(400, "Start MFA setup first.");
        String secret = SecurityUtil.decryptSecret(config.authSecret, String.valueOf(row.get("mfa_secret_enc")));
        if (!SecurityUtil.verifyTotp(secret, code)) {
            return err(400, "Invalid 6-digit verification code.");
        }
        String now = DateService.nowIso();
        List<String> recovery = new ArrayList<>();
        List<String> stmts = new ArrayList<>();
        stmts.add("UPDATE profiles SET mfa_enabled = 1, updated_at = " + SqliteDb.sqlText(now) + " WHERE id = " + SqliteDb.sqlText(ctx.userId()));
        stmts.add("UPDATE sessions SET mfa_verified_at = " + SqliteDb.sqlText(now) + " WHERE id = " + SqliteDb.sqlText(ctx.sessionId()));
        stmts.add("DELETE FROM mfa_recovery_codes WHERE user_id = " + SqliteDb.sqlText(ctx.userId()));
        for (int i = 0; i < 6; i++) {
            String rc = SecurityUtil.randomToken(6).toUpperCase(Locale.ROOT);
            recovery.add(rc);
            stmts.add("INSERT INTO mfa_recovery_codes (id, user_id, code_hash, created_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                    + SqliteDb.sqlText(SecurityUtil.sha256Hex(rc)) + ", " + SqliteDb.sqlText(now) + ")");
        }
        db.execTx(stmts.toArray(new String[0]));
        recordAudit(ctx.userId(), "account.mfa_enabled", "profile", ctx.userId(), null);
        return Json.map("ok", true, "mfaEnabled", true, "recoveryCodes", recovery);
    }

    public Map<String, Object> verifyMfaChallenge(SessionContext ctx, String code) {
        Map<String, Object> row = db.queryOne("SELECT mfa_secret_enc, mfa_enabled FROM profiles WHERE id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (row == null || !Json.boolVal(row, "mfa_enabled", false) || row.get("mfa_secret_enc") == null) {
            return err(400, "MFA is not enabled on this account.");
        }
        String secret = SecurityUtil.decryptSecret(config.authSecret, String.valueOf(row.get("mfa_secret_enc")));
        boolean ok = SecurityUtil.verifyTotp(secret, code);
        if (!ok && code != null) {
            // Check single-use recovery code
            String rcHash = SecurityUtil.sha256Hex(code.trim().toUpperCase(Locale.ROOT));
            Map<String, Object> rc = db.queryOne("SELECT id FROM mfa_recovery_codes WHERE user_id = "
                    + SqliteDb.sqlText(ctx.userId()) + " AND code_hash = " + SqliteDb.sqlText(rcHash) + " AND used_at IS NULL;");
            if (rc != null) {
                db.exec("UPDATE mfa_recovery_codes SET used_at = " + SqliteDb.sqlText(DateService.nowIso())
                        + " WHERE id = " + SqliteDb.sqlText(String.valueOf(rc.get("id"))) + ";");
                ok = true;
            }
        }
        if (!ok) return err(401, "Invalid authenticator or recovery code.");
        db.exec("UPDATE sessions SET mfa_verified_at = " + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id = " + SqliteDb.sqlText(ctx.sessionId()) + ";");
        recordAudit(ctx.userId(), "account.mfa_verified", "session", ctx.sessionId(), null);
        return Json.map("ok", true, "mfaVerified", true);
    }

    public Map<String, Object> getProfilePublic(String userId) {
        Map<String, Object> p = db.queryOne(
                "SELECT id, email, full_name, phone, region, locale, currency, timezone, theme, email_verified_at, is_operator, mfa_enabled, created_at FROM profiles WHERE id = "
                        + SqliteDb.sqlText(userId) + ";"
        );
        if (p == null) return null;
        Map<String, Object> prefs = db.queryOne("SELECT * FROM reminder_preferences WHERE user_id = " + SqliteDb.sqlText(userId) + ";");
        return Json.map(
                "id", p.get("id"),
                "email", p.get("email"),
                "fullName", p.getOrDefault("full_name", ""),
                "phone", p.get("phone"),
                "region", p.get("region"),
                "locale", p.get("locale"),
                "currency", p.get("currency"),
                "timezone", p.get("timezone"),
                "theme", p.get("theme"),
                "emailVerified", p.get("email_verified_at") != null,
                "isOperator", Json.boolVal(p, "is_operator", false),
                "mfaEnabled", Json.boolVal(p, "mfa_enabled", false),
                "createdAt", p.get("created_at"),
                "preferences", prefs == null ? Map.of() : Json.map(
                        "inAppEnabled", Json.boolVal(prefs, "in_app_enabled", true),
                        "emailEnabled", Json.boolVal(prefs, "email_enabled", false),
                        "pushEnabled", Json.boolVal(prefs, "push_enabled", false),
                        "smsEnabled", Json.boolVal(prefs, "sms_enabled", false),
                        "whatsappEnabled", Json.boolVal(prefs, "whatsapp_enabled", false),
                        "threshold30", Json.boolVal(prefs, "threshold_30", true),
                        "threshold14", Json.boolVal(prefs, "threshold_14", true),
                        "threshold7", Json.boolVal(prefs, "threshold_7", true),
                        "threshold1", Json.boolVal(prefs, "threshold_1", true),
                        "aiExtractionConsent", Json.boolVal(prefs, "ai_extraction_consent", false),
                        "aiChatConsent", Json.boolVal(prefs, "ai_chat_consent", false)
                )
        );
    }

    public Map<String, Object> updateProfile(SessionContext ctx, Map<String, Object> body) {
        Map<String, Object> existing = db.queryOne(
                "SELECT email, full_name, phone, region, locale, currency, timezone, theme, email_verified_at FROM profiles WHERE id = "
                        + SqliteDb.sqlText(ctx.userId()) + ";"
        );
        if (existing == null) return err(404, "Profile not found.");

        String fullName = body.containsKey("fullName")
                ? Json.strOrEmpty(body, "fullName")
                : Json.strOrEmpty(existing, "full_name");
        if (fullName.length() > 100) fullName = fullName.substring(0, 100);

        // Preserve existing phone when omitted from partial PATCH (e.g. theme toggle)!
        String phone = Json.strVal(existing, "phone");
        if (body.containsKey("phone")) {
            String rawPhone = Json.strVal(body, "phone");
            phone = rawPhone == null ? null : rawPhone.replaceAll("[\\s\\-()]", "");
            if (phone != null && !phone.isEmpty() && !phone.matches("^\\+?\\d{10,15}$")) {
                return err(400, "Enter a valid phone number (10–15 digits, e.g. +919876543210).");
            }
        }

        // Optional email update: validates format & uniqueness, resets verification if changed
        String email = Json.strOrEmpty(existing, "email");
        boolean emailChanged = false;
        if (body.containsKey("email")) {
            String nextEmail = normalizeEmail(Json.strVal(body, "email"));
            if (nextEmail == null || !nextEmail.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")) {
                return err(400, "Enter a valid email address.");
            }
            if (!nextEmail.equalsIgnoreCase(email)) {
                email = nextEmail;
                emailChanged = true;
            }
        }

        String region = body.containsKey("region") && !Json.strOrEmpty(body, "region").isBlank()
                ? Json.strOrEmpty(body, "region").toUpperCase(Locale.ROOT)
                : Json.strOrEmpty(existing, "region");
        String locale = body.containsKey("locale") && !Json.strOrEmpty(body, "locale").isBlank()
                ? Json.strOrEmpty(body, "locale")
                : Json.strOrEmpty(existing, "locale");
        String currency = body.containsKey("currency") && !Json.strOrEmpty(body, "currency").isBlank()
                ? Json.strOrEmpty(body, "currency").toUpperCase(Locale.ROOT)
                : Json.strOrEmpty(existing, "currency");
        String timezone = DateService.validZoneOrDefault(
                body.containsKey("timezone") && !Json.strOrEmpty(body, "timezone").isBlank()
                        ? Json.strOrEmpty(body, "timezone")
                        : Json.strOrEmpty(existing, "timezone")
        );
        String theme = body.containsKey("theme") ? Json.strOrEmpty(body, "theme") : Json.strOrEmpty(existing, "theme");
        if (!Set.of("light", "dark", "system").contains(theme)) theme = Json.strOrEmpty(existing, "theme");

        String now = DateService.nowIso();
        try {
            db.exec("UPDATE profiles SET email = " + SqliteDb.sqlText(email)
                    + ", email_verified_at = " + (emailChanged ? "NULL" : SqliteDb.sqlText(Json.strVal(existing, "email_verified_at")))
                    + ", full_name = " + SqliteDb.sqlText(fullName)
                    + ", phone = " + SqliteDb.sqlText(phone)
                    + ", region = " + SqliteDb.sqlText(region)
                    + ", locale = " + SqliteDb.sqlText(locale)
                    + ", currency = " + SqliteDb.sqlText(currency)
                    + ", timezone = " + SqliteDb.sqlText(timezone)
                    + ", theme = " + SqliteDb.sqlText(theme)
                    + ", updated_at = " + SqliteDb.sqlText(now)
                    + " WHERE id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        } catch (SqliteDb.DbException e) {
            if (e.isUniqueConstraint()) return err(409, "That email address is already used by another account.");
            throw e;
        }
        String devVerifyTok = emailChanged ? createAuthToken(ctx.userId(), "email_verify", Duration.ofHours(24)) : null;
        recordAudit(ctx.userId(), "profile.updated", "profile", ctx.userId(), Json.map("emailChanged", emailChanged, "hasPhone", phone != null));
        return Json.map(
                "ok", true,
                "savedAt", now,
                "emailChanged", emailChanged,
                "verificationTokenDev", config.emailEnabled ? null : devVerifyTok,
                "user", getProfilePublic(ctx.userId())
        );
    }

    public Map<String, Object> updatePreferences(SessionContext ctx, Map<String, Object> body) {
        boolean inApp = Json.boolVal(body, "inAppEnabled", true);
        boolean emailReq = Json.boolVal(body, "emailEnabled", false);
        boolean smsReq = Json.boolVal(body, "smsEnabled", false);
        boolean waReq = Json.boolVal(body, "whatsappEnabled", false);
        // Verified email opt-in required for email reminders
        if (emailReq && !ctx.emailVerified()) {
            return err(400, "Verify your email address before enabling email reminders.");
        }
        boolean t30 = Json.boolVal(body, "threshold30", true);
        boolean t14 = Json.boolVal(body, "threshold14", true);
        boolean t7 = Json.boolVal(body, "threshold7", true);
        boolean t1 = Json.boolVal(body, "threshold1", true);
        boolean aiExt = Json.boolVal(body, "aiExtractionConsent", false);
        boolean aiChat = Json.boolVal(body, "aiChatConsent", false);
        String now = DateService.nowIso();

        db.execTx(
                "INSERT INTO reminder_preferences (user_id, in_app_enabled, email_enabled, push_enabled, sms_enabled, whatsapp_enabled, threshold_30, threshold_14, threshold_7, threshold_1, ai_extraction_consent, ai_chat_consent, updated_at) VALUES ("
                        + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlBool(inApp) + ", " + SqliteDb.sqlBool(emailReq) + ", 0, " + SqliteDb.sqlBool(smsReq) + ", " + SqliteDb.sqlBool(waReq) + ", "
                        + SqliteDb.sqlBool(t30) + ", " + SqliteDb.sqlBool(t14) + ", " + SqliteDb.sqlBool(t7) + ", " + SqliteDb.sqlBool(t1) + ", "
                        + SqliteDb.sqlBool(aiExt) + ", " + SqliteDb.sqlBool(aiChat) + ", " + SqliteDb.sqlText(now) + ") "
                        + "ON CONFLICT(user_id) DO UPDATE SET in_app_enabled=excluded.in_app_enabled, email_enabled=excluded.email_enabled, sms_enabled=excluded.sms_enabled, whatsapp_enabled=excluded.whatsapp_enabled, "
                        + "threshold_30=excluded.threshold_30, threshold_14=excluded.threshold_14, threshold_7=excluded.threshold_7, threshold_1=excluded.threshold_1, "
                        + "ai_extraction_consent=excluded.ai_extraction_consent, ai_chat_consent=excluded.ai_chat_consent, updated_at=excluded.updated_at",
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'email_reminders', " + SqliteDb.sqlBool(emailReq) + ", 'settings', " + SqliteDb.sqlText(now) + ")",
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'sms_reminders', " + SqliteDb.sqlBool(smsReq) + ", 'settings', " + SqliteDb.sqlText(now) + ")",
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'whatsapp_reminders', " + SqliteDb.sqlBool(waReq) + ", 'settings', " + SqliteDb.sqlText(now) + ")",
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'ai_extraction', " + SqliteDb.sqlBool(aiExt) + ", 'settings', " + SqliteDb.sqlText(now) + ")",
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'ai_chat', " + SqliteDb.sqlBool(aiChat) + ", 'settings', " + SqliteDb.sqlText(now) + ")",
                // Cancel queued reminder jobs if opted out of all channels
                (!inApp && !emailReq && !smsReq && !waReq)
                        ? "UPDATE scheduled_jobs SET status='cancelled', updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE owner_id=" + SqliteDb.sqlText(ctx.userId()) + " AND job_type='reminder_delivery' AND status='queued'"
                        : "SELECT 1"
        );
        return Json.map("ok", true, "user", getProfilePublic(ctx.userId()));
    }

    public Map<String, Object> exportUserData(SessionContext ctx) {
        String uid = ctx.userId();
        return Json.map(
                "exportedAt", DateService.nowIso(),
                "profile", getProfilePublic(uid),
                "products", db.query("SELECT * FROM products WHERE owner_id = " + SqliteDb.sqlText(uid) + " AND deleted_at IS NULL;"),
                "warranties", db.query("SELECT * FROM warranties WHERE owner_id = " + SqliteDb.sqlText(uid) + ";"),
                "documents", db.query("SELECT id, original_filename, mime_type, byte_size, page_count, doc_kind, scan_status, created_at FROM documents WHERE owner_id = " + SqliteDb.sqlText(uid) + " AND deleted_at IS NULL;"),
                "serviceRecords", db.query("SELECT * FROM service_records WHERE owner_id = " + SqliteDb.sqlText(uid) + ";"),
                "claimDrafts", db.query("SELECT * FROM claim_drafts WHERE owner_id = " + SqliteDb.sqlText(uid) + ";"),
                "tickets", db.query("SELECT * FROM tickets WHERE owner_id = " + SqliteDb.sqlText(uid) + ";"),
                "notifications", db.query("SELECT * FROM notifications WHERE user_id = " + SqliteDb.sqlText(uid) + ";"),
                "consentHistory", db.query("SELECT consent_type, granted, source, created_at FROM consent_events WHERE user_id = " + SqliteDb.sqlText(uid) + ";")
        );
    }

    public Map<String, Object> deleteAccount(SessionContext ctx, String password, FileValidator files) {
        Map<String, Object> row = db.queryOne("SELECT password_hash FROM profiles WHERE id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (row == null || !SecurityUtil.verifyPassword(password, String.valueOf(row.get("password_hash")))) {
            return err(401, "Re-authentication failed. Enter your current password to delete this account.");
        }
        // Delete all stored document bytes
        List<Map<String, Object>> docs = db.query("SELECT object_key FROM documents WHERE owner_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        for (Map<String, Object> d : docs) {
            files.deleteObject(String.valueOf(d.get("object_key")));
        }
        // Cascade-delete user rows & revoke sessions
        db.execTx(
                "DELETE FROM profiles WHERE id = " + SqliteDb.sqlText(ctx.userId())
        );
        return Json.map("ok", true, "message", "Account and linked files permanently deleted.");
    }

    public void recordAudit(String actorId, String action, String entityType, String entityId, Map<String, Object> meta) {
        String redacted = meta == null ? null : SecurityUtil.redactPii(Json.stringify(meta));
        db.exec("INSERT INTO audit_events (id, actor_user_id, action, entity_type, entity_id, metadata_redacted, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(actorId) + ", "
                + SqliteDb.sqlText(action) + ", " + SqliteDb.sqlText(entityType) + ", "
                + SqliteDb.sqlText(entityId) + ", " + SqliteDb.sqlText(redacted) + ", "
                + SqliteDb.sqlText(DateService.nowIso()) + ");");
    }

    public void recordAnalytics(String eventName, String userId, Integer numericValue) {
        String bucket = userId == null ? null : SecurityUtil.anonBucket(config.authSecret, userId);
        db.exec("INSERT INTO analytics_events (id, event_name, user_bucket, numeric_value, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(eventName) + ", "
                + SqliteDb.sqlText(bucket) + ", " + SqliteDb.sqlInt(numericValue) + ", "
                + SqliteDb.sqlText(DateService.nowIso()) + ");");
    }

    private Map<String, Object> createSession(String userId, String userAgent, String ipPrefix) {
        String sessionId = SecurityUtil.uuid();
        String rawToken = SecurityUtil.randomToken(32);
        String tokenHash = SecurityUtil.sha256Hex(rawToken);
        String csrf = SecurityUtil.randomToken(24);
        String now = DateService.nowIso();
        String expires = Instant.now().plus(Duration.ofHours(config.sessionTtlHours)).toString();
        String ua = userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length()));
        db.exec("INSERT INTO sessions (id, user_id, token_hash, csrf_token, user_agent, ip_prefix, expires_at, created_at, last_seen_at) VALUES ("
                + SqliteDb.sqlText(sessionId) + ", " + SqliteDb.sqlText(userId) + ", " + SqliteDb.sqlText(tokenHash) + ", "
                + SqliteDb.sqlText(csrf) + ", " + SqliteDb.sqlText(ua) + ", " + SqliteDb.sqlText(ipPrefix) + ", "
                + SqliteDb.sqlText(expires) + ", " + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");
        return Json.map("sessionId", sessionId, "rawToken", rawToken, "csrfToken", csrf);
    }

    private String createAuthToken(String userId, String purpose, Duration ttl) {
        String raw = SecurityUtil.randomToken(24);
        String hash = SecurityUtil.sha256Hex(raw);
        String now = DateService.nowIso();
        String exp = Instant.now().plus(ttl).toString();
        db.exec("INSERT INTO auth_tokens (id, user_id, purpose, token_hash, expires_at, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(userId) + ", "
                + SqliteDb.sqlText(purpose) + ", " + SqliteDb.sqlText(hash) + ", "
                + SqliteDb.sqlText(exp) + ", " + SqliteDb.sqlText(now) + ");");
        return raw;
    }

    private Map<String, Object> consumeAuthToken(String raw, String purpose) {
        if (raw == null || raw.isBlank()) return null;
        String hash = SecurityUtil.sha256Hex(raw.trim());
        Map<String, Object> tok = db.queryOne("SELECT * FROM auth_tokens WHERE token_hash = " + SqliteDb.sqlText(hash)
                + " AND purpose = " + SqliteDb.sqlText(purpose) + " AND used_at IS NULL;");
        if (tok == null) return null;
        Instant exp = Instant.parse(String.valueOf(tok.get("expires_at")));
        if (exp.isBefore(Instant.now())) return null;
        db.exec("UPDATE auth_tokens SET used_at = " + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id = " + SqliteDb.sqlText(String.valueOf(tok.get("id"))) + ";");
        return tok;
    }

    private static String normalizeEmail(String e) {
        return (e == null || e.isBlank()) ? null : e.trim().toLowerCase(Locale.ROOT);
    }

    static Map<String, Object> err(int status, String message) {
        return Json.map("ok", false, "status", status, "error", message);
    }
}
