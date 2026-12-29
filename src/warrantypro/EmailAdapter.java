package warrantypro;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

/**
 * Resend email delivery adapter + signed webhook verifier.
 * - Uses Idempotency-Key header when calling Resend API.
 * - Distinguishes queued / accepted / delivered / failed states strictly.
 * - Never pretends a live email was sent when EMAIL_ENABLED=false or API key is missing.
 */
public final class EmailAdapter {
    private final AppConfig config;
    private final SqliteDb db;
    private final HttpClient http;

    public record SendResult(String state, String providerMessageId, String error) {}

    public EmailAdapter(AppConfig config, SqliteDb db) {
        this.config = config;
        this.db = db;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public boolean isConfigured() {
        return config.isEmailConfigured();
    }

    public SendResult sendEmail(String toEmail, String subject, String htmlBody, String textBody, String idempotencyKey) {
        if (!isConfigured()) {
            return new SendResult("failed", null,
                    "Email provider not configured (EMAIL_ENABLED=false or missing RESEND_API_KEY / RESEND_FROM_EMAIL).");
        }
        try {
            String payload = Json.stringify(Json.map(
                    "from", config.resendFromEmail,
                    "to", List.of(toEmail),
                    "subject", subject,
                    "html", htmlBody,
                    "text", textBody
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.resend.com/emails"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + config.resendApiKey)
                    .header("Idempotency-Key", idempotencyKey)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                Map<String, Object> parsed = Json.parseObject(resp.body());
                String msgId = Json.strVal(parsed, "id");
                // Resend 2xx means ACCEPTED for sending, NOT yet delivered (webhook confirms delivered)
                return new SendResult("accepted", msgId, null);
            }
            return new SendResult("failed", null, "Provider HTTP " + resp.statusCode());
        } catch (Exception e) {
            return new SendResult("failed", null, "Transport error: " + e.getClass().getSimpleName());
        }
    }

    /**
     * Verifies HMAC-SHA256 webhook signature with timestamp tolerance (replay guard).
     * Supports standard header format: X-WP-Signature (or svix-id / svix-timestamp / svix-signature).
     */
    public boolean verifyWebhookSignature(String rawBody, String timestampHeader, String signatureHeader) {
        if (config.resendWebhookSecret.isBlank()) return false;
        if (timestampHeader == null || signatureHeader == null || rawBody == null) return false;
        try {
            long ts = Long.parseLong(timestampHeader.trim());
            long now = Instant.now().getEpochSecond();
            if (Math.abs(now - ts) > 300) {
                return false; // Replay window exceeded (5 min)
            }
            String signedPayload = timestampHeader.trim() + "." + rawBody;
            String expectedHex = SecurityUtil.hmacSha256Hex(config.resendWebhookSecret, signedPayload);
            String provided = signatureHeader.trim();
            if (provided.startsWith("sha256=")) provided = provided.substring(7);
            return SecurityUtil.constantTimeEquals(expectedHex, provided.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            return false;
        }
    }

    public Map<String, Object> processWebhookEvent(String rawBody, String eventIdHeader, String tsHeader, String sigHeader) {
        boolean sigValid = verifyWebhookSignature(rawBody, tsHeader, sigHeader);
        if (!sigValid) {
            return Json.map("ok", false, "error", "Invalid or expired webhook signature", "status", 401);
        }
        Map<String, Object> event = Json.parseObject(rawBody);
        String eventId = eventIdHeader != null && !eventIdHeader.isBlank()
                ? eventIdHeader : Json.strVal(event, "event_id");
        if (eventId == null || eventId.isBlank()) {
            return Json.map("ok", false, "error", "Missing event ID", "status", 400);
        }
        // Dedup replay via provider_events UNIQUE event_id
        String eventType = Json.strOrEmpty(event, "type");
        Map<String, Object> data = event.get("data") instanceof Map<?, ?> m
                ? castMap(m) : Map.of();
        String providerMsgId = Json.strVal(data, "email_id");
        try {
            db.exec("INSERT INTO provider_events (id, provider, event_id, event_type, provider_message_id, signature_valid, payload_redacted, processed_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", 'resend', "
                    + SqliteDb.sqlText(eventId) + ", "
                    + SqliteDb.sqlText(eventType) + ", "
                    + SqliteDb.sqlText(providerMsgId) + ", 1, "
                    + SqliteDb.sqlText(Json.stringify(Json.map("type", eventType, "email_id", providerMsgId))) + ", "
                    + SqliteDb.sqlText(DateService.nowIso()) + ");");
        } catch (SqliteDb.DbException e) {
            if (e.isUniqueConstraint()) {
                return Json.map("ok", true, "deduplicated", true, "status", 200);
            }
            throw e;
        }

        if (providerMsgId != null) {
            String newState = switch (eventType) {
                case "email.delivered" -> "delivered";
                case "email.bounced", "email.failed", "email.complained" -> "failed";
                case "email.sent" -> "accepted";
                default -> null;
            };
            if (newState != null) {
                db.exec("UPDATE delivery_attempts SET state = " + SqliteDb.sqlText(newState)
                        + ", updated_at = " + SqliteDb.sqlText(DateService.nowIso())
                        + " WHERE provider_message_id = " + SqliteDb.sqlText(providerMsgId) + ";");
            }
        }
        return Json.map("ok", true, "deduplicated", false, "status", 200);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    public static String signForTest(String secret, long timestamp, String rawBody) {
        return "sha256=" + SecurityUtil.hmacSha256Hex(secret, timestamp + "." + rawBody);
    }

    public static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
