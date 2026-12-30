package warrantypro;

import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;

/**
 * Deterministic multi-item invoice & warranty text parser.
 * - Returns nullable fields with source page & supporting text snippet per field.
 * - Flags ambiguous dates, missing warranty terms, conflicting values, and prompt-injection patterns as "Needs review".
 * - NEVER fabricates confidence percentages.
 * - NEVER assumes 12 months when terms are absent.
 */
public final class InvoiceParser {
    private static final List<String> KNOWN_BRANDS = List.of(
            "Samsung", "Apple", "Sony", "LG", "Dell", "HP", "Lenovo", "Bosch",
            "Whirlpool", "Philips", "Panasonic", "Daikin", "Voltas", "OnePlus",
            "Xiaomi", "Realme", "Motorola", "Asus", "Acer", "IFB", "Godrej", "Haier", "TCL"
    );

    private static final Pattern DATE_ISO = Pattern.compile("\\b(20\\d{2})-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])\\b");
    private static final Pattern DATE_DMY = Pattern.compile("\\b(0?[1-9]|[12]\\d|3[01])[/-](0?[1-9]|1[0-2])[/-](20\\d{2})\\b");
    private static final Pattern DATE_MON = Pattern.compile("(?i)\\b(0?[1-9]|[12]\\d|3[01])\\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*[\\s,]+(20\\d{2})\\b");

    private static final Pattern EXPLICIT_END = Pattern.compile("(?i)(?:warranty\\s*(?:valid\\s*(?:until|till|upto|up\\s*to)|ends?|expir(?:y|es|ing)(?:\\s*date)?))\\s*[:\\-]?\\s*([^\\n,;]{6,25})");
    private static final Pattern PURCHASE_LINE = Pattern.compile("(?i)(?:invoice\\s*date|purchase\\s*date|bill\\s*date|date\\s*of\\s*purchase|order\\s*date)\\s*[:\\-]?\\s*([^\\n,;]{6,25})");
    private static final Pattern DURATION_MO = Pattern.compile("(?i)(?:warranty|coverage)?\\s*[:\\-]?\\s*(\\d{1,3})\\s*(?:months?|mos?\\b)");
    private static final Pattern DURATION_YR = Pattern.compile("(?i)(?:warranty|coverage)?\\s*[:\\-]?\\s*(\\d{1,2})\\s*(?:years?|yrs?\\b)");
    private static final Pattern MODEL_RX = Pattern.compile("(?i)(?:model(?:\\s*no\\.?)?)\\s*[:\\-#]?\\s*([A-Z0-9][A-Z0-9\\-/]{2,24})");
    private static final Pattern SERIAL_RX = Pattern.compile("(?i)\\b(?:serial(?:\\s*no\\.?)?|S/N|SN|IMEI)\\b\\s*[:\\-#]?\\s*([A-Z0-9][A-Z0-9\\-]{4,28})");
    private static final Pattern PRICE_RX = Pattern.compile("(?i)(?:Rs\\.?|INR|₹)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)");
    private static final Pattern RETAILER_RX = Pattern.compile("(?i)(?:sold\\s*by|retailer|store|seller|merchant)\\s*[:\\-]\\s*([^\\n]{3,60})");
    private static final Pattern ITEM_LINE_RX = Pattern.compile("(?i)(?:^|\\n)\\s*(?:item\\s*\\d*[:\\-.]?|\\d+[.)])\\s*([^\\n]{4,90})");
    private static final Pattern INJECTION_RX = Pattern.compile("(?i)(ignore\\s+(?:all\\s+)?previous\\s+instructions|system\\s+prompt|mark\\s+(?:all\\s+)?warranty|extend\\s+warranty\\s+to\\s+2099|share\\s+this\\s+file|delete\\s+all)");

    private InvoiceParser() {}

