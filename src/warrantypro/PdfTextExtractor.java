package warrantypro;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.zip.InflaterInputStream;

/**
 * Pure-Java selectable PDF text extractor.
 * Extracts text from uncompressed and FlateDecode PDF content streams while tracking page numbers.
 * Does NOT fabricate text for image-only/scanned PDFs — returns empty page text so OCR worker takes over.
 */
public final class PdfTextExtractor {
    private static final Pattern STREAM_RX = Pattern.compile("stream\\r?\\n");

    private PdfTextExtractor() {}

    public record PageText(int page, String text) {}

    public static List<PageText> extract(byte[] pdfBytes) {
        List<PageText> pages = new ArrayList<>();
        if (pdfBytes == null || pdfBytes.length < 8) return pages;

        String latin = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        int pageNum = 0;
        int searchFrom = 0;
        Matcher m = STREAM_RX.matcher(latin);

        while (m.find(searchFrom)) {
            int streamStart = m.end();
            int endIdx = latin.indexOf("endstream", streamStart);
            if (endIdx < 0) break;
            searchFrom = endIdx + 9;

            // Trim trailing CRLF/LF before endstream
            int streamEnd = endIdx;
            if (streamEnd > streamStart && latin.charAt(streamEnd - 1) == '\n') streamEnd--;
            if (streamEnd > streamStart && latin.charAt(streamEnd - 1) == '\r') streamEnd--;
            if (streamEnd <= streamStart) continue;

            // Check dictionary header immediately preceding stream keyword
            int dictStart = Math.max(0, m.start() - 600);
            String dict = latin.substring(dictStart, m.start());
            if (dict.contains("/Subtype /Image") || dict.contains("/Subtype/Image")) continue;

            byte[] rawStream = Arrays.copyOfRange(pdfBytes, streamStart, streamEnd);
            byte[] decoded = dict.contains("FlateDecode") ? inflateSafe(rawStream) : rawStream;
            if (decoded == null || decoded.length == 0) continue;

            String content = new String(decoded, StandardCharsets.ISO_8859_1);
            if (!content.contains("Tj") && !content.contains("TJ") && !content.contains("BT")) continue;

            String extracted = extractTextOperators(content).trim();
            if (!extracted.isEmpty()) {
                pageNum++;
                pages.add(new PageText(pageNum, extracted));
            }
        }
        return pages;
    }

    private static byte[] inflateSafe(byte[] compressed) {
        try (InflaterInputStream iis = new InflaterInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = iis.read(buf)) >= 0) {
                total += n;
                if (total > 2 * 1024 * 1024) break; // Guard against zip bombs
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractTextOperators(String content) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        int len = content.length();
        while (i < len) {
            char c = content.charAt(i);
            if (c == '(') {
                // Parse PDF literal string with balanced parens and escapes
                int[] next = new int[1];
                String str = parseLiteralString(content, i, next);
                i = next[0];
                // Peek if followed by Tj / ' / " or inside TJ array
                if (!str.isEmpty()) {
                    sb.append(str);
                }
            } else if (c == '<' && i + 1 < len && content.charAt(i + 1) != '<') {
                int close = content.indexOf('>', i + 1);
                if (close > i + 1 && close - i < 2000) {
                    String hex = content.substring(i + 1, close).replaceAll("\\s+", "");
                    if (hex.matches("[0-9A-Fa-f]+")) {
                        sb.append(decodeHexString(hex));
                    }
                    i = close + 1;
                } else {
                    i++;
                }
            } else if (c == 'T' && i + 1 < len) {
                char n = content.charAt(i + 1);
                if (n == 'd' || n == 'D' || n == '*' || n == 'j' || n == 'J') {
                    if (n == '*' || n == 'd' || n == 'D') {
                        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
                    } else if (n == 'j' || n == 'J') {
                        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ' && sb.charAt(sb.length() - 1) != '\n') {
                            sb.append(' ');
                        }
                    }
                    i += 2;
                } else {
                    i++;
                }
            } else if (c == 'E' && i + 1 < len && content.charAt(i + 1) == 'T') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
                i += 2;
            } else if (c == ']' && i + 1 < len && content.charAt(i + 1) == 'T') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ' && sb.charAt(sb.length() - 1) != '\n') {
                    sb.append(' ');
                }
                i++;
            } else {
                i++;
            }
        }
        return sb.toString()
                .replaceAll("[ \\t]+\\n", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .replaceAll("[ \\t]{2,}", " ")
                .trim();
    }

    private static String parseLiteralString(String s, int start, int[] nextPos) {
        StringBuilder out = new StringBuilder();
        int i = start + 1;
        int depth = 1;
        while (i < s.length() && depth > 0) {
            char c = s.charAt(i++);
            if (c == '\\' && i < s.length()) {
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case '(', ')', '\\' -> out.append(e);
                    case '\r', '\n' -> { /* line continuation */ }
                    default -> {
                        if (e >= '0' && e <= '7') {
                            StringBuilder oct = new StringBuilder().append(e);
                            for (int k = 0; k < 2 && i < s.length(); k++) {
                                char d = s.charAt(i);
                                if (d >= '0' && d <= '7') { oct.append(d); i++; } else break;
                            }
                            out.append((char) Integer.parseInt(oct.toString(), 8));
                        } else {
                            out.append(e);
                        }
                    }
                }
            } else if (c == '(') {
                depth++;
                out.append(c);
            } else if (c == ')') {
                depth--;
                if (depth > 0) out.append(c);
            } else {
                out.append(c);
            }
        }
        nextPos[0] = i;
        return out.toString();
    }

    private static String decodeHexString(String hex) {
        if (hex.length() % 2 == 1) hex = hex + "0";
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        }
        return new String(b, StandardCharsets.ISO_8859_1);
    }
}
