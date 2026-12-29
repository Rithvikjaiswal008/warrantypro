package warrantypro;

import java.nio.file.Path;
import java.util.*;

public final class Main {
    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "serve";
        AppConfig config = AppConfig.load();
        SqliteDb db = new SqliteDb(config.sqliteDbPath);
        db.migrate(Path.of("migrations/sqlite"));

        FileValidator files = new FileValidator(config.storageLocalRoot, config.maxUploadBytes, config.maxPdfPages);
        AuthService auth = new AuthService(db, config);
        VaultService vault = new VaultService(db, files, auth, config);
        OpenLlmAdapter llm = new OpenLlmAdapter(config, db);
        EmailAdapter email = new EmailAdapter(config, db);
        OcrService ocr = new OcrService(db, files, vault, llm, auth, config);
        ReminderWorker worker = new ReminderWorker(db, email, config);
        SupportService support = new SupportService(db, vault, auth, config);
        PartnerSandbox partners = new PartnerSandbox(db, vault, config);

        switch (cmd) {
            case "migrate" -> System.out.println("Migrations applied cleanly to " + db.getDbPath());
            case "worker" -> {
                Map<String, Object> res = worker.runOnce();
                System.out.println(Json.stringify(res));
            }
            case "seed-demo" -> seedLocalDemo(db, auth, vault, support, config);
            case "serve" -> {
                if (config.enableDemoAccount) {
                    ensureDemoAccountIfMissing(db, auth, vault, support, config);
                }
                HttpServerApp server = new HttpServerApp(config, db, files, auth, vault, ocr, llm, email, worker, support, partners);
                server.start();
            }
            default -> {
                System.err.println("Unknown command: " + cmd + " (expected: serve | migrate | worker | seed-demo)");
                System.exit(1);
            }
        }
    }

    private static void ensureDemoAccountIfMissing(SqliteDb db, AuthService auth, VaultService vault, SupportService support, AppConfig config) {
        Map<String, Object> existing = db.queryOne("SELECT id FROM profiles WHERE email='demo@warrantypro.local';");
        if (existing != null) return;
        System.out.println("ENABLE_DEMO_ACCOUNT=true: seeding synthetic demo vault (non-operator in production).");
        boolean makeOperator = !"production".equalsIgnoreCase(config.appEnv);
        seedDemoFixtures(db, auth, vault, support, config, makeOperator);
    }

    private static void seedLocalDemo(SqliteDb db, AuthService auth, VaultService vault, SupportService support, AppConfig config) {
        if ("production".equalsIgnoreCase(config.appEnv) && !config.enableDemoAccount) {
            throw new IllegalStateException("Refusing to seed demo data in production without ENABLE_DEMO_ACCOUNT=true.");
        }
        boolean makeOperator = !"production".equalsIgnoreCase(config.appEnv);
        seedDemoFixtures(db, auth, vault, support, config, makeOperator);
    }

    private static void seedDemoFixtures(SqliteDb db, AuthService auth, VaultService vault, SupportService support, AppConfig config, boolean makeOperator) {
        String demoEmail = "demo@warrantypro.local";
        String demoPass = "DemoVault!2026";
        Map<String, Object> res = auth.signup(demoEmail, demoPass, "Ananya Rao", "IN", "Asia/Kolkata");
        String userId;
        AuthService.SessionContext ctx;
        if (!Json.boolVal(res, "ok", false)) {
            System.out.println("Refreshing demo fixtures for: " + demoEmail);
            Map<String, Object> existing = db.queryOne("SELECT id FROM profiles WHERE email=" + SqliteDb.sqlText(demoEmail) + ";");
            if (existing == null) return;
            userId = String.valueOf(existing.get("id"));
            db.exec("DELETE FROM profiles WHERE id=" + SqliteDb.sqlText(userId) + ";");
            res = auth.signup(demoEmail, demoPass, "Ananya Rao", "IN", "Asia/Kolkata");
        }
        ctx = auth.resolveSession(String.valueOf(res.get("sessionToken")));
        userId = ctx.userId();
        String now = DateService.nowIso();

        // Enable verified email + AI consent ONLY for this demo account (recorded in consent_events)
        Object verifyTok = res.get("verificationTokenDev");
        if (verifyTok != null) {
            auth.verifyEmail(String.valueOf(verifyTok));
        }
        db.execTx(
                verifyTok == null
                        ? "UPDATE profiles SET email_verified_at=" + SqliteDb.sqlText(now) + " WHERE id=" + SqliteDb.sqlText(userId)
                        : "SELECT 1",
                makeOperator
                        ? "UPDATE profiles SET is_operator=1 WHERE id=" + SqliteDb.sqlText(userId)
                        : "UPDATE profiles SET is_operator=0 WHERE id=" + SqliteDb.sqlText(userId),
                "UPDATE reminder_preferences SET ai_chat_consent=1, ai_extraction_consent=1, updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE user_id=" + SqliteDb.sqlText(userId),
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(userId) + ", 'ai_chat', 1, 'demo_seed', " + SqliteDb.sqlText(now) + ")",
                "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(userId) + ", 'ai_extraction', 1, 'demo_seed', " + SqliteDb.sqlText(now) + ")"
        );

        java.time.LocalDate today = DateService.localToday("Asia/Kolkata");

        // 6 realistic products mirroring the prototype, with real PDF invoices & warranty clauses
        String lgId = seedProductWithPdf(vault, ctx,
                "LG OLED TV 55\"", "LG", "TV", "OLED55C4", "Croma - Banjara Hills",
                today.minusMonths(12).plusDays(7).toString(), 11999000L,
                "explicit_end", null, today.plusDays(7).toString(), "printed_explicit",
                "12 months panel and motherboard manufacturing defect warranty. On-site technician visit included.",
                "Physical impact, cracked panel, lightning surge, and unauthorised repair are excluded.",
                "Croma - Banjara Hills\nInvoice Date: " + today.minusMonths(12).plusDays(7) + "\nProduct: LG OLED TV 55\"\nModel: OLED55C4\nPrice: Rs. 1,19,990\nWarranty valid until " + today.plusDays(7)
        );
        String ipId = seedProductWithPdf(vault, ctx,
                "Apple iPhone 15 Pro", "Apple", "Mobile", "A3102-256GB", "Apple Saket / Online",
                today.minusMonths(12).plusDays(4).toString(), 13490000L,
                "explicit_end", null, today.plusDays(4).toString(), "printed_explicit",
                "Standard 1-year hardware coverage against manufacturing defects in India.",
                "Accidental screen cracks and liquid ingress are NOT covered under standard warranty unless AppleCare+ is active.",
                "Apple Store Online India\nInvoice Date: " + today.minusMonths(12).plusDays(4) + "\nProduct: Apple iPhone 15 Pro 256GB\nModel: A3102\nPrice: Rs. 1,34,900\nWarranty valid until " + today.plusDays(4)
        );
        String s24Id = seedProductWithPdf(vault, ctx,
                "Samsung Galaxy S24", "Samsung", "Mobile", "SM-S921B", "Reliance Digital",
                today.minusMonths(11).toString(), 7499900L,
                "duration_months", 24, null, "estimated_from_months",
                "24-month extended brand coverage on internal hardware defects and battery faults (<80% capacity).",
                "External scratches, dropped screen cracks, and water damage excluded.",
                "Reliance Digital\nInvoice Date: " + today.minusMonths(11) + "\nProduct: Samsung Galaxy S24\nModel: SM-S921B\nPrice: Rs. 74,999\nWarranty: 24 months"
        );
        String fridgeId = seedProductWithPdf(vault, ctx,
                "Samsung Refrigerator 324L", "Samsung", "Refrigerator", "RT49R567ES9", "Bajaj Electronics",
                today.minusMonths(8).toString(), 4299000L,
                "duration_months", 24, null, "estimated_from_months",
                "2-year comprehensive warranty; Digital Inverter compressor has separate brand policy.",
                "Shelves, door bins, and cosmetic dents excluded.",
                "Bajaj Electronics\nInvoice Date: " + today.minusMonths(8) + "\nProduct: Samsung Refrigerator 324L\nModel: RT49R567ES9\nPrice: Rs. 42,990\nWarranty: 2 years"
        );
        String dellId = seedProductWithPdf(vault, ctx,
                "Dell XPS 15", "Dell", "Laptop", "XPS-9530", "Dell Exclusive Store",
                today.minusMonths(15).toString(), 18499000L,
                "duration_months", 12, null, "estimated_from_months",
                "12 months Basic Hardware On-Site warranty.",
                "Accidental spills and screen breakage excluded.",
                "Dell Exclusive Store\nInvoice Date: " + today.minusMonths(15) + "\nProduct: Dell XPS 15\nModel: XPS-9530\nPrice: Rs. 1,84,990\nWarranty: 12 months"
        );
        seedProductWithPdf(vault, ctx,
                "Sony WH-1000XM5", "Sony", "Audio", "WH1000XM5/B", "Amazon India",
                today.minusMonths(2).toString(), 2999000L,
                "unknown", null, null, "unknown",
                null, null,
                "Amazon India Tax Invoice\nInvoice Date: " + today.minusMonths(2) + "\nProduct: Sony WH-1000XM5 Headphones\nPrice: Rs. 29,990"
        );

        // Realistic service history & claim draft
        support.addServiceRecord(ctx, dellId, Json.map(
                "serviceDate", today.minusMonths(4).toString(), "providerName", "Dell Authorised Centre - Madhapur",
                "issue", "Fan thermal paste replacement & dusting", "costMinor", 245000L, "outcome", "Resolved — out of warranty"
        ));
        support.addServiceRecord(ctx, s24Id, Json.map(
                "serviceDate", today.minusMonths(2).toString(), "providerName", "Samsung SmartCafé - Kondapur",
                "issue", "USB-C port loose connection check", "costMinor", 0L, "outcome", "Cleaned & verified under warranty"
        ));
        support.createClaimDraft(ctx, lgId, Json.map(
                "issueSummary", "Intermittent vertical flickering band on left third of OLED panel during HDR playback."
        ));

        // Realistic tickets (linked to real products!)
        support.createTicket(ctx, Json.map(
                "productId", lgId, "category", "Warranty Claim", "priority", "high",
                "subject", "Preparing OLED flickering claim before expiry",
                "description", "My LG OLED TV warranty ends in 7 days. Confirming which documents to carry to the service centre."
        ));
        support.createTicket(ctx, Json.map(
                "productId", ipId, "category", "Product Issue", "priority", "medium",
                "subject", "Does standard warranty cover screen line?",
                "description", "Seeing a faint green line near the edge; no drops or cracks."
        ));

        // Sandbox service centres (clearly marked is_sandbox_fixture=1)
        db.execTx(
                "DELETE FROM verified_service_centers WHERE is_sandbox_fixture=1",
                "INSERT INTO verified_service_centers (id, brand, name, address, city, phone, directions_url, source_url, last_checked_at, partner_booking_enabled, is_sandbox_fixture, created_at) VALUES "
                        + "('demo-sc-samsung-1','Samsung','Samsung SmartCafé — Kondapur (Demo)','Plot 45, Kondapur Main Rd, Hyderabad','Hyderabad','+914023567890','https://maps.google.com/?q=Kondapur+Hyderabad','https://www.samsung.com/in/support/service-center/','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-samsung-2','Samsung','Samsung Authorised — KPHB (Demo)','3rd Floor, KSR Complex, KPHB, Hyderabad','Hyderabad','+914023561234','https://maps.google.com/?q=KPHB+Hyderabad','https://www.samsung.com/in/support/service-center/','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-apple-1','Apple','Apple Authorised — Banjara Hills (Demo)','Road No. 14, Banjara Hills, Hyderabad','Hyderabad','+914067890123','https://maps.google.com/?q=Banjara+Hills+Hyderabad','https://locate.apple.com/in/en/','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-lg-1','LG','LG Service — Ameerpet (Demo)','Plot 12, Ameerpet X Rd, Hyderabad','Hyderabad','+914023745678','https://maps.google.com/?q=Ameerpet+Hyderabad','https://www.lg.com/in/support/find-service-center','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-sony-1','Sony','Sony Service — Secunderabad (Demo)','M.G. Road, Secunderabad','Hyderabad','+914027801234','https://maps.google.com/?q=MG+Road+Secunderabad','https://locator.sony/en_IN/servicecenters/','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-dell-1','Dell','Dell Authorised — Madhapur (Demo)','Hi-Tech City Rd, Madhapur, Hyderabad','Hyderabad','+914066889900','https://maps.google.com/?q=Madhapur+Hyderabad','https://www.dell.com/support/home/en-in','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-bosch-1','Bosch','Bosch Service — Jubilee Hills (Demo)','Road No. 36, Jubilee Hills, Hyderabad','Hyderabad','+914023546789','https://maps.google.com/?q=Jubilee+Hills+Hyderabad','https://www.bosch-home.in/service/contact-and-service','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-hp-1','HP','HP Service Centre — Begumpet (Demo)','SP Road, Begumpet, Hyderabad','Hyderabad','+914027765432','https://maps.google.com/?q=Begumpet+Hyderabad','https://support.hp.com/in-en/service-center','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-lenovo-1','Lenovo','Lenovo Care — Somajiguda (Demo)','Raj Bhavan Rd, Somajiguda, Hyderabad','Hyderabad','+914023314455','https://maps.google.com/?q=Somajiguda+Hyderabad','https://support.lenovo.com/in/en/servicelocator','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-whirlpool-1','Whirlpool','Whirlpool Care — Himayatnagar (Demo)','Liberty Cross Rd, Himayatnagar, Hyderabad','Hyderabad','+914023228899','https://maps.google.com/?q=Himayatnagar+Hyderabad','https://www.whirlpoolindia.com/service-support','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-daikin-1','Daikin','Daikin Authorised — Gachibowli (Demo)','ISB Road, Gachibowli, Hyderabad','Hyderabad','+914023001122','https://maps.google.com/?q=Gachibowli+Hyderabad','https://www.daikinindia.com/service-locator','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-sc-oneplus-1','OnePlus','OnePlus Experience — Jubilee Hills (Demo)','Road No. 36, Jubilee Hills, Hyderabad','Hyderabad','+914023557788','https://maps.google.com/?q=Jubilee+Hills+Hyderabad','https://www.oneplus.in/support/service-center','2026-12-01T00:00:00Z',1,1," + SqliteDb.sqlText(now) + ")",
                "DELETE FROM community_reviews WHERE is_sandbox_fixture=1",
                "INSERT INTO community_reviews (id, author_display, center_name, rating, body, moderation_status, is_sandbox_fixture, created_at) VALUES "
                        + "('demo-rev-1','Priya M. (Demo)','Apple Authorised — Banjara Hills (Demo)',5,'Quick diagnostics and clear warranty explanation. Brought my PDF invoice right from WarrantyPro.','published',1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-rev-2','Rahul K. (Demo)','Samsung SmartCafé — Kondapur (Demo)',4,'Replaced charging port assembly cleanly after verifying purchase date on the bill.','published',1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-rev-3','Anita S. (Demo)','Dell Authorised — Madhapur (Demo)',5,'Transparent thermal service estimate and detailed job sheet provided.','published',1," + SqliteDb.sqlText(now) + ")",
                "DELETE FROM community_tips WHERE is_sandbox_fixture=1",
                "INSERT INTO community_tips (id, title, body, is_sandbox_fixture, created_at) VALUES "
                        + "('demo-tip-1','Photograph thermal receipts immediately','Faded retail receipts are rejected by service centres. Upload a PDF or photo the day you buy.',1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-tip-2','Act on 30-day alerts early','Authorised centres often need 5–10 days for parts inspection. File before the final day of coverage.',1," + SqliteDb.sqlText(now) + "),"
                        + "('demo-tip-3','Record serial numbers & exclusions','Keeping exact model numbers and exclusion clauses saved helps check whether a defect qualifies before visiting.',1," + SqliteDb.sqlText(now) + ")"
        );
        System.out.println("Seeded rich local demo vault (6 products with PDF invoices, 2 service records, 1 claim draft, 2 tickets, sandbox centres & community fixtures): " + demoEmail + " / " + demoPass);
    }

    private static String seedProductWithPdf(
            VaultService vault, AuthService.SessionContext ctx,
            String name, String brand, String category, String model, String retailer,
            String purchaseDate, long priceMinor, String termMode, Integer durMonths, String explicitEnd,
            String dateSource, String covSummary, String exclusions, String pdfText
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("brand", brand);
        body.put("category", category);
        body.put("modelNumber", model);
        body.put("retailer", retailer);
        body.put("purchaseDate", purchaseDate);
        body.put("purchasePriceMinor", priceMinor);
        body.put("termMode", termMode);
        if (durMonths != null) body.put("durationMonths", durMonths);
        if (explicitEnd != null) body.put("explicitEndDate", explicitEnd);
        body.put("dateSource", dateSource);
        if (covSummary != null) body.put("coverageSummary", covSummary);
        if (exclusions != null) body.put("exclusions", exclusions);

        Map<String, Object> created = vault.createProduct(ctx, body);
        @SuppressWarnings("unchecked")
        String pid = String.valueOf(((Map<String, Object>) created.get("product")).get("id"));
        byte[] pdfBytes = buildDemoInvoicePdf(pdfText);
        vault.uploadDocument(ctx, SecurityUtil.sanitizeFilename(brand + "_" + name + "_invoice.pdf"), pdfBytes, "invoice", pid);
        return pid;
    }

    private static byte[] buildDemoInvoicePdf(String text) {
        StringBuilder stream = new StringBuilder("BT /F1 12 Tf 40 760 Td 18 TL\n(SYNTHETIC DEMO INVOICE - FOR TESTING ONLY) Tj T*\n(--------------------------------------------) Tj T*\n");
        for (String line : text.split("\n")) {
            String esc = line.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)");
            stream.append("(").append(esc).append(") Tj T*\n");
        }
        stream.append("ET");
        String st = stream.toString();
        String pdf = "%PDF-1.4\n"
                + "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n"
                + "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n"
                + "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >> endobj\n"
                + "4 0 obj << /Length " + st.length() + " >>\nstream\n" + st + "\nendstream\nendobj\n"
                + "5 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n"
                + "%%EOF\n";
        return pdf.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    }
}