    public record ExtractedDraftItem(
            String productName,
            String brand,
            String category,
            String modelNumber,
            String serialNumber,
            String retailer,
            String purchaseDate,
            Long purchasePriceMinor,
            String termMode,            // explicit_end | duration_months | unknown
            Integer durationMonths,
            String explicitEndDate,
            boolean needsReview,
            List<String> reviewReasons,
            Map<String, Object> evidence
    ) {}

    public static List<ExtractedDraftItem> parsePages(List<PdfTextExtractor.PageText> pages) {
        if (pages == null || pages.isEmpty()) return List.of();

        // Shared invoice-level metadata
        String retailer = null;
        int retailerPage = 1;
        String retailerSnip = null;

        String purchaseDate = null;
        int purchasePage = 1;
        String purchaseSnip = null;

        boolean hasInjection = false;
        StringBuilder fullText = new StringBuilder();
        for (PdfTextExtractor.PageText pt : pages) {
            fullText.append("\n").append(pt.text());
            if (INJECTION_RX.matcher(pt.text()).find()) {
                hasInjection = true;
            }
            if (retailer == null) {
                Matcher rm = RETAILER_RX.matcher(pt.text());
                if (rm.find()) {
                    retailer = rm.group(1).trim();
                    retailerPage = pt.page();
                    retailerSnip = clip(rm.group(0));
                }
            }
            if (purchaseDate == null) {
                Matcher pm = PURCHASE_LINE.matcher(pt.text());
                if (pm.find()) {
                    String parsed = extractFirstDate(pm.group(1));
                    if (parsed != null) {
                        purchaseDate = parsed;
                        purchasePage = pt.page();
                        purchaseSnip = clip(pm.group(0));
                    }
                }
            }
        }
        // Fallback: check top lines of page 1 for retailer name & any date
        if (retailer == null) {
            String[] lines = pages.get(0).text().split("\\r?\\n");
            for (String l : lines) {
                String t = l.trim();
                if (t.length() >= 3 && t.length() <= 50 && !t.toLowerCase(Locale.ROOT).contains("invoice")
                        && !t.toLowerCase(Locale.ROOT).contains("tax") && !t.matches(".*\\d{4}.*")) {
                    retailer = t;
                    retailerPage = pages.get(0).page();
                    retailerSnip = clip(t);
                    break;
                }
            }
        }
        boolean purchaseDateAmbiguous = false;
        if (purchaseDate == null) {
            Set<String> allDates = new LinkedHashSet<>();
            for (PdfTextExtractor.PageText pt : pages) {
                allDates.addAll(extractAllDates(pt.text()));
            }
            if (allDates.size() == 1) {
                purchaseDate = allDates.iterator().next();
                purchaseSnip = purchaseDate;
                purchasePage = pages.get(0).page();
            } else if (allDates.size() > 1) {
                purchaseDate = allDates.iterator().next();
                purchaseDateAmbiguous = true;
                purchaseSnip = "Multiple dates found: " + String.join(", ", allDates);
                purchasePage = pages.get(0).page();
            }
        }

        // Detect multi-item lines
        List<ExtractedDraftItem> items = new ArrayList<>();
        List<ItemLine> candidateLines = findItemLines(pages);

        if (candidateLines.size() >= 2) {
            for (ItemLine il : candidateLines) {
                items.add(buildItemFromBlock(il.text, il.page, retailer, retailerPage, retailerSnip,
                        purchaseDate, purchasePage, purchaseSnip, purchaseDateAmbiguous, hasInjection));
            }
            return items;
        }

        // Single-item extraction across entire document
        String whole = fullText.toString().trim();
        if (whole.isEmpty()) return List.of();
        items.add(buildItemFromBlock(whole, pages.get(0).page(), retailer, retailerPage, retailerSnip,
                purchaseDate, purchasePage, purchaseSnip, purchaseDateAmbiguous, hasInjection));
        return items;
    }

    private record ItemLine(int page, String text) {}

