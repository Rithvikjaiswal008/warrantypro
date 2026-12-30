package warrantypro;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public final class AppConfig {
    public final String appEnv;
    public final String appBaseUrl;
    public final String host;
    public final int port;
    public final String defaultRegion;
    public final String defaultLocale;
    public final String defaultCurrency;
    public final String defaultTimezone;
    public final boolean cookieSecure;
    public final int sessionTtlHours;
    public final boolean trustProxyHeaders;

    public final String sqliteDbPath;
    public final String storageLocalRoot;
    public final long maxUploadBytes;
    public final int maxPdfPages;

    public final String authSecret;
    public final boolean googleOauthEnabled;

    // OpenLLM
    public final String llmProvider;
    public final String llmBaseUrl;
    public final String llmApiKey;
    public final String llmModel;
    public final int llmTimeoutMs;
    public final boolean aiEnabled;
    public final int aiDailyQuotaPerUser;
    public final int aiMaxInputChars;
    public final double aiCostPer1kInputUsd;
    public final double aiCostPer1kOutputUsd;

    // OCR
    public final String ocrTesseractPath;
    public final String ocrPdftoppmPath;
    public final String ocrPdftotextPath;
    public final String ocrVisionScriptPath;
    public final boolean ocrEnabled;
    public final int ocrTimeoutMs;
    public final int workerPollSeconds;

    // Email (Resend)
    public final boolean emailEnabled;
    public final String resendApiKey;
    public final String resendFromEmail;
    public final String resendWebhookSecret;
    public final String supportContactEmail;

    // SMS (Twilio / MSG91 India)
    public final String smsProvider;
    public final String twilioAccountSid;
    public final String twilioAuthToken;
    public final String twilioFromNumber;
    public final String msg91AuthKey;
    public final String msg91TemplateId;

    // WhatsApp (Meta Cloud API)
    public final String whatsappApiToken;
    public final String whatsappPhoneNumberId;
    public final String whatsappTemplateName;

    // Extra channels & gates
    public final boolean pushEnabled;
    public final boolean smsEnabled;
    public final boolean whatsappEnabled;
    public final boolean partnersEnabled;
    public final boolean partnerSandboxMode;
    public final boolean communityEnabled;
    public final boolean publicPricingEnabled;
    public final boolean enableDemoAccount;
    public final Set<String> opsAllowedEmails;

    private AppConfig(Map<String, String> env) {
        this.appEnv = get(env, "APP_ENV", "development");
        this.host = get(env, "HOST", "production".equalsIgnoreCase(appEnv) ? "0.0.0.0" : "127.0.0.1");
        this.port = getInt(env, "PORT", 8080);
        this.appBaseUrl = trimSlash(get(env, "APP_BASE_URL", "http://localhost:" + port));
        this.defaultRegion = get(env, "DEFAULT_REGION", "IN");
        this.defaultLocale = get(env, "DEFAULT_LOCALE", "en-IN");
        this.defaultCurrency = get(env, "DEFAULT_CURRENCY", "INR");
        this.defaultTimezone = DateService.validZoneOrDefault(get(env, "DEFAULT_TIMEZONE", "Asia/Kolkata"));
        this.cookieSecure = getBool(env, "COOKIE_SECURE", "production".equalsIgnoreCase(appEnv));
        this.sessionTtlHours = getInt(env, "SESSION_TTL_HOURS", 168);
        this.trustProxyHeaders = getBool(env, "TRUST_PROXY_HEADERS", false);

        this.sqliteDbPath = get(env, "SQLITE_DB_PATH", "./data/warrantypro.db");
        this.storageLocalRoot = get(env, "STORAGE_LOCAL_ROOT", "./data");
        this.maxUploadBytes = getLong(env, "MAX_UPLOAD_BYTES", 20L * 1024L * 1024L);
        this.maxPdfPages = getInt(env, "MAX_PDF_PAGES", 25);

        this.authSecret = resolveAuthSecret(env, this.storageLocalRoot, this.appEnv);
        this.googleOauthEnabled = getBool(env, "GOOGLE_OAUTH_ENABLED", false)
                && !get(env, "GOOGLE_CLIENT_ID", "").isBlank();

        this.llmProvider = get(env, "LLM_PROVIDER", "openllm");
        this.llmBaseUrl = trimSlash(get(env, "LLM_BASE_URL", ""));
        this.llmApiKey = get(env, "LLM_API_KEY", "");
        this.llmModel = get(env, "LLM_MODEL", "");
        this.llmTimeoutMs = getInt(env, "LLM_TIMEOUT_MS", 20000);
        this.aiEnabled = getBool(env, "AI_ENABLED", false);
        this.aiDailyQuotaPerUser = getInt(env, "AI_DAILY_QUOTA_PER_USER", 30);
        this.aiMaxInputChars = getInt(env, "AI_MAX_INPUT_CHARS", 16000);
        this.aiCostPer1kInputUsd = getDouble(env, "AI_EST_COST_PER_1K_INPUT_USD", 0.0);
        this.aiCostPer1kOutputUsd = getDouble(env, "AI_EST_COST_PER_1K_OUTPUT_USD", 0.0);

        this.ocrTesseractPath = detectBinary(get(env, "OCR_TESSERACT_PATH", ""), "tesseract");
        this.ocrPdftoppmPath = detectBinary(get(env, "OCR_PDFTOPPM_PATH", ""), "pdftoppm");
        this.ocrPdftotextPath = detectBinary(get(env, "OCR_PDFTOTEXT_PATH", ""), "pdftotext");
        this.ocrVisionScriptPath = detectVisionScript();
        this.ocrEnabled = getBool(env, "OCR_ENABLED", true);
        this.ocrTimeoutMs = getInt(env, "OCR_TIMEOUT_MS", 60000);
        this.workerPollSeconds = getInt(env, "WORKER_POLL_INTERVAL_SECONDS", 30);

        this.emailEnabled = getBool(env, "EMAIL_ENABLED", false);
        this.resendApiKey = get(env, "RESEND_API_KEY", "");
        this.resendFromEmail = get(env, "RESEND_FROM_EMAIL", "");
        this.resendWebhookSecret = get(env, "RESEND_WEBHOOK_SECRET", "");
        this.supportContactEmail = get(env, "SUPPORT_CONTACT_EMAIL", "");

        this.smsProvider = get(env, "SMS_PROVIDER", "twilio");
        this.twilioAccountSid = get(env, "TWILIO_ACCOUNT_SID", "");
        this.twilioAuthToken = get(env, "TWILIO_AUTH_TOKEN", "");
        this.twilioFromNumber = get(env, "TWILIO_FROM_NUMBER", "");
        this.msg91AuthKey = get(env, "MSG91_AUTH_KEY", "");
        this.msg91TemplateId = get(env, "MSG91_TEMPLATE_ID", "");

        this.whatsappApiToken = get(env, "WHATSAPP_API_TOKEN", "");
        this.whatsappPhoneNumberId = get(env, "WHATSAPP_PHONE_NUMBER_ID", "");
        this.whatsappTemplateName = get(env, "WHATSAPP_TEMPLATE_NAME", "");

        this.pushEnabled = getBool(env, "PUSH_ENABLED", false);
        this.smsEnabled = getBool(env, "SMS_ENABLED", false);
        this.whatsappEnabled = getBool(env, "WHATSAPP_ENABLED", false);
        this.partnersEnabled = getBool(env, "PARTNERS_ENABLED", false);
        this.partnerSandboxMode = getBool(env, "PARTNER_SANDBOX_MODE", true);
        this.communityEnabled = getBool(env, "COMMUNITY_ENABLED", false);
        this.publicPricingEnabled = getBool(env, "PUBLIC_PRICING_ENABLED", false);
        this.enableDemoAccount = getBool(env, "ENABLE_DEMO_ACCOUNT", false);

        Set<String> ops = new HashSet<>();
        for (String s : get(env, "OPS_ALLOWED_EMAILS", "").split(",")) {
            String trimmed = s.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) ops.add(trimmed);
        }
        this.opsAllowedEmails = Collections.unmodifiableSet(ops);
    }

    public boolean isAiConfigured() {
        return aiEnabled && !llmBaseUrl.isBlank() && !llmApiKey.isBlank() && !llmModel.isBlank();
    }

    public boolean isEmailConfigured() {
        return emailEnabled && !resendApiKey.isBlank() && !resendFromEmail.isBlank();
    }

    public boolean isTesseractAvailable() {
        return ocrEnabled && !ocrTesseractPath.isBlank() && Files.isExecutable(Path.of(ocrTesseractPath));
    }

    public boolean isPdftotextAvailable() {
        return ocrEnabled && !ocrPdftotextPath.isBlank() && Files.isExecutable(Path.of(ocrPdftotextPath));
    }

    public boolean isVisionOcrAvailable() {
        return ocrEnabled && !ocrVisionScriptPath.isBlank()
                && Files.isExecutable(Path.of("/usr/bin/osascript"))
                && Files.isRegularFile(Path.of(ocrVisionScriptPath));
    }

    public boolean isAnyImageOcrAvailable() {
        return isTesseractAvailable() || isVisionOcrAvailable();
    }

    public boolean isSmsConfigured() {
        if (!smsEnabled) return false;
        if ("msg91".equalsIgnoreCase(smsProvider)) {
            return !msg91AuthKey.isBlank() && !msg91TemplateId.isBlank();
        }
        return !twilioAccountSid.isBlank() && !twilioAuthToken.isBlank() && !twilioFromNumber.isBlank();
    }

    public boolean isWhatsAppConfigured() {
        return whatsappEnabled && !whatsappApiToken.isBlank() && !whatsappPhoneNumberId.isBlank();
    }

    private static String detectVisionScript() {
        if (!Files.isExecutable(Path.of("/usr/bin/osascript"))) return "";
        Path p = Path.of("scripts/macos_vision_ocr.js").toAbsolutePath().normalize();
        return Files.isRegularFile(p) ? p.toString() : "";
    }

    public static AppConfig load() {
        return loadWithOverrides(Map.of());
    }

    public static AppConfig loadWithOverrides(Map<String, String> overrides) {
        Map<String, String> merged = new HashMap<>();
        Path envFile = Path.of(".env");
        if (Files.exists(envFile)) {
            try {
                for (String line : Files.readAllLines(envFile)) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    int eq = trimmed.indexOf('=');
                    if (eq <= 0) continue;
                    String k = trimmed.substring(0, eq).trim();
                    String v = trimmed.substring(eq + 1).trim();
                    if ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'"))) {
                        if (v.length() >= 2) v = v.substring(1, v.length() - 1);
                    }
                    merged.put(k, v);
                }
            } catch (IOException ignored) {}
        }
        merged.putAll(System.getenv());
        merged.putAll(overrides);
        return new AppConfig(merged);
    }

    private static String resolveAuthSecret(Map<String, String> env, String storageRoot, String appEnv) {
        String configured = get(env, "AUTH_SECRET", "");
        if (!configured.isBlank() && configured.length() >= 24) return configured;
        if ("production".equalsIgnoreCase(appEnv)) {
            throw new IllegalStateException("AUTH_SECRET (>=24 chars) is required in production");
        }
        try {
            Path secretFile = Path.of(storageRoot, ".dev_auth_secret");
            if (Files.exists(secretFile)) {
                String existing = Files.readString(secretFile).trim();
                if (existing.length() >= 32) return existing;
            }
            Files.createDirectories(secretFile.getParent());
            String generated = SecurityUtil.randomToken(32);
            Files.writeString(secretFile, generated);
            try {
                secretFile.toFile().setReadable(false, false);
                secretFile.toFile().setReadable(true, true);
                secretFile.toFile().setWritable(false, false);
                secretFile.toFile().setWritable(true, true);
            } catch (Exception ignored) {}
            return generated;
        } catch (IOException e) {
            return SecurityUtil.randomToken(32);
        }
    }

    private static String detectBinary(String configured, String name) {
        if (!configured.isBlank()) return configured;
        for (String dir : List.of("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin")) {
            Path candidate = Path.of(dir, name);
            if (Files.isExecutable(candidate)) return candidate.toString();
        }
        return "";
    }

    private static String get(Map<String, String> m, String k, String def) {
        String v = m.get(k);
        return v == null ? def : v.trim();
    }
    private static boolean getBool(Map<String, String> m, String k, boolean def) {
        String v = m.get(k);
        if (v == null || v.isBlank()) return def;
        return "true".equalsIgnoreCase(v.trim()) || "1".equals(v.trim()) || "yes".equalsIgnoreCase(v.trim());
    }
    private static int getInt(Map<String, String> m, String k, int def) {
        try {
            String v = m.get(k);
            return (v == null || v.isBlank()) ? def : Integer.parseInt(v.trim());
        } catch (NumberFormatException e) { return def; }
    }
    private static long getLong(Map<String, String> m, String k, long def) {
        try {
            String v = m.get(k);
            return (v == null || v.isBlank()) ? def : Long.parseLong(v.trim());
        } catch (NumberFormatException e) { return def; }
    }
    private static double getDouble(Map<String, String> m, String k, double def) {
        try {
            String v = m.get(k);
            return (v == null || v.isBlank()) ? def : Double.parseDouble(v.trim());
        } catch (NumberFormatException e) { return def; }
    }
    private static String trimSlash(String s) {
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
