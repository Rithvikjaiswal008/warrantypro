package warrantypro;

import javax.crypto.*;
import javax.crypto.spec.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.KeySpec;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

public final class SecurityUtil {
    private static final SecureRandom RNG = new SecureRandom();
    private static final int PBKDF2_ITERS = 120_000;
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private static final Pattern EMAIL_RX = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
    private static final Pattern PHONE_RX = Pattern.compile("(?:\\+?91[\\s-]?)?[6-9]\\d{4}[\\s-]?\\d{5}|\\+?\\d{1,3}[\\s-]\\d{4,}[\\s-]\\d{4,}");
    private static final Pattern SERIAL_RX = Pattern.compile("(?i)(?:S/N|SN|Serial(?:\\s*No\\.?)?|IMEI)[\\s:#-]*[A-Z0-9-]{5,}");
    private static final Pattern KEY_RX = Pattern.compile("(?i)(?:sk-|re_|Bearer\\s+)[A-Za-z0-9_\\-\\.]{12,}");

    private SecurityUtil() {}

    public static String uuid() {
        return UUID.randomUUID().toString();
    }

    public static String randomToken(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] hmacSha256(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static String hmacSha256Hex(String secret, String message) {
        return toHex(hmacSha256(secret.getBytes(StandardCharsets.UTF_8), message.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    public static String hashPassword(String password) {
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("Password must be at least 8 characters");
        }
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] derived = pbkdf2(password, salt, PBKDF2_ITERS, 256);
        return "pbkdf2_sha256$" + PBKDF2_ITERS + "$" + Base64.getEncoder().encodeToString(salt)
                + "$" + Base64.getEncoder().encodeToString(derived);
    }

    public static boolean verifyPassword(String password, String stored) {
        if (password == null || stored == null) return false;
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !"pbkdf2_sha256".equals(parts[0])) return false;
        try {
            int iters = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(password, salt, iters, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations, int keyBits) {
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, keyBits);
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 failure", e);
        }
    }

    // AES-256-GCM encryption for TOTP secrets at rest
    public static String encryptSecret(String authSecret, String plaintext) {
        try {
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(("mfa:" + authSecret).getBytes(StandardCharsets.UTF_8));
            byte[] iv = new byte[12];
            RNG.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(iv) + "." + Base64.getEncoder().encodeToString(ct);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption error", e);
        }
    }

    public static String decryptSecret(String authSecret, String encoded) {
        try {
            String[] parts = encoded.split("\\.");
            if (parts.length != 2) throw new IllegalArgumentException("Malformed secret");
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(("mfa:" + authSecret).getBytes(StandardCharsets.UTF_8));
            byte[] iv = Base64.getDecoder().decode(parts[0]);
            byte[] ct = Base64.getDecoder().decode(parts[1]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Decryption error", e);
        }
    }

    // RFC 6238 TOTP MFA
    public static String generateTotpSecret() {
        byte[] bytes = new byte[20];
        RNG.nextBytes(bytes);
        return base32Encode(bytes);
    }

    public static String generateTotpCode(String base32Secret, long epochSeconds) {
        byte[] key = base32Decode(base32Secret);
        long counter = epochSeconds / 30L;
        byte[] msg = ByteBuffer.allocate(8).putLong(counter).array();
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(msg);
            int offset = hash[hash.length - 1] & 0x0F;
            int bin = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            int otp = bin % 1_000_000;
            return String.format("%06d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP error", e);
        }
    }

    public static boolean verifyTotp(String base32Secret, String code) {
        if (code == null || !code.matches("\\d{6}")) return false;
        long now = Instant.now().getEpochSecond();
        for (int delta = -1; delta <= 1; delta++) {
            String candidate = generateTotpCode(base32Secret, now + delta * 30L);
            if (constantTimeEquals(candidate, code)) return true;
        }
        return false;
    }

    public static String base32Encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0, bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                sb.append(BASE32_ALPHABET.charAt((buffer >> (bitsLeft - 5)) & 31));
                bitsLeft -= 5;
            }
        }
        if (bitsLeft > 0) {
            sb.append(BASE32_ALPHABET.charAt((buffer << (5 - bitsLeft)) & 31));
        }
        return sb.toString();
    }

    public static byte[] base32Decode(String base32) {
        String cleaned = base32.toUpperCase(Locale.ROOT).replaceAll("[^A-Z2-7]", "");
        ByteBuffer out = ByteBuffer.allocate(cleaned.length() * 5 / 8 + 1);
        int buffer = 0, bitsLeft = 0;
        for (int i = 0; i < cleaned.length(); i++) {
            int val = BASE32_ALPHABET.indexOf(cleaned.charAt(i));
            if (val < 0) continue;
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                out.put((byte) ((buffer >> (bitsLeft - 8)) & 0xFF));
                bitsLeft -= 8;
            }
        }
        return Arrays.copyOf(out.array(), out.position());
    }

    public static String redactPii(String input) {
        if (input == null || input.isEmpty()) return "";
        String s = KEY_RX.matcher(input).replaceAll("[REDACTED_KEY]");
        s = EMAIL_RX.matcher(s).replaceAll("[REDACTED_EMAIL]");
        s = PHONE_RX.matcher(s).replaceAll("[REDACTED_PHONE]");
        s = SERIAL_RX.matcher(s).replaceAll("[REDACTED_SERIAL]");
        return s;
    }

    public static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    public static boolean isSafeExternalUrl(String url) {
        if (url == null || url.isBlank()) return false;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("https://") || lower.startsWith("http://")
                || lower.startsWith("tel:") || lower.startsWith("mailto:");
    }

    public static String sanitizeFilename(String name) {
        if (name == null || name.isBlank()) return "document";
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replaceAll("[^A-Za-z0-9._-]", "_");
        if (base.length() > 120) base = base.substring(base.length() - 120);
        return base.isBlank() ? "document" : base;
    }

    public static String toHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    public static String anonBucket(String authSecret, String userId) {
        return hmacSha256Hex(authSecret, "bucket:" + userId).substring(0, 16);
    }
}
