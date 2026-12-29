package warrantypro;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Real SMS delivery adapter supporting Twilio REST API & MSG91 (India DLT templates).
 * Never fakes carrier delivery when credentials are absent — caller records honest failure/sandbox capture.
 */
public final class SmsAdapter {
    private final AppConfig config;
    private final HttpClient http;

    public record SmsResult(String state, String providerMessageId, String error) {}

    public SmsAdapter(AppConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public boolean isConfigured() {
        return config.isSmsConfigured();
    }

    public SmsResult sendSms(String toPhoneE164, String bodyText, String idempotencyKey) {
        if (toPhoneE164 == null || toPhoneE164.isBlank()) {
            return new SmsResult("failed", null, "No phone number saved on profile.");
        }
        if (!isConfigured()) {
            return new SmsResult("failed", null,
                    "SMS provider not configured (set SMS_ENABLED=true and Twilio or MSG91 credentials in .env).");
        }
        if ("msg91".equalsIgnoreCase(config.smsProvider)) {
            return sendMsg91(toPhoneE164, bodyText);
        }
        return sendTwilio(toPhoneE164, bodyText);
    }

    private SmsResult sendTwilio(String toPhone, String bodyText) {
        try {
            String url = "https://api.twilio.com/2010-04-01/Accounts/"
                    + URLEncoder.encode(config.twilioAccountSid, StandardCharsets.UTF_8) + "/Messages.json";
            String form = "To=" + URLEncoder.encode(toPhone, StandardCharsets.UTF_8)
                    + "&From=" + URLEncoder.encode(config.twilioFromNumber, StandardCharsets.UTF_8)
                    + "&Body=" + URLEncoder.encode(bodyText, StandardCharsets.UTF_8);
            String basic = Base64.getEncoder().encodeToString(
                    (config.twilioAccountSid + ":" + config.twilioAuthToken).getBytes(StandardCharsets.UTF_8));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Basic " + basic)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                Map<String, Object> m = Json.parseObject(resp.body());
                return new SmsResult("accepted", Json.strVal(m, "sid"), null);
            }
            return new SmsResult("failed", null, "Twilio HTTP " + resp.statusCode());
        } catch (Exception e) {
            return new SmsResult("failed", null, "Twilio transport error: " + e.getClass().getSimpleName());
        }
    }

    private SmsResult sendMsg91(String toPhone, String bodyText) {
        try {
            String digits = toPhone.replaceAll("[^0-9]", "");
            String payload = Json.stringify(Json.map(
                    "template_id", config.msg91TemplateId,
                    "short_url", "0",
                    "recipients", List.of(Json.map("mobiles", digits, "message", bodyText))
            ));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://control.msg91.com/api/v5/flow/"))
                    .timeout(Duration.ofSeconds(15))
                    .header("authkey", config.msg91AuthKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                Map<String, Object> m = Json.parseObject(resp.body());
                return new SmsResult("accepted", Json.strVal(m, "request_id"), null);
            }
            return new SmsResult("failed", null, "MSG91 HTTP " + resp.statusCode());
        } catch (Exception e) {
            return new SmsResult("failed", null, "MSG91 transport error: " + e.getClass().getSimpleName());
        }
    }
}
