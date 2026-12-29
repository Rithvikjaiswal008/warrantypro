package warrantypro;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Generates RFC 5545 iCalendar (.ics) exports and formula-safe CSV exports
 * for WarrantyPro — works natively in Apple Calendar, Google Calendar, Outlook, Excel & Sheets.
 */
public final class ExportService {
    private static final DateTimeFormatter ICS_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter ICS_UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private ExportService() {}

    public static String buildIcsForProducts(List<Map<String, Object>> products, String calendarName) {
        StringBuilder sb = new StringBuilder();
        sb.append("BEGIN:VCALENDAR\r\n");
        sb.append("VERSION:2.0\r\n");
        sb.append("PRODID:-//WarrantyPro//Warranty Vault//EN\r\n");
        sb.append("CALSCALE:GREGORIAN\r\n");
        sb.append("METHOD:PUBLISH\r\n");
        sb.append("X-WR-CALNAME:").append(icsEscape(calendarName)).append("\r\n");

        String dtStamp = ICS_UTC.format(Instant.now());
        for (Map<String, Object> p : products) {
            LocalDate end = DateService.parseDate(Json.strVal(p, "effective_end_date"));
            if (end == null) continue; // Unknown dates never emit fake calendar events

            String pid = Json.strOrEmpty(p, "id");
            String name = Json.strOrEmpty(p, "name");
            String brand = Json.strOrEmpty(p, "brand");
            String src = Json.strOrEmpty(p, "date_source_label");
            String summary = name + " warranty expires";
            String desc = "Brand: " + brand
                    + "\\nDate source: " + icsEscape(src)
                    + "\\nOpen WarrantyPro to view your invoice and prepare a claim checklist.";

            sb.append("BEGIN:VEVENT\r\n");
            sb.append("UID:wp-exp-").append(pid).append("@warrantypro.local\r\n");
            sb.append("DTSTAMP:").append(dtStamp).append("\r\n");
            sb.append("DTSTART;VALUE=DATE:").append(end.format(ICS_DATE)).append("\r\n");
            sb.append("DTEND;VALUE=DATE:").append(end.plusDays(1).format(ICS_DATE)).append("\r\n");
            sb.append("SUMMARY:").append(icsEscape(summary)).append("\r\n");
            sb.append("DESCRIPTION:").append(desc).append("\r\n");
            // 30-day, 7-day, and 1-day reminder alarms
            appendAlarm(sb, "-P30D", name + " warranty ends in 30 days");
            appendAlarm(sb, "-P7D", name + " warranty ends in 7 days");
            appendAlarm(sb, "-P1D", name + " warranty ends tomorrow");
            sb.append("END:VEVENT\r\n");
        }
        sb.append("END:VCALENDAR\r\n");
        return sb.toString();
    }

    private static void appendAlarm(StringBuilder sb, String trigger, String text) {
        sb.append("BEGIN:VALARM\r\n");
        sb.append("ACTION:DISPLAY\r\n");
        sb.append("TRIGGER:").append(trigger).append("\r\n");
        sb.append("DESCRIPTION:").append(icsEscape(text)).append("\r\n");
        sb.append("END:VALARM\r\n");
    }

    public static String buildCsvForProducts(List<Map<String, Object>> products) {
        StringBuilder sb = new StringBuilder();
        sb.append("Name,Brand,Category,Model,Retailer,Purchase Date,End Date,Status,Countdown,Date Source,Price,Currency,Documents,Recorded Service Cost\r\n");
        for (Map<String, Object> p : products) {
            Long priceMinor = Json.longVal(p, "purchase_price_minor");
            Long svcMinor = Json.longVal(p, "service_cost_minor");
            String priceMajor = priceMinor == null ? "" : String.format(Locale.US, "%.2f", priceMinor / 100.0);
            String svcMajor = svcMinor == null ? "0.00" : String.format(Locale.US, "%.2f", svcMinor / 100.0);

            String[] cols = new String[]{
                    Json.strOrEmpty(p, "name"),
                    Json.strOrEmpty(p, "brand"),
                    Json.strOrEmpty(p, "category"),
                    Json.strOrEmpty(p, "model_number"),
                    Json.strOrEmpty(p, "retailer"),
                    Json.strOrEmpty(p, "purchase_date"),
                    Json.strOrEmpty(p, "effective_end_date"),
                    Json.strOrEmpty(p, "status_label"),
                    Json.strOrEmpty(p, "countdown_text"),
                    Json.strOrEmpty(p, "date_source_label"),
                    priceMajor,
                    Json.strOrEmpty(p, "currency"),
                    String.valueOf(Json.longVal(p, "doc_count") == null ? 0 : Json.longVal(p, "doc_count")),
                    svcMajor
            };
            for (int i = 0; i < cols.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(csvCell(cols[i]));
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }

    // Neutralize CSV formula injection (=, +, -, @, tab, CR)
    private static String csvCell(String raw) {
        String v = raw == null ? "" : raw;
        if (!v.isEmpty()) {
            char first = v.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                v = "'" + v;
            }
        }
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static String icsEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r", "").replace("\n", "\\n");
    }
}
