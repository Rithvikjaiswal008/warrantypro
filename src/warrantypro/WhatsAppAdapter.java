package warrantypro;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Real Meta WhatsApp Cloud API adapter.
 * - Sends template or text messages via Graph API v21.0 when WHATSAPP_ENABLED=true and credentials exist.
 * - Never fakes live WhatsApp delivery when credentials are absent.
 * - Also generates a safe `https://wa.me/...` deep link for one-click WhatsApp preview/send on user devices.
 */
public final class WhatsAppAdapter {
    private final AppConfig config;
    private final HttpClient http;

    public record WhatsAppResult(String state, String providerMessageId, String error) {}

    public WhatsAppAdapter(AppConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public boolean isConfigured() {
        return config.isWhatsAppConfigured();
    }

    public WhatsAppResult sendMessage(String toPhoneE164, String bodyText) {
        String digits = toPhoneE164 == null ? "" : toPhoneE164.replaceAll("[^0-9]", "");
        if (digits.length() < 10) {
            return new WhatsAppResult("failed", null, "Add a valid phone/WhatsApp number (with country code, e.g. +919876543210) in Settings.");
        }
        if (!isConfigured()) {
            return new WhatsAppResult("failed", null,
                    "WhatsApp Cloud API not configured (set WHATSAPP_ENABLED=true, WHATSAPP_API_TOKEN, and WHATSAPP_PHONE_NUMBER_ID in .env).");
        }
        try {
            String url = "https://graph.facebook.com/v21.0/" + URLEncoder.encode(config.whatsappPhoneNumberId, StandardCharsets.UTF_8) + "/messages";
            Map<String, Object> payload;
            if (!config.whatsappTemplateName.isBlank()) {
                payload = Json.map(
                        "messaging_product", "whatsapp",
                        "to", digits,
                        "type", "template",
                        "template", Json.map(
                                "name", config.whatsappTemplateName,
                                "language", Json.map("code", "en"),
                                "components", List.of(Json.map(
                                        "type", "body",
                                        "parameters", List.of(Json.map("type", "text", "text", clip(bodyText, 900)))
                                ))
                        )
                );
            } else {
                payload = Json.map(
                        "messaging_product", "whatsapp",
                        "to", digits,
                        "type", "text",
                        "text", Json.map("body", clip(bodyText, 1500))
                );
            }
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + config.whatsappApiToken)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(payload)))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                Map<String, Object> root = Json.parseObject(resp.body());
                String msgId = null;
                if (root.get("messages") instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?, ?> m) {
                    Object id = m.get("id");
                    if (id != null) msgId = String.valueOf(id);
                }
                return new WhatsAppResult("accepted", msgId, null);
            }
            return new WhatsAppResult("failed", null, "WhatsApp API HTTP " + resp.statusCode());
        } catch (Exception e) {
            return new WhatsAppResult("failed", null, "WhatsApp transport error: " + e.getClass().getSimpleName());
        }
    }

    public static String buildWaMeLink(String phone, String text) {
        String digits = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        String encoded = URLEncoder.encode(text == null ? "" : text, StandardCharsets.UTF_8);
        return digits.length() >= 10
                ? "https://wa.me/" + digits + "?text=" + encoded
                : "https://wa.me/?text=" + encoded;
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