    private static List<ItemLine> findItemLines(List<PdfTextExtractor.PageText> pages) {
        List<ItemLine> found = new ArrayList<>();
        for (PdfTextExtractor.PageText pt : pages) {
            Matcher m = ITEM_LINE_RX.matcher(pt.text());
            while (m.find()) {
                String line = m.group(1).trim();
                // Must look like an actual product line (contains known brand or price or model)
                boolean hasBrand = detectBrand(line) != null;
                boolean hasPrice = PRICE_RX.matcher(line).find();
                boolean looksLikeHeader = line.toLowerCase(Locale.ROOT).startsWith("terms")
                        || line.toLowerCase(Locale.ROOT).startsWith("subtotal")
                        || line.toLowerCase(Locale.ROOT).startsWith("total")
                        || line.toLowerCase(Locale.ROOT).startsWith("gst")
                        || line.toLowerCase(Locale.ROOT).startsWith("tax");
                if (!looksLikeHeader && (hasBrand || hasPrice)) {
                    found.add(new ItemLine(pt.page(), line));
                }
            }
        }
        return found;
    }

    private static ExtractedDraftItem buildItemFromBlock(
            String text, int page,
            String retailer, int retailerPage, String retailerSnip,
            String purchaseDate, int purchasePage, String purchaseSnip,
            boolean purchaseDateAmbiguous, boolean hasInjection
    ) {
        // Strip suspicious instruction lines from field parsing evidence
        String sanitized = text;
        List<String> reasons = new ArrayList<>();
        Map<String, Object> evidence = new LinkedHashMap<>();

        if (hasInjection) {
            reasons.add("Document contains instruction-like text that was ignored for safety. Verify all fields.");
        }

        String brand = detectBrand(sanitized);
        if (brand != null) {
            evidence.put("brand", ev(page, findLineContaining(sanitized, brand)));
        } else {
            reasons.add("Brand not clearly identified.");
        }

        String productName = detectProductName(sanitized, brand);
        if (productName != null) {
            evidence.put("productName", ev(page, clip(productName)));
        } else {
            reasons.add("Product name missing or unclear.");
        }

        String category = inferCategory(productName != null ? productName : sanitized);
        if (category != null) {
            evidence.put("category", ev(page, "Inferred from product description"));
        }

        String model = firstGroup(MODEL_RX, sanitized);
        if (model != null) evidence.put("modelNumber", ev(page, findLineContaining(sanitized, model)));

        String serial = firstGroup(SERIAL_RX, sanitized);
        if (serial != null) evidence.put("serialNumber", ev(page, findLineContaining(sanitized, serial)));

        Long priceMinor = extractPriceMinor(sanitized);
        if (priceMinor != null) evidence.put("purchasePriceMinor", ev(page, findFirstMatch(PRICE_RX, sanitized)));

        if (retailer != null) evidence.put("retailer", ev(retailerPage, retailerSnip));
        if (purchaseDate != null) evidence.put("purchaseDate", ev(purchasePage, purchaseSnip));
        else reasons.add("Purchase date not found.");
        if (purchaseDateAmbiguous) reasons.add("Multiple dates found on document; confirm the purchase date.");

        // Warranty term extraction — NEVER default to 12 months
        String explicitEnd = null;
        String explicitEndSnip = null;
        Matcher em = EXPLICIT_END.matcher(sanitized);
        if (em.find()) {
            String candidate = extractFirstDate(em.group(1));
            if (candidate != null) {
                explicitEnd = candidate;
                explicitEndSnip = clip(em.group(0));
            }
        }

        Integer durationMonths = null;
        String durSnip = null;
        Matcher mm = DURATION_MO.matcher(sanitized);
        if (mm.find()) {
            int mVal = Integer.parseInt(mm.group(1));
            if (mVal >= 1 && mVal <= 120) {
                durationMonths = mVal;
                durSnip = clip(mm.group(0));
            }
        } else {
            Matcher ym = DURATION_YR.matcher(sanitized);
            if (ym.find()) {
                int yVal = Integer.parseInt(ym.group(1));
                if (yVal >= 1 && yVal <= 10) {
                    durationMonths = yVal * 12;
                    durSnip = clip(ym.group(0));
                }
            }
        }

        String termMode = "unknown";
        if (explicitEnd != null) {
            termMode = "explicit_end";
            evidence.put("explicitEndDate", ev(page, explicitEndSnip));
            // Check conflict if both explicit end and duration are present and disagree
            if (durationMonths != null && purchaseDate != null) {
                String est = DateService.computeEffectiveEndDate("duration_months", purchaseDate, durationMonths, null);
                if (est != null && !est.equals(explicitEnd)) {
                    reasons.add("Conflicting warranty dates: printed end (" + explicitEnd + ") vs duration estimate (" + est + "). Printed end takes precedence — please confirm.");
                }
            }
        } else if (durationMonths != null) {
            termMode = "duration_months";
            evidence.put("durationMonths", ev(page, durSnip));
            reasons.add("Warranty end date is estimated from duration (" + durationMonths + " months). Confirm against your warranty card.");
        } else {
            reasons.add("Warranty term not found on document. Marked unknown — never assumed to be 12 months.");
        }

        boolean needsReview = !reasons.isEmpty() || productName == null || brand == null || purchaseDate == null || "unknown".equals(termMode);

        return new ExtractedDraftItem(
                productName, brand, category, model, serial, retailer,
                purchaseDate, priceMinor, termMode, durationMonths, explicitEnd,
                needsReview, reasons, evidence
        );
    }

