package warrantypro;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public final class FileValidator {
    private static final Pattern PAGE_MARKER = Pattern.compile("/Type\\s*/Page\\b(?!s)");
    private static final Pattern DANGEROUS_PDF = Pattern.compile("/(JavaScript|JS|Launch|OpenAction|AA|RichMedia)\\b");

    private final Path quarantineRoot;
    private final Path vaultRoot;
    private final long maxBytes;
    private final int maxPdfPages;

    public record ValidationResult(
            boolean accepted,
            String mimeType,
            String sha256,
            Integer pageCount,
            String scanStatus,   // clean | rejected
            String notes
    ) {}

    public FileValidator(String storageRoot, long maxBytes, int maxPdfPages) {
        Path root = Path.of(storageRoot).toAbsolutePath().normalize();
        this.quarantineRoot = root.resolve("quarantine");
        this.vaultRoot = root.resolve("vault");
        this.maxBytes = maxBytes;
        this.maxPdfPages = maxPdfPages;
        try {
            Files.createDirectories(quarantineRoot);
            Files.createDirectories(vaultRoot);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot initialize storage directories", e);
        }
    }

    public ValidationResult validate(byte[] data, String originalFilename) {
        if (data == null || data.length == 0) {
            return new ValidationResult(false, "", "", null, "rejected", "File is empty.");
        }
        if (data.length > maxBytes) {
            return new ValidationResult(false, "", "", null, "rejected",
                    "File exceeds maximum allowed size of " + (maxBytes / (1024 * 1024)) + " MB.");
        }

        String sha256 = SecurityUtil.sha256Hex(data);
        String mime = detectMagicMime(data);
        if (mime == null) {
            return new ValidationResult(false, "application/octet-stream", sha256, null, "rejected",
                    "Unsupported file type. Upload a valid JPG, PNG, WEBP, or PDF file (signature mismatch rejected).");
        }

        // Cross-check extension matches content to avoid disguised executables
        String lower = originalFilename == null ? "" : originalFilename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".svg")
                || lower.endsWith(".js") || lower.endsWith(".exe") || lower.endsWith(".sh")) {
            return new ValidationResult(false, mime, sha256, null, "rejected",
                    "Potentially unsafe file extension rejected.");
        }

        Integer pageCount = 1;
        String notes = "Magic-byte signature verified.";
        if ("application/pdf".equals(mime)) {
            String ascii = new String(data, StandardCharsets.ISO_8859_1);
            if (!ascii.contains("%%EOF") && !ascii.contains("endobj")) {
                return new ValidationResult(false, mime, sha256, null, "rejected",
                        "PDF file appears truncated or unreadable.");
            }
            if (DANGEROUS_PDF.matcher(ascii).find()) {
                return new ValidationResult(false, mime, sha256, null, "rejected",
                        "PDF contains active scripts or launch actions and was rejected for safety.");
            }
            int pages = countPdfPages(ascii);
            if (pages > maxPdfPages) {
                return new ValidationResult(false, mime, sha256, pages, "rejected",
                        "PDF has " + pages + " pages, exceeding the limit of " + maxPdfPages + " pages.");
            }
            pageCount = Math.max(1, pages);
            notes = "PDF signature verified (" + pageCount + (pageCount == 1 ? " page" : " pages") + ", active-content check passed).";
        } else if ("image/png".equals(mime) && data.length < 33) {
            return new ValidationResult(false, mime, sha256, null, "rejected", "PNG image is truncated.");
        } else if ("image/jpeg".equals(mime) && data.length < 16) {
            return new ValidationResult(false, mime, sha256, null, "rejected", "JPEG image is truncated.");
        } else if ("image/webp".equals(mime) && data.length < 16) {
            return new ValidationResult(false, mime, sha256, null, "rejected", "WEBP image is truncated.");
        }

        return new ValidationResult(true, mime, sha256, pageCount, "clean", notes);
    }

    public static String detectMagicMime(byte[] data) {
        if (data.length >= 4 && data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F') {
            return "application/pdf";
        }
        if (data.length >= 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47
                && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A) {
            return "image/png";
        }
        if (data.length >= 3
                && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (data.length >= 12
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private int countPdfPages(String ascii) {
        Matcher m = PAGE_MARKER.matcher(ascii);
        int count = 0;
        while (m.find()) count++;
        if (count > 0) return count;
        Matcher countM = Pattern.compile("/Count\\s+(\\d+)").matcher(ascii);
        int max = 1;
        while (countM.find()) {
            try { max = Math.max(max, Integer.parseInt(countM.group(1))); } catch (NumberFormatException ignored) {}
        }
        return max;
    }

    public Path writeQuarantine(String objectKey, byte[] data) throws IOException {
        Path dest = safeResolve(quarantineRoot, objectKey);
        Files.createDirectories(dest.getParent());
        Files.write(dest, data);
        return dest;
    }

    public Path promoteToVault(String objectKey) throws IOException {
        Path src = safeResolve(quarantineRoot, objectKey);
        Path dst = safeResolve(vaultRoot, objectKey);
        Files.createDirectories(dst.getParent());
        Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        return dst;
    }

    public byte[] readObject(String area, String objectKey) throws IOException {
        Path root = "quarantine".equals(area) ? quarantineRoot : vaultRoot;
        Path p = safeResolve(root, objectKey);
        if (!Files.exists(p)) return null;
        return Files.readAllBytes(p);
    }

    public Path getObjectPath(String area, String objectKey) {
        Path root = "quarantine".equals(area) ? quarantineRoot : vaultRoot;
        return safeResolve(root, objectKey);
    }

    public void deleteObject(String objectKey) {
        for (Path root : List.of(quarantineRoot, vaultRoot)) {
            try {
                Path p = safeResolve(root, objectKey);
                Files.deleteIfExists(p);
            } catch (Exception ignored) {}
        }
    }

    private Path safeResolve(Path root, String key) {
        if (key == null || key.isBlank() || key.contains("..") || key.startsWith("/")) {
            throw new SecurityException("Invalid object key");
        }
        Path resolved = root.resolve(key).normalize();
        if (!resolved.startsWith(root)) {
            throw new SecurityException("Path traversal blocked");
        }
        return resolved;
    }
}
