package warrantypro;

import java.time.*;
import java.time.format.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Single source of truth for WarrantyPro calendar date rules.
 *
 * Rules:
 * - Calendar dates are stored & exchanged as ISO DATE (YYYY-MM-DD), never timestamps.
 * - Explicit printed end date always takes precedence over duration estimates.
 * - Duration in months is clamped to the last valid calendar day (31 Jan 2026 + 1 month -> 28 Feb 2026).
 * - Never assumes 12 months when term is unknown.
 * - Days remaining uses user's local calendar date in their configured IANA timezone.
 * - Status rules for current coverage:
 *     unknown       -> no effective end date (prompts review, never schedules expiry messages)
 *     future        -> start_date is after today
 *     active        -> > 30 days remaining
 *     expiring      -> 1 to 30 days remaining
 *     expires_today -> 0 days remaining
 *     expired       -> < 0 days remaining
 */
public final class DateService {
    private static final DateTimeFormatter EN_IN_DISPLAY =
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.forLanguageTag("en-IN"));
    private static final DateTimeFormatter EN_IN_SHORT =
            DateTimeFormatter.ofPattern("d MMM", Locale.forLanguageTag("en-IN"));

    private DateService() {}

    public record WarrantyEvaluation(
            String status,         // active | expiring | expires_today | expired | future | unknown
            String statusLabel,    // Active | Expiring soon | Expires today | Expired | Starts soon | Needs review
            String effectiveEnd,   // YYYY-MM-DD or null
            Long daysRemaining,    // signed days from today to effectiveEnd (null if unknown)
            Long daysUntilStart,   // signed days if future
            boolean isEstimated,
            String dateSource,     // printed_explicit | estimated_from_months | manual | ocr_reviewed | unknown
            String dateSourceLabel,
            String formattedEnd,   // e.g. "28 Feb 2026" or "Unknown"
            String countdownText   // e.g. "7 days left", "Expires today", "Expired 2 days ago"
    ) {}

    public static String validZoneOrDefault(String zoneId) {
        if (zoneId == null || zoneId.isBlank()) return "Asia/Kolkata";
        try {
            return ZoneId.of(zoneId.trim()).getId();
        } catch (DateTimeException e) {
            return "Asia/Kolkata";
        }
    }

    public static LocalDate localToday(String timezone) {
        return LocalDate.now(ZoneId.of(validZoneOrDefault(timezone)));
    }

    public static LocalDate localTodayAt(Instant instant, String timezone) {
        return instant.atZone(ZoneId.of(validZoneOrDefault(timezone))).toLocalDate();
    }

    public static LocalDate parseDate(String iso) {
        if (iso == null || iso.isBlank()) return null;
        String trimmed = iso.trim();
        if (trimmed.length() > 10) trimmed = trimmed.substring(0, 10);
        try {
            return LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * Adds calendar months clamped to the last valid day of the target month.
     * Example: 2026-01-31 + 1 month = 2026-02-28
     * Example: 2024-01-31 + 1 month = 2024-02-29 (leap year)
     * Example: 2024-02-29 + 12 months = 2025-02-28
     */
    public static LocalDate addClampedMonths(LocalDate start, int months) {
        if (start == null || months <= 0) return null;
        int totalMonths = start.getYear() * 12 + (start.getMonthValue() - 1) + months;
        int targetYear = Math.floorDiv(totalMonths, 12);
        int targetMonth = Math.floorMod(totalMonths, 12) + 1;
        int maxDay = YearMonth.of(targetYear, targetMonth).lengthOfMonth();
        int clampedDay = Math.min(start.getDayOfMonth(), maxDay);
        return LocalDate.of(targetYear, targetMonth, clampedDay);
    }

    public static String computeEffectiveEndDate(String termMode, String startDate, Integer durationMonths, String explicitEndDate) {
        LocalDate explicit = parseDate(explicitEndDate);
        if ("explicit_end".equals(termMode) && explicit != null) {
            return explicit.toString();
        }
        // Confirmed explicit end date always takes precedence if provided
        if (explicit != null) {
            return explicit.toString();
        }
        if ("duration_months".equals(termMode)) {
            LocalDate start = parseDate(startDate);
            if (start != null && durationMonths != null && durationMonths >= 1 && durationMonths <= 240) {
                return addClampedMonths(start, durationMonths).toString();
            }
        }
        return null;
    }

    public static WarrantyEvaluation evaluate(
            String termMode,
            String startDateStr,
            Integer durationMonths,
            String explicitEndStr,
            String dateSource,
            LocalDate today
    ) {
        LocalDate start = parseDate(startDateStr);
        LocalDate explicit = parseDate(explicitEndStr);

        String effectiveStr;
        boolean estimated = false;
        String resolvedSource = (dateSource == null || dateSource.isBlank()) ? "manual" : dateSource;

        if (explicit != null) {
            effectiveStr = explicit.toString();
            estimated = false;
            if (!"printed_explicit".equals(resolvedSource) && !"ocr_reviewed".equals(resolvedSource)) {
                resolvedSource = "explicit_end".equals(termMode) ? "manual" : resolvedSource;
            }
        } else if ("duration_months".equals(termMode) && start != null && durationMonths != null && durationMonths >= 1) {
            effectiveStr = addClampedMonths(start, durationMonths).toString();
            estimated = true;
            resolvedSource = "estimated_from_months";
        } else {
            return new WarrantyEvaluation(
                    "unknown",
                    "Needs review",
                    null,
                    null,
                    start != null && start.isAfter(today) ? ChronoUnit.DAYS.between(today, start) : null,
                    false,
                    "unknown",
                    "Unknown terms",
                    "Unknown",
                    "Add warranty terms"
            );
        }

        LocalDate effectiveEnd = LocalDate.parse(effectiveStr);
        String sourceLabel = switch (resolvedSource) {
            case "printed_explicit" -> "Printed end date";
            case "estimated_from_months" -> "Estimated (" + durationMonths + " mo, clamped)";
            case "ocr_reviewed" -> "Scanned & reviewed";
            case "unknown" -> "Unknown terms";
            default -> "Confirmed end date";
        };
        String formattedEnd = formatEnIn(effectiveEnd);

        // Handle future start dates separately
        if (start != null && start.isAfter(today)) {
            long untilStart = ChronoUnit.DAYS.between(today, start);
            long totalDays = ChronoUnit.DAYS.between(today, effectiveEnd);
            return new WarrantyEvaluation(
                    "future",
                    "Starts soon",
                    effectiveStr,
                    totalDays,
                    untilStart,
                    estimated,
                    resolvedSource,
                    sourceLabel,
                    formattedEnd,
                    "Starts in " + untilStart + (untilStart == 1 ? " day" : " days")
            );
        }

        long days = ChronoUnit.DAYS.between(today, effectiveEnd);
        if (days > 30) {
            return new WarrantyEvaluation("active", "Active", effectiveStr, days, null, estimated,
                    resolvedSource, sourceLabel, formattedEnd, days + " days left");
        } else if (days >= 1) {
            return new WarrantyEvaluation("expiring", "Expiring soon", effectiveStr, days, null, estimated,
                    resolvedSource, sourceLabel, formattedEnd, days + (days == 1 ? " day left" : " days left"));
        } else if (days == 0) {
            return new WarrantyEvaluation("expires_today", "Expires today", effectiveStr, 0L, null, estimated,
                    resolvedSource, sourceLabel, formattedEnd, "Expires today");
        } else {
            long ago = Math.abs(days);
            return new WarrantyEvaluation("expired", "Expired", effectiveStr, days, null, estimated,
                    resolvedSource, sourceLabel, formattedEnd,
                    "Expired " + ago + (ago == 1 ? " day ago" : " days ago"));
        }
    }

    public static String formatEnIn(LocalDate date) {
        return date == null ? "—" : date.format(EN_IN_DISPLAY);
    }

    public static String formatEnInShort(LocalDate date) {
        return date == null ? "—" : date.format(EN_IN_SHORT);
    }

    public static String formatMoneyMinor(Long minor, String currency) {
        if (minor == null) return "—";
        String cur = (currency == null || currency.isBlank()) ? "INR" : currency.toUpperCase(Locale.ROOT);
        long major = minor / 100;
        long frac = Math.abs(minor % 100);
        if ("INR".equals(cur)) {
            String grouped = formatIndianGrouping(major);
            return frac == 0 ? "₹" + grouped : "₹" + grouped + "." + String.format("%02d", frac);
        }
        return cur + " " + major + (frac == 0 ? "" : "." + String.format("%02d", frac));
    }

    private static String formatIndianGrouping(long n) {
        boolean neg = n < 0;
        String s = Long.toString(Math.abs(n));
        if (s.length() <= 3) return (neg ? "-" : "") + s;
        String last3 = s.substring(s.length() - 3);
        String rest = s.substring(0, s.length() - 3);
        StringBuilder sb = new StringBuilder();
        int len = rest.length();
        for (int i = 0; i < len; i++) {
            sb.append(rest.charAt(i));
            int rem = len - i - 1;
            if (rem > 0 && rem % 2 == 0) sb.append(',');
        }
        return (neg ? "-" : "") + sb + "," + last3;
    }

    public static Map<String, Object> toMap(WarrantyEvaluation e) {
        return Json.map(
                "status", e.status(),
                "statusLabel", e.statusLabel(),
                "effectiveEndDate", e.effectiveEnd(),
                "daysRemaining", e.daysRemaining(),
                "daysUntilStart", e.daysUntilStart(),
                "isEstimated", e.isEstimated(),
                "dateSource", e.dateSource(),
                "dateSourceLabel", e.dateSourceLabel(),
                "formattedEnd", e.formattedEnd(),
                "countdownText", e.countdownText()
        );
    }

    public static String nowIso() {
        return Instant.now().toString();
    }
}