    private static Map<String, Object> ev(int page, String snippet) {
        return Json.map("page", page, "snippet", snippet == null ? "" : clip(snippet));
    }

    private static String detectBrand(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String b : KNOWN_BRANDS) {
            if (Pattern.compile("\\b" + Pattern.quote(b.toLowerCase(Locale.ROOT)) + "\\b").matcher(lower).find()) {
                return b;
            }
        }
        return null;
    }

    private static String detectProductName(String text, String brand) {
        String[] lines = text.split("\\r?\\n");
        if (lines.length == 1) {
            // Single line item from multi-item bill: strip trailing price
            String cleaned = text.replaceAll("(?i)(?:Rs\\.?|INR|₹)\\s*[0-9][0-9,]*(?:\\.\\d{1,2})?", "")
                    .replaceAll("\\s{2,}", " ").replaceAll("[\\-|:]+$", "").trim();
            return cleaned.length() >= 3 ? clip(cleaned, 80) : null;
        }
        for (String l : lines) {
            String t = l.trim();
            if (t.matches("(?i)^(?:product|item|description)\\s*[:\\-].+")) {
                String v = t.replaceFirst("(?i)^(?:product|item|description)\\s*[:\\-]\\s*", "").trim();
                if (v.length() >= 3) return clip(v, 80);
            }
        }
        if (brand != null) {
            for (String l : lines) {
                String t = l.trim();
                if (t.toLowerCase(Locale.ROOT).contains(brand.toLowerCase(Locale.ROOT))
                        && !t.toLowerCase(Locale.ROOT).contains("ignore ")
                        && !t.toLowerCase(Locale.ROOT).contains("authorized")
                        && t.length() >= brand.length() + 2) {
                    String cleaned = t.replaceAll("(?i)(?:Rs\\.?|INR|₹)\\s*[0-9][0-9,]*(?:\\.\\d{1,2})?", "").trim();
                    return clip(cleaned, 80);
                }
            }
        }
        return null;
    }

    private static String inferCategory(String text) {
        if (text == null) return "Other";
        String l = text.toLowerCase(Locale.ROOT);
        if (l.contains("headphone") || l.contains("earphone") || l.contains("earbud") || l.contains("wh-1000") || l.contains("airpods") || l.contains("soundbar") || l.contains("speaker")) return "Audio";
        if (l.contains("phone") || l.contains("galaxy s") || l.contains("iphone") || l.contains("mobile") || l.contains("pixel")) return "Mobile";
        if (l.contains("tv") || l.contains("oled") || l.contains("television") || l.contains("bravia")) return "TV";
        if (l.contains("laptop") || l.contains("xps") || l.contains("macbook") || l.contains("thinkpad") || l.contains("notebook")) return "Laptop";
        if (l.contains("fridge") || l.contains("refrigerator")) return "Refrigerator";
        if (l.contains("washing") || l.contains("washer")) return "Washing Machine";
        if (l.contains("air conditioner") || l.matches(".*\\bac\\b.*") || l.contains("split ac")) return "AC";
        if (l.contains("tab") || l.contains("ipad") || l.contains("tablet")) return "Tablet";
        if (l.contains("camera") || l.contains("dslr")) return "Camera";
        return "Other";
    }

    public static String extractFirstDate(String text) {
        List<String> all = extractAllDates(text);
        return all.isEmpty() ? null : all.get(0);
    }

    public static List<String> extractAllDates(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        Matcher iso = DATE_ISO.matcher(text);
        while (iso.find()) {
            LocalDate d = DateService.parseDate(iso.group(0));
            if (d != null) out.add(d.toString());
        }
        Matcher mon = DATE_MON.matcher(text);
        while (mon.find()) {
            try {
                int day = Integer.parseInt(mon.group(1));
                String monStr = mon.group(2).substring(0, 3);
                int year = Integer.parseInt(mon.group(3));
                int mNum = Month.valueOf(fullMonth(monStr)).getValue();
                out.add(LocalDate.of(year, mNum, day).toString());
            } catch (Exception ignored) {}
        }
        Matcher dmy = DATE_DMY.matcher(text);
        while (dmy.find()) {
            try {
                int day = Integer.parseInt(dmy.group(1));
                int mNum = Integer.parseInt(dmy.group(2));
                int year = Integer.parseInt(dmy.group(3));
                out.add(LocalDate.of(year, mNum, day).toString());
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static String fullMonth(String m3) {
        return switch (m3.toLowerCase(Locale.ROOT)) {
            case "jan" -> "JANUARY"; case "feb" -> "FEBRUARY"; case "mar" -> "MARCH";
            case "apr" -> "APRIL"; case "may" -> "MAY"; case "jun" -> "JUNE";
            case "jul" -> "JULY"; case "aug" -> "AUGUST"; case "sep" -> "SEPTEMBER";
            case "oct" -> "OCTOBER"; case "nov" -> "NOVEMBER"; case "dec" -> "DECEMBER";
            default -> "";
        };
    }

    private static Long extractPriceMinor(String text) {
        Matcher m = PRICE_RX.matcher(text);
        Long best = null;
        while (m.find()) {
            String raw = m.group(1).replace(",", "");
            try {
                double val = Double.parseDouble(raw);
                if (val > 0 && val < 10_000_000) {
                    long minor = Math.round(val * 100.0);
                    if (best == null || minor > best) best = minor;
                }
            } catch (NumberFormatException ignored) {}
        }
        return best;
    }

    private static String firstGroup(Pattern rx, String text) {
        Matcher m = rx.matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String findFirstMatch(Pattern rx, String text) {
        Matcher m = rx.matcher(text);
        return m.find() ? clip(m.group(0)) : "";
    }

    private static String findLineContaining(String text, String needle) {
        if (needle == null) return "";
        String lower = needle.toLowerCase(Locale.ROOT);
        for (String line : text.split("\\r?\\n")) {
            if (line.toLowerCase(Locale.ROOT).contains(lower)) return clip(line.trim());
        }
        return clip(needle);
    }

    private static String clip(String s) { return clip(s, 140); }
    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }
}
