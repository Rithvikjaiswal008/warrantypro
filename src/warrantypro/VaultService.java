package warrantypro;

import java.io.IOException;
import java.time.*;
import java.util.*;

public final class VaultService {
    private final SqliteDb db;
    private final FileValidator files;
    private final AuthService auth;
    private final AppConfig config;

    public VaultService(SqliteDb db, FileValidator files, AuthService auth, AppConfig config) {
        this.db = db;
        this.files = files;
        this.auth = auth;
        this.config = config;
    }

    public List<Map<String, Object>> listAuthorizedProducts(AuthService.SessionContext ctx, String q, String statusFilter, String sort, boolean includeArchived) {
        LocalDate today = DateService.localToday(ctx.timezone());
        String uid = ctx.userId();
        String archivedClause = includeArchived ? "" : "AND p.archived_at IS NULL ";

        List<Map<String, Object>> rows = db.query(
                "SELECT p.*, "
                        + "CASE WHEN p.owner_id = " + SqliteDb.sqlText(uid) + " THEN 'owner' ELSE pag.role END AS access_role, "
                        + "w.id AS warranty_id, w.term_mode, w.start_date AS w_start_date, w.duration_months, "
                        + "w.explicit_end_date, w.effective_end_date, w.date_source, w.coverage_summary, w.exclusions, w.revision AS warranty_revision, "
                        + "(SELECT COUNT(*) FROM document_links dl JOIN documents d ON d.id = dl.document_id "
                        + " WHERE dl.product_id = p.id AND d.deleted_at IS NULL "
                        + " AND (d.owner_id = " + SqliteDb.sqlText(uid)
                        + " OR EXISTS (SELECT 1 FROM document_access_grants dg WHERE dg.document_id = d.id AND dg.product_id = p.id AND dg.grantee_user_id = " + SqliteDb.sqlText(uid) + " AND dg.revoked_at IS NULL))) AS doc_count, "
                        + "(SELECT COALESCE(SUM(sr.cost_minor), 0) FROM service_records sr WHERE sr.product_id = p.id) AS service_cost_minor "
                        + "FROM products p "
                        + "LEFT JOIN product_access_grants pag ON pag.product_id = p.id AND pag.grantee_user_id = " + SqliteDb.sqlText(uid) + " AND pag.revoked_at IS NULL "
                        + "LEFT JOIN warranties w ON w.id = (SELECT w2.id FROM warranties w2 WHERE w2.product_id = p.id ORDER BY w2.is_primary DESC, w2.created_at DESC LIMIT 1) "
                        + "WHERE p.deleted_at IS NULL " + archivedClause
                        + "AND (p.owner_id = " + SqliteDb.sqlText(uid) + " OR pag.id IS NOT NULL);"
        );

        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            DateService.WarrantyEvaluation eval = DateService.evaluate(
                    Json.strOrEmpty(r, "term_mode"),
                    Json.strVal(r, "w_start_date") != null ? Json.strVal(r, "w_start_date") : Json.strVal(r, "purchase_date"),
                    Json.intVal(r, "duration_months"),
                    Json.strVal(r, "explicit_end_date"),
                    Json.strVal(r, "date_source"),
                    today
            );

            if (statusFilter != null && !statusFilter.isBlank() && !"all".equals(statusFilter)) {
                if ("needs_attention".equals(statusFilter)) {
                    if (!Set.of("expiring", "expires_today", "unknown").contains(eval.status())) continue;
                } else if ("missing_docs".equals(statusFilter)) {
                    if (Json.longVal(r, "doc_count") != null && Json.longVal(r, "doc_count") > 0) continue;
                } else if (!statusFilter.equals(eval.status())) {
                    continue;
                }
            }
            if (!needle.isEmpty()) {
                String hay = (Json.strOrEmpty(r, "name") + " " + Json.strOrEmpty(r, "brand") + " "
                        + Json.strOrEmpty(r, "category") + " " + Json.strOrEmpty(r, "model_number") + " "
                        + Json.strOrEmpty(r, "retailer")).toLowerCase(Locale.ROOT);
                if (!hay.contains(needle)) continue;
            }
            result.add(enrichProduct(r, eval));
        }

        Comparator<Map<String, Object>> cmp = switch (sort == null ? "expiry_asc" : sort) {
            case "name_asc" -> Comparator.comparing(m -> Json.strOrEmpty(m, "name").toLowerCase(Locale.ROOT));
            case "recent" -> Comparator.comparing((Map<String, Object> m) -> Json.strOrEmpty(m, "createdAt")).reversed();
            case "expiry_desc" -> Comparator.comparing((Map<String, Object> m) -> Json.strOrEmpty(m, "effective_end_date").isEmpty() ? "0000-00-00" : Json.strOrEmpty(m, "effective_end_date")).reversed();
            default -> Comparator.comparing(m -> Json.strOrEmpty(m, "effective_end_date").isEmpty() ? "9999-12-31" : Json.strOrEmpty(m, "effective_end_date"));
        };
        result.sort(cmp);
        return result;
    }

    public Map<String, Object> getProductDetail(AuthService.SessionContext ctx, String productId) {
        String uid = ctx.userId();
        String role = getProductRole(uid, productId);
        if (role == null) return null;

        LocalDate today = DateService.localToday(ctx.timezone());
        Map<String, Object> p = db.queryOne("SELECT * FROM products WHERE id = " + SqliteDb.sqlText(productId) + " AND deleted_at IS NULL;");
        if (p == null) return null;

        List<Map<String, Object>> warrantiesRaw = db.query(
                "SELECT * FROM warranties WHERE product_id = " + SqliteDb.sqlText(productId) + " ORDER BY is_primary DESC, created_at DESC;"
        );
        List<Map<String, Object>> warranties = new ArrayList<>();
        DateService.WarrantyEvaluation primaryEval = null;
        for (Map<String, Object> w : warrantiesRaw) {
            DateService.WarrantyEvaluation eval = DateService.evaluate(
                    Json.strOrEmpty(w, "term_mode"),
                    Json.strVal(w, "start_date") != null ? Json.strVal(w, "start_date") : Json.strVal(p, "purchase_date"),
                    Json.intVal(w, "duration_months"),
                    Json.strVal(w, "explicit_end_date"),
                    Json.strVal(w, "date_source"),
                    today
            );
            if (primaryEval == null) primaryEval = eval;
            Map<String, Object> wm = new LinkedHashMap<>(w);
            wm.put("evaluation", DateService.toMap(eval));
            warranties.add(wm);
        }
        if (primaryEval == null) {
            primaryEval = DateService.evaluate("unknown", Json.strVal(p, "purchase_date"), null, null, "unknown", today);
        }

        // Documents: owner sees all linked docs; shared grantee sees ONLY explicitly granted docs!
        List<Map<String, Object>> docs = db.query(
                "SELECT d.id, d.original_filename, d.mime_type, d.byte_size, d.page_count, d.doc_kind, d.scan_status, d.scan_notes, d.created_at, dl.page_hint, "
                        + "CASE WHEN d.owner_id = " + SqliteDb.sqlText(uid) + " THEN 1 ELSE 0 END AS is_owner "
                        + "FROM document_links dl JOIN documents d ON d.id = dl.document_id "
                        + "WHERE dl.product_id = " + SqliteDb.sqlText(productId) + " AND d.deleted_at IS NULL "
                        + "AND (d.owner_id = " + SqliteDb.sqlText(uid)
                        + " OR EXISTS (SELECT 1 FROM document_access_grants dg WHERE dg.document_id = d.id AND dg.product_id = " + SqliteDb.sqlText(productId)
                        + " AND dg.grantee_user_id = " + SqliteDb.sqlText(uid) + " AND dg.revoked_at IS NULL)) "
                        + "ORDER BY d.created_at DESC;"
        );

        List<Map<String, Object>> serviceRecords = db.query(
                "SELECT * FROM service_records WHERE product_id = " + SqliteDb.sqlText(productId) + " ORDER BY service_date DESC, created_at DESC;"
        );
        List<Map<String, Object>> claimDrafts = db.query(
                "SELECT * FROM claim_drafts WHERE product_id = " + SqliteDb.sqlText(productId) + " ORDER BY created_at DESC;"
        );

        List<Map<String, Object>> shares = List.of();
        if ("owner".equals(role)) {
            shares = db.query(
                    "SELECT g.id, g.grantee_user_id, g.role, g.created_at, pr.email, pr.full_name, "
                            + "(SELECT GROUP_CONCAT(dg.document_id, ',') FROM document_access_grants dg WHERE dg.product_id = g.product_id AND dg.grantee_user_id = g.grantee_user_id AND dg.revoked_at IS NULL) AS granted_doc_ids "
                            + "FROM product_access_grants g JOIN profiles pr ON pr.id = g.grantee_user_id "
                            + "WHERE g.product_id = " + SqliteDb.sqlText(productId) + " AND g.revoked_at IS NULL;"
            );
        }

        Map<String, Object> out = enrichProduct(p, primaryEval);
        out.put("accessRole", role);
        out.put("warranties", warranties);
        out.put("documents", docs);
        out.put("serviceRecords", serviceRecords);
        out.put("claimDrafts", claimDrafts);
        out.put("shares", shares);
        return out;
    }

    public Map<String, Object> getDashboardSummary(AuthService.SessionContext ctx) {
        LocalDate today = DateService.localToday(ctx.timezone());
        List<Map<String, Object>> all = listAuthorizedProducts(ctx, null, "all", "expiry_asc", false);

        int active = 0, expiring = 0, expiresToday = 0, expired = 0, future = 0, unknown = 0, missingDocs = 0;
        long totalServiceCostMinor = 0;
        List<Map<String, Object>> attention = new ArrayList<>();

        for (Map<String, Object> p : all) {
            String st = Json.strOrEmpty(p, "status");
            switch (st) {
                case "active" -> active++;
                case "expiring" -> { expiring++; attention.add(p); }
                case "expires_today" -> { expiresToday++; attention.add(p); }
                case "expired" -> expired++;
                case "future" -> future++;
                default -> { unknown++; attention.add(p); }
            }
            Long dc = Json.longVal(p, "doc_count");
            if (dc == null || dc == 0) missingDocs++;
            Long sc = Json.longVal(p, "service_cost_minor");
            if (sc != null) totalServiceCostMinor += sc;
        }

        long openTickets = db.count("SELECT COUNT(*) FROM tickets WHERE owner_id = " + SqliteDb.sqlText(ctx.userId())
                + " AND status IN ('open','in_progress','waiting_user','reopened');");
        long unreadNotifs = db.count("SELECT COUNT(*) FROM notifications WHERE user_id = " + SqliteDb.sqlText(ctx.userId())
                + " AND read_at IS NULL;");

        // Sort attention: expires_today first, then soonest expiring, then unknown
        attention.sort(Comparator.comparingInt((Map<String, Object> p) -> {
            String s = Json.strOrEmpty(p, "status");
            return "expires_today".equals(s) ? 0 : "expiring".equals(s) ? 1 : 2;
        }).thenComparing(p -> Json.strOrEmpty(p, "effective_end_date").isEmpty() ? "9999-12-31" : Json.strOrEmpty(p, "effective_end_date")));

        List<Map<String, Object>> recent = new ArrayList<>(all);
        recent.sort(Comparator.comparing((Map<String, Object> m) -> Json.strOrEmpty(m, "createdAt")).reversed());
        if (recent.size() > 6) recent = recent.subList(0, 6);

        return Json.map(
                "localDate", today.toString(),
                "timezone", ctx.timezone(),
                "counts", Json.map(
                        "total", all.size(),
                        "active", active,
                        "expiring", expiring,
                        "expiresToday", expiresToday,
                        "expired", expired,
                        "future", future,
                        "unknown", unknown,
                        "missingDocs", missingDocs,
                        "openTickets", openTickets,
                        "unreadNotifications", unreadNotifs
                ),
                "totalServiceCostMinor", totalServiceCostMinor,
                "totalServiceCostFormatted", DateService.formatMoneyMinor(totalServiceCostMinor, ctx.currency()),
                "nearestDeadline", attention.isEmpty() ? null : attention.get(0),
                "needsAttention", attention.size() > 5 ? attention.subList(0, 5) : attention,
                "recentProducts", recent
        );
    }

    public Map<String, Object> createProduct(AuthService.SessionContext ctx, Map<String, Object> body) {
        String uid = ctx.userId();
        String name = Json.strVal(body, "name");
        String brand = Json.strVal(body, "brand");
        String category = Json.strVal(body, "category");
        if (name == null || brand == null || category == null) {
            return AuthService.err(400, "Product name, brand, and category are required.");
        }

        String purchaseDate = Json.strVal(body, "purchaseDate");
        if (purchaseDate != null && DateService.parseDate(purchaseDate) == null) {
            return AuthService.err(400, "Purchase date must be a valid YYYY-MM-DD calendar date.");
        }

        String termMode = Json.strOrEmpty(body, "termMode");
        if (!Set.of("explicit_end", "duration_months", "unknown").contains(termMode)) {
            termMode = "unknown";
        }
        Integer durationMonths = Json.intVal(body, "durationMonths");
        String explicitEnd = Json.strVal(body, "explicitEndDate");
        if ("explicit_end".equals(termMode) && DateService.parseDate(explicitEnd) == null) {
            return AuthService.err(400, "Enter a valid warranty end date (YYYY-MM-DD).");
        }
        if ("duration_months".equals(termMode)) {
            String startRef = Json.strVal(body, "startDate") != null ? Json.strVal(body, "startDate") : purchaseDate;
            if (DateService.parseDate(startRef) == null || durationMonths == null || durationMonths < 1 || durationMonths > 240) {
                return AuthService.err(400, "Provide a valid start/purchase date and warranty duration in months (1–240).");
            }
        }

        String idemp = Json.strVal(body, "idempotencyKey");
        if (idemp != null) {
            Map<String, Object> existing = db.queryOne("SELECT id FROM products WHERE owner_id = " + SqliteDb.sqlText(uid)
                    + " AND idempotency_key = " + SqliteDb.sqlText(idemp) + " AND deleted_at IS NULL;");
            if (existing != null) {
                return Json.map("ok", true, "deduplicated", true, "product", getProductDetail(ctx, String.valueOf(existing.get("id"))));
            }
        }

        // Duplicate warning (non-blocking unless caller sets confirmDuplicate)
        boolean duplicateWarning = false;
        long dupCount = db.count("SELECT COUNT(*) FROM products WHERE owner_id = " + SqliteDb.sqlText(uid)
                + " AND deleted_at IS NULL AND LOWER(name) = LOWER(" + SqliteDb.sqlText(name) + ") AND LOWER(brand) = LOWER(" + SqliteDb.sqlText(brand) + ")"
                + (purchaseDate != null ? " AND purchase_date = " + SqliteDb.sqlText(purchaseDate) : "") + ";");
        if (dupCount > 0) duplicateWarning = true;

        String productId = SecurityUtil.uuid();
        String warrantyId = SecurityUtil.uuid();
        String now = DateService.nowIso();
        String startDate = Json.strVal(body, "startDate") != null ? Json.strVal(body, "startDate") : purchaseDate;
        String effectiveEnd = DateService.computeEffectiveEndDate(termMode, startDate, durationMonths, explicitEnd);
        String dateSource = "explicit_end".equals(termMode) ? "manual"
                : "duration_months".equals(termMode) ? "estimated_from_months" : "unknown";
        String requestedSource = Json.strVal(body, "dateSource");
        if (requestedSource != null && Set.of("printed_explicit", "estimated_from_months", "manual", "ocr_reviewed", "unknown").contains(requestedSource)) {
            dateSource = requestedSource;
        }
        Long priceMinor = Json.longVal(body, "purchasePriceMinor");
        if (priceMinor != null && priceMinor < 0) priceMinor = null;
        String currency = Json.strVal(body, "currency") != null ? Json.strVal(body, "currency") : ctx.currency();

        String docLinkSql = null;
        String docId = Json.strVal(body, "documentId");
        if (docId != null && isDocumentOwner(uid, docId)) {
            docLinkSql = "INSERT OR IGNORE INTO document_links (id, document_id, product_id, owner_id, created_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(docId) + ", "
                    + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(uid) + ", " + SqliteDb.sqlText(now) + ")";
        }

        long priorCount = db.count("SELECT COUNT(*) FROM products WHERE owner_id = " + SqliteDb.sqlText(uid) + " AND deleted_at IS NULL;");

        db.execTx(
                "INSERT INTO products (id, owner_id, name, brand, category, model_number, serial_number, retailer, purchase_date, purchase_price_minor, currency, notes, idempotency_key, created_at, updated_at) VALUES ("
                        + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(uid) + ", " + SqliteDb.sqlText(name) + ", "
                        + SqliteDb.sqlText(brand) + ", " + SqliteDb.sqlText(category) + ", "
                        + SqliteDb.sqlText(Json.strVal(body, "modelNumber")) + ", " + SqliteDb.sqlText(Json.strVal(body, "serialNumber")) + ", "
                        + SqliteDb.sqlText(Json.strVal(body, "retailer")) + ", " + SqliteDb.sqlText(purchaseDate) + ", "
                        + SqliteDb.sqlInt(priceMinor) + ", " + SqliteDb.sqlText(currency) + ", "
                        + SqliteDb.sqlText(Json.strVal(body, "notes")) + ", " + SqliteDb.sqlText(idemp) + ", "
                        + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")",
                "INSERT INTO warranties (id, product_id, owner_id, coverage_type, provider_name, term_mode, start_date, duration_months, explicit_end_date, effective_end_date, date_source, coverage_summary, exclusions, revision, is_primary, created_at, updated_at) VALUES ("
                        + SqliteDb.sqlText(warrantyId) + ", " + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(uid) + ", 'standard', "
                        + SqliteDb.sqlText(brand) + ", " + SqliteDb.sqlText(termMode) + ", "
                        + SqliteDb.sqlText(startDate) + ", " + SqliteDb.sqlInt(durationMonths) + ", "
                        + SqliteDb.sqlText("explicit_end".equals(termMode) ? explicitEnd : null) + ", "
                        + SqliteDb.sqlText(effectiveEnd) + ", " + SqliteDb.sqlText(dateSource) + ", "
                        + SqliteDb.sqlText(Json.strVal(body, "coverageSummary")) + ", "
                        + SqliteDb.sqlText(Json.strVal(body, "exclusions")) + ", 1, 1, "
                        + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")",
                docLinkSql
        );

        if (priorCount == 0) auth.recordAnalytics("first_product_saved", uid, 1);
        else if (priorCount == 1) auth.recordAnalytics("second_product_saved", uid, 1);
        auth.recordAudit(uid, "product.created", "product", productId, null);

        return Json.map("ok", true, "duplicateWarning", duplicateWarning, "product", getProductDetail(ctx, productId));
    }

    public Map<String, Object> updateProduct(AuthService.SessionContext ctx, String productId, Map<String, Object> body) {
        String role = getProductRole(ctx.userId(), productId);
        if (role == null || "viewer".equals(role)) return AuthService.err(403, "You do not have permission to edit this product.");

        Map<String, Object> existing = db.queryOne("SELECT * FROM products WHERE id = " + SqliteDb.sqlText(productId) + " AND deleted_at IS NULL;");
        if (existing == null) return AuthService.err(404, "Product not found.");

        String name = Json.strVal(body, "name") != null ? Json.strVal(body, "name") : Json.strOrEmpty(existing, "name");
        String brand = Json.strVal(body, "brand") != null ? Json.strVal(body, "brand") : Json.strOrEmpty(existing, "brand");
        String category = Json.strVal(body, "category") != null ? Json.strVal(body, "category") : Json.strOrEmpty(existing, "category");
        String purchaseDate = body.containsKey("purchaseDate") ? Json.strVal(body, "purchaseDate") : Json.strVal(existing, "purchase_date");
        if (purchaseDate != null && DateService.parseDate(purchaseDate) == null) {
            return AuthService.err(400, "Invalid purchase date.");
        }
        String now = DateService.nowIso();

        String updateProductSql = "UPDATE products SET name=" + SqliteDb.sqlText(name)
                + ", brand=" + SqliteDb.sqlText(brand)
                + ", category=" + SqliteDb.sqlText(category)
                + ", model_number=" + SqliteDb.sqlText(body.containsKey("modelNumber") ? Json.strVal(body, "modelNumber") : Json.strVal(existing, "model_number"))
                + ", serial_number=" + SqliteDb.sqlText(body.containsKey("serialNumber") ? Json.strVal(body, "serialNumber") : Json.strVal(existing, "serial_number"))
                + ", retailer=" + SqliteDb.sqlText(body.containsKey("retailer") ? Json.strVal(body, "retailer") : Json.strVal(existing, "retailer"))
                + ", purchase_date=" + SqliteDb.sqlText(purchaseDate)
                + ", purchase_price_minor=" + SqliteDb.sqlInt(body.containsKey("purchasePriceMinor") ? Json.longVal(body, "purchasePriceMinor") : Json.longVal(existing, "purchase_price_minor"))
                + ", notes=" + SqliteDb.sqlText(body.containsKey("notes") ? Json.strVal(body, "notes") : Json.strVal(existing, "notes"))
                + ", updated_at=" + SqliteDb.sqlText(now)
                + " WHERE id=" + SqliteDb.sqlText(productId);

        String warrantySql = null;
        String cancelJobsSql = null;
        if (body.containsKey("termMode") || body.containsKey("explicitEndDate") || body.containsKey("durationMonths")
                || body.containsKey("coverageSummary") || body.containsKey("exclusions")) {
            Map<String, Object> w = db.queryOne("SELECT * FROM warranties WHERE product_id = " + SqliteDb.sqlText(productId)
                    + " ORDER BY is_primary DESC, created_at DESC LIMIT 1;");
            if (w != null) {
                String wid = String.valueOf(w.get("id"));
                String termMode = body.containsKey("termMode") ? Json.strOrEmpty(body, "termMode") : Json.strOrEmpty(w, "term_mode");
                if (!Set.of("explicit_end", "duration_months", "unknown").contains(termMode)) termMode = "unknown";
                Integer dur = body.containsKey("durationMonths") ? Json.intVal(body, "durationMonths") : Json.intVal(w, "duration_months");
                String expEnd = body.containsKey("explicitEndDate") ? Json.strVal(body, "explicitEndDate") : Json.strVal(w, "explicit_end_date");
                String startDate = body.containsKey("startDate") ? Json.strVal(body, "startDate")
                        : (Json.strVal(w, "start_date") != null ? Json.strVal(w, "start_date") : purchaseDate);
                String effective = DateService.computeEffectiveEndDate(termMode, startDate, dur, "explicit_end".equals(termMode) ? expEnd : null);
                String src = "explicit_end".equals(termMode) ? "manual" : "duration_months".equals(termMode) ? "estimated_from_months" : "unknown";
                long nextRev = (Json.longVal(w, "revision") == null ? 1 : Json.longVal(w, "revision")) + 1;

                warrantySql = "UPDATE warranties SET term_mode=" + SqliteDb.sqlText(termMode)
                        + ", start_date=" + SqliteDb.sqlText(startDate)
                        + ", duration_months=" + SqliteDb.sqlInt("duration_months".equals(termMode) ? dur : null)
                        + ", explicit_end_date=" + SqliteDb.sqlText("explicit_end".equals(termMode) ? expEnd : null)
                        + ", effective_end_date=" + SqliteDb.sqlText(effective)
                        + ", date_source=" + SqliteDb.sqlText(src)
                        + ", coverage_summary=" + SqliteDb.sqlText(body.containsKey("coverageSummary") ? Json.strVal(body, "coverageSummary") : Json.strVal(w, "coverage_summary"))
                        + ", exclusions=" + SqliteDb.sqlText(body.containsKey("exclusions") ? Json.strVal(body, "exclusions") : Json.strVal(w, "exclusions"))
                        + ", revision=" + SqliteDb.sqlInt(nextRev)
                        + ", updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE id=" + SqliteDb.sqlText(wid);
                // Reconcile pending jobs for this warranty when dates change
                cancelJobsSql = "UPDATE scheduled_jobs SET status='cancelled', updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE job_type='reminder_delivery' AND status='queued' AND payload_json LIKE "
                        + SqliteDb.sqlText("%\"warrantyId\":\"" + wid + "\"%") + ";";
            }
        }

        db.execTx(updateProductSql, warrantySql, cancelJobsSql);
        auth.recordAudit(ctx.userId(), "product.updated", "product", productId, null);
        return Json.map("ok", true, "product", getProductDetail(ctx, productId));
    }

    public Map<String, Object> addWarrantyPeriod(AuthService.SessionContext ctx, String productId, Map<String, Object> body) {
        if (!"owner".equals(getProductRole(ctx.userId(), productId))) {
            return AuthService.err(403, "Only the product owner can add coverage periods.");
        }
        String termMode = Json.strOrEmpty(body, "termMode");
        if (!Set.of("explicit_end", "duration_months", "unknown").contains(termMode)) termMode = "unknown";
        String covType = Json.strOrEmpty(body, "coverageType");
        if (!Set.of("standard", "extended", "accidental", "component", "other").contains(covType)) covType = "extended";
        String startDate = Json.strVal(body, "startDate");
        Integer dur = Json.intVal(body, "durationMonths");
        String expEnd = Json.strVal(body, "explicitEndDate");
        String eff = DateService.computeEffectiveEndDate(termMode, startDate, dur, expEnd);
        String src = "explicit_end".equals(termMode) ? "printed_explicit" : "duration_months".equals(termMode) ? "estimated_from_months" : "unknown";
        String wid = SecurityUtil.uuid();
        String now = DateService.nowIso();

        db.exec("INSERT INTO warranties (id, product_id, owner_id, coverage_type, provider_name, term_mode, start_date, duration_months, explicit_end_date, effective_end_date, date_source, coverage_summary, exclusions, revision, is_primary, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(wid) + ", " + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                + SqliteDb.sqlText(covType) + ", " + SqliteDb.sqlText(Json.strVal(body, "providerName")) + ", "
                + SqliteDb.sqlText(termMode) + ", " + SqliteDb.sqlText(startDate) + ", "
                + SqliteDb.sqlInt(dur) + ", " + SqliteDb.sqlText(expEnd) + ", " + SqliteDb.sqlText(eff) + ", "
                + SqliteDb.sqlText(src) + ", " + SqliteDb.sqlText(Json.strVal(body, "coverageSummary")) + ", "
                + SqliteDb.sqlText(Json.strVal(body, "exclusions")) + ", 1, 0, "
                + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");
        return Json.map("ok", true, "warrantyId", wid, "product", getProductDetail(ctx, productId));
    }

    public Map<String, Object> archiveProduct(AuthService.SessionContext ctx, String productId, boolean archive) {
        if (!"owner".equals(getProductRole(ctx.userId(), productId))) {
            return AuthService.err(403, "Only the product owner can archive or restore this product.");
        }
        String now = DateService.nowIso();
        db.exec("UPDATE products SET archived_at = " + (archive ? SqliteDb.sqlText(now) : "NULL")
                + ", updated_at = " + SqliteDb.sqlText(now)
                + " WHERE id = " + SqliteDb.sqlText(productId) + ";");
        return Json.map("ok", true, "archived", archive);
    }

    public Map<String, Object> deleteProduct(AuthService.SessionContext ctx, String productId) {
        if (!"owner".equals(getProductRole(ctx.userId(), productId))) {
            return AuthService.err(403, "Only the product owner can delete this product.");
        }
        String now = DateService.nowIso();
        db.execTx(
                "UPDATE scheduled_jobs SET status='cancelled', updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE job_type='reminder_delivery' AND status='queued' AND payload_json LIKE " + SqliteDb.sqlText("%\"productId\":\"" + productId + "\"%"),
                "DELETE FROM products WHERE id=" + SqliteDb.sqlText(productId)
        );
        auth.recordAudit(ctx.userId(), "product.deleted", "product", productId, null);
        return Json.map("ok", true);
    }

    // ---- Documents ----
    public Map<String, Object> uploadDocument(AuthService.SessionContext ctx, String filename, byte[] bytes, String docKind, String linkProductId) {
        FileValidator.ValidationResult vr = files.validate(bytes, filename);
        String docId = SecurityUtil.uuid();
        String safeName = SecurityUtil.sanitizeFilename(filename);
        String ext = "application/pdf".equals(vr.mimeType()) ? ".pdf" : "image/png".equals(vr.mimeType()) ? ".png" : ".jpg";
        String objectKey = ctx.userId() + "/" + docId + ext;
        String now = DateService.nowIso();

        if (!vr.accepted()) {
            return AuthService.err(400, vr.notes());
        }
        if (!Set.of("invoice", "warranty_card", "service_receipt", "claim_file", "ticket_attachment", "other").contains(docKind)) {
            docKind = "invoice";
        }
        try {
            files.writeQuarantine(objectKey, bytes);
            files.promoteToVault(objectKey);
        } catch (IOException e) {
            files.deleteObject(objectKey);
            return AuthService.err(500, "Failed to store document securely.");
        }

        String linkSql = null;
        if (linkProductId != null && !linkProductId.isBlank() && "owner".equals(getProductRole(ctx.userId(), linkProductId))) {
            linkSql = "INSERT OR IGNORE INTO document_links (id, document_id, product_id, owner_id, created_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(docId) + ", "
                    + SqliteDb.sqlText(linkProductId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(now) + ")";
        }

        db.execTx(
                "INSERT INTO documents (id, owner_id, storage_area, object_key, original_filename, mime_type, byte_size, sha256, page_count, doc_kind, scan_status, scan_notes, created_at, updated_at) VALUES ("
                        + SqliteDb.sqlText(docId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'vault', "
                        + SqliteDb.sqlText(objectKey) + ", " + SqliteDb.sqlText(safeName) + ", "
                        + SqliteDb.sqlText(vr.mimeType()) + ", " + SqliteDb.sqlInt(bytes.length) + ", "
                        + SqliteDb.sqlText(vr.sha256()) + ", " + SqliteDb.sqlInt(vr.pageCount()) + ", "
                        + SqliteDb.sqlText(docKind) + ", 'clean', " + SqliteDb.sqlText(vr.notes()) + ", "
                        + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")",
                linkSql
        );
        auth.recordAudit(ctx.userId(), "document.uploaded", "document", docId, Json.map("kind", docKind, "bytes", bytes.length));
        return Json.map("ok", true, "document", Json.map(
                "id", docId,
                "originalFilename", safeName,
                "mimeType", vr.mimeType(),
                "byteSize", bytes.length,
                "pageCount", vr.pageCount(),
                "docKind", docKind,
                "scanStatus", "clean",
                "scanNotes", vr.notes()
        ));
    }

    public record DocumentDownload(String filename, String mimeType, byte[] bytes) {}

    public DocumentDownload downloadDocument(AuthService.SessionContext ctx, String documentId) {
        if (!canReadDocument(ctx.userId(), documentId)) return null;
        Map<String, Object> doc = db.queryOne("SELECT * FROM documents WHERE id = " + SqliteDb.sqlText(documentId) + " AND deleted_at IS NULL;");
        if (doc == null) return null;
        try {
            byte[] data = files.readObject(String.valueOf(doc.get("storage_area")), String.valueOf(doc.get("object_key")));
            if (data == null) return null;
            auth.recordAnalytics("invoice_retrieved", ctx.userId(), 1);
            return new DocumentDownload(String.valueOf(doc.get("original_filename")), String.valueOf(doc.get("mime_type")), data);
        } catch (IOException e) {
            return null;
        }
    }

    public Map<String, Object> deleteDocument(AuthService.SessionContext ctx, String documentId) {
        if (!isDocumentOwner(ctx.userId(), documentId)) {
            return AuthService.err(403, "Only the document owner can delete this file.");
        }
        Map<String, Object> doc = db.queryOne("SELECT object_key FROM documents WHERE id = " + SqliteDb.sqlText(documentId) + ";");
        if (doc != null) files.deleteObject(String.valueOf(doc.get("object_key")));
        db.exec("DELETE FROM documents WHERE id = " + SqliteDb.sqlText(documentId) + ";");
        auth.recordAudit(ctx.userId(), "document.deleted", "document", documentId, null);
        return Json.map("ok", true);
    }

    public Map<String, Object> replaceDocument(AuthService.SessionContext ctx, String documentId, String filename, byte[] bytes) {
        if (!isDocumentOwner(ctx.userId(), documentId)) {
            return AuthService.err(403, "Only the document owner can replace this file.");
        }
        Map<String, Object> existing = db.queryOne("SELECT * FROM documents WHERE id = " + SqliteDb.sqlText(documentId) + " AND deleted_at IS NULL;");
        if (existing == null) return AuthService.err(404, "Document not found.");
        FileValidator.ValidationResult vr = files.validate(bytes, filename);
        if (!vr.accepted()) return AuthService.err(400, vr.notes());

        String safeName = SecurityUtil.sanitizeFilename(filename);
        String ext = "application/pdf".equals(vr.mimeType()) ? ".pdf" : "image/png".equals(vr.mimeType()) ? ".png" : ".jpg";
        String newKey = ctx.userId() + "/" + SecurityUtil.uuid() + ext;
        String oldKey = String.valueOf(existing.get("object_key"));
        try {
            files.writeQuarantine(newKey, bytes);
            files.promoteToVault(newKey);
        } catch (IOException e) {
            files.deleteObject(newKey);
            return AuthService.err(500, "Failed to store replacement file.");
        }
        db.exec("UPDATE documents SET object_key=" + SqliteDb.sqlText(newKey)
                + ", original_filename=" + SqliteDb.sqlText(safeName)
                + ", mime_type=" + SqliteDb.sqlText(vr.mimeType())
                + ", byte_size=" + SqliteDb.sqlInt(bytes.length)
                + ", sha256=" + SqliteDb.sqlText(vr.sha256())
                + ", page_count=" + SqliteDb.sqlInt(vr.pageCount())
                + ", scan_notes=" + SqliteDb.sqlText(vr.notes())
                + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id=" + SqliteDb.sqlText(documentId) + ";");
        files.deleteObject(oldKey);
        auth.recordAudit(ctx.userId(), "document.replaced", "document", documentId, Json.map("bytes", bytes.length));
        return Json.map("ok", true, "originalFilename", safeName, "byteSize", bytes.length);
    }

    // ---- Household & Explicit Sharing ----
    public Map<String, Object> getHouseholdOverview(AuthService.SessionContext ctx) {
        String uid = ctx.userId();
        Map<String, Object> hh = ensureHousehold(uid, ctx.fullName());
        String hhId = String.valueOf(hh.get("id"));
        List<Map<String, Object>> members = db.query(
                "SELECT hm.id, hm.role, hm.relationship, hm.user_id, hm.created_at, p.email, p.full_name "
                        + "FROM household_memberships hm JOIN profiles p ON p.id = hm.user_id "
                        + "WHERE hm.household_id = " + SqliteDb.sqlText(hhId) + " AND hm.revoked_at IS NULL;"
        );
        List<Map<String, Object>> invites = db.query(
                "SELECT id, recipient_email, role, relationship, status, expires_at, created_at FROM household_invitations "
                        + "WHERE household_id = " + SqliteDb.sqlText(hhId) + " ORDER BY created_at DESC;"
        );
        List<Map<String, Object>> pendingForMe = db.query(
                "SELECT hi.id, hi.role, hi.relationship, hi.expires_at, h.name AS household_name, p.full_name AS invited_by_name "
                        + "FROM household_invitations hi JOIN households h ON h.id = hi.household_id JOIN profiles p ON p.id = hi.invited_by "
                        + "WHERE hi.recipient_email = " + SqliteDb.sqlText(ctx.email()) + " AND hi.status = 'pending';"
        );
        List<Map<String, Object>> sharedWithMe = listAuthorizedProducts(ctx, null, "all", "name_asc", false)
                .stream().filter(p -> !"owner".equals(p.get("access_role"))).toList();
        return Json.map(
                "household", hh,
                "members", members,
                "invitations", invites,
                "pendingForMe", pendingForMe,
                "sharedWithMe", sharedWithMe
        );
    }

    public Map<String, Object> createInvitation(AuthService.SessionContext ctx, String recipientEmailRaw, String role, String relationship) {
        if (recipientEmailRaw == null || !recipientEmailRaw.contains("@")) {
            return AuthService.err(400, "Enter a valid recipient email.");
        }
        String recipient = recipientEmailRaw.trim().toLowerCase(Locale.ROOT);
        if (recipient.equalsIgnoreCase(ctx.email())) {
            return AuthService.err(400, "You cannot invite your own email address.");
        }
        if (!Set.of("viewer", "editor").contains(role)) role = "viewer";

        Map<String, Object> hh = ensureHousehold(ctx.userId(), ctx.fullName());
        String hhId = String.valueOf(hh.get("id"));
        String invId = SecurityUtil.uuid();
        String rawToken = SecurityUtil.randomToken(24);
        String tokenHash = SecurityUtil.sha256Hex(rawToken);
        String now = DateService.nowIso();
        String expires = Instant.now().plus(Duration.ofDays(7)).toString();

        db.exec("INSERT INTO household_invitations (id, household_id, invited_by, recipient_email, role, relationship, token_hash, status, expires_at, created_at) VALUES ("
                + SqliteDb.sqlText(invId) + ", " + SqliteDb.sqlText(hhId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                + SqliteDb.sqlText(recipient) + ", " + SqliteDb.sqlText(role) + ", " + SqliteDb.sqlText(relationship) + ", "
                + SqliteDb.sqlText(tokenHash) + ", 'pending', " + SqliteDb.sqlText(expires) + ", " + SqliteDb.sqlText(now) + ");");
        auth.recordAudit(ctx.userId(), "household.invite_created", "household_invitation", invId, Json.map("role", role));

        return Json.map(
                "ok", true,
                "invitationId", invId,
                "status", "pending",
                "expiresAt", expires,
                "inviteTokenDev", config.emailEnabled ? null : rawToken,
                "deliveryNote", config.emailEnabled
                        ? "Invitation email queued."
                        : "Email provider is not configured. Share the one-time invite token directly for local testing (bound strictly to " + recipient + ")."
        );
    }

    public Map<String, Object> acceptInvitation(AuthService.SessionContext ctx, String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return AuthService.err(400, "Invitation token is required.");
        String hash = SecurityUtil.sha256Hex(rawToken.trim());
        Map<String, Object> inv = db.queryOne("SELECT * FROM household_invitations WHERE token_hash = " + SqliteDb.sqlText(hash) + ";");
        if (inv == null) return AuthService.err(404, "Invitation not found.");
        if (!"pending".equals(Json.strOrEmpty(inv, "status"))) {
            return AuthService.err(409, "This invitation has already been used or revoked.");
        }
        if (Instant.parse(String.valueOf(inv.get("expires_at"))).isBefore(Instant.now())) {
            db.exec("UPDATE household_invitations SET status='expired' WHERE id=" + SqliteDb.sqlText(String.valueOf(inv.get("id"))) + ";");
            return AuthService.err(410, "This invitation has expired.");
        }
        // Bound strictly to recipient email!
        if (!ctx.email().equalsIgnoreCase(Json.strOrEmpty(inv, "recipient_email"))) {
            return AuthService.err(403, "This invitation is bound to a different email address.");
        }
        String now = DateService.nowIso();
        db.execTx(
                "UPDATE household_invitations SET status='accepted', accepted_by=" + SqliteDb.sqlText(ctx.userId())
                        + ", accepted_at=" + SqliteDb.sqlText(now) + " WHERE id=" + SqliteDb.sqlText(String.valueOf(inv.get("id"))),
                "INSERT INTO household_memberships (id, household_id, user_id, role, relationship, invited_by, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(String.valueOf(inv.get("household_id"))) + ", "
                        + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(String.valueOf(inv.get("role"))) + ", "
                        + SqliteDb.sqlText(Json.strVal(inv, "relationship")) + ", "
                        + SqliteDb.sqlText(String.valueOf(inv.get("invited_by"))) + ", " + SqliteDb.sqlText(now) + ") "
                        + "ON CONFLICT(household_id, user_id) DO UPDATE SET revoked_at=NULL, role=excluded.role"
        );
        return Json.map("ok", true, "message", "Joined household successfully.");
    }

    public Map<String, Object> revokeInvitation(AuthService.SessionContext ctx, String invitationId) {
        db.exec("UPDATE household_invitations SET status='revoked', revoked_at=" + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id=" + SqliteDb.sqlText(invitationId) + " AND invited_by=" + SqliteDb.sqlText(ctx.userId()) + ";");
        return Json.map("ok", true);
    }

    public Map<String, Object> shareProduct(AuthService.SessionContext ctx, String productId, String granteeEmailRaw, String role, List<String> documentIds) {
        if (!"owner".equals(getProductRole(ctx.userId(), productId))) {
            return AuthService.err(403, "Only the product owner can share this item.");
        }
        String email = granteeEmailRaw == null ? "" : granteeEmailRaw.trim().toLowerCase(Locale.ROOT);
        Map<String, Object> grantee = db.queryOne("SELECT id FROM profiles WHERE email = " + SqliteDb.sqlText(email) + " AND deleted_at IS NULL;");
        if (grantee == null) return AuthService.err(404, "Recipient account not found. Ask them to sign up first.");
        String granteeId = String.valueOf(grantee.get("id"));
        if (granteeId.equals(ctx.userId())) return AuthService.err(400, "You already own this product.");
        if (!Set.of("viewer", "editor").contains(role)) role = "viewer";

        String now = DateService.nowIso();
        List<String> stmts = new ArrayList<>();
        stmts.add("INSERT INTO product_access_grants (id, product_id, owner_id, grantee_user_id, role, revoked_at, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(productId) + ", "
                + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(granteeId) + ", "
                + SqliteDb.sqlText(role) + ", NULL, " + SqliteDb.sqlText(now) + ") "
                + "ON CONFLICT(product_id, grantee_user_id) DO UPDATE SET role=excluded.role, revoked_at=NULL");
        // Document sharing is STRICTLY opt-in per documentId — never implicit!
        if (documentIds != null) {
            for (String did : documentIds) {
                if (isDocumentOwner(ctx.userId(), did)) {
                    stmts.add("INSERT INTO document_access_grants (id, document_id, product_id, owner_id, grantee_user_id, revoked_at, created_at) VALUES ("
                            + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(did) + ", "
                            + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                            + SqliteDb.sqlText(granteeId) + ", NULL, " + SqliteDb.sqlText(now) + ") "
                            + "ON CONFLICT(document_id, product_id, grantee_user_id) DO UPDATE SET revoked_at=NULL");
                }
            }
        }
        db.execTx(stmts.toArray(new String[0]));
        auth.recordAudit(ctx.userId(), "product.shared", "product", productId, Json.map("role", role, "docsGranted", documentIds == null ? 0 : documentIds.size()));
        return Json.map("ok", true, "product", getProductDetail(ctx, productId));
    }

    public Map<String, Object> revokeProductShare(AuthService.SessionContext ctx, String productId, String granteeUserId) {
        if (!"owner".equals(getProductRole(ctx.userId(), productId))) {
            return AuthService.err(403, "Only the product owner can revoke sharing.");
        }
        String now = DateService.nowIso();
        db.execTx(
                "UPDATE product_access_grants SET revoked_at=" + SqliteDb.sqlText(now)
                        + " WHERE product_id=" + SqliteDb.sqlText(productId) + " AND grantee_user_id=" + SqliteDb.sqlText(granteeUserId),
                "UPDATE document_access_grants SET revoked_at=" + SqliteDb.sqlText(now)
                        + " WHERE product_id=" + SqliteDb.sqlText(productId) + " AND grantee_user_id=" + SqliteDb.sqlText(granteeUserId)
        );
        auth.recordAudit(ctx.userId(), "product.share_revoked", "product", productId, null);
        return Json.map("ok", true);
    }

    // ---- Authorization Helpers ----
    public String getProductRole(String userId, String productId) {
        Map<String, Object> p = db.queryOne("SELECT owner_id FROM products WHERE id = " + SqliteDb.sqlText(productId) + " AND deleted_at IS NULL;");
        if (p == null) return null;
        if (userId.equals(String.valueOf(p.get("owner_id")))) return "owner";
        Map<String, Object> g = db.queryOne("SELECT role FROM product_access_grants WHERE product_id = " + SqliteDb.sqlText(productId)
                + " AND grantee_user_id = " + SqliteDb.sqlText(userId) + " AND revoked_at IS NULL;");
        return g == null ? null : String.valueOf(g.get("role"));
    }

    public boolean isDocumentOwner(String userId, String docId) {
        Map<String, Object> d = db.queryOne("SELECT owner_id FROM documents WHERE id = " + SqliteDb.sqlText(docId) + " AND deleted_at IS NULL;");
        return d != null && userId.equals(String.valueOf(d.get("owner_id")));
    }

    public boolean canReadDocument(String userId, String docId) {
        if (isDocumentOwner(userId, docId)) return true;
        // Explicit document grant ONLY (and only if product access is also not revoked)
        long ok = db.count("SELECT COUNT(*) FROM document_access_grants dg "
                + "JOIN product_access_grants pg ON pg.product_id = dg.product_id AND pg.grantee_user_id = dg.grantee_user_id "
                + "WHERE dg.document_id = " + SqliteDb.sqlText(docId)
                + " AND dg.grantee_user_id = " + SqliteDb.sqlText(userId)
                + " AND dg.revoked_at IS NULL AND pg.revoked_at IS NULL;");
        return ok > 0;
    }

    private Map<String, Object> ensureHousehold(String userId, String fullName) {
        Map<String, Object> hh = db.queryOne("SELECT * FROM households WHERE owner_id = " + SqliteDb.sqlText(userId) + " LIMIT 1;");
        if (hh != null) return hh;
        String id = SecurityUtil.uuid();
        String name = (fullName == null || fullName.isBlank() ? "My" : fullName.split("\\s+")[0] + "'s") + " Household";
        String now = DateService.nowIso();
        db.execTx(
                "INSERT INTO households (id, name, owner_id, created_at, updated_at) VALUES ("
                        + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(name) + ", " + SqliteDb.sqlText(userId) + ", "
                        + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")",
                "INSERT OR IGNORE INTO household_memberships (id, household_id, user_id, role, relationship, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(userId)
                        + ", 'owner', 'Owner', " + SqliteDb.sqlText(now) + ")"
        );
        return db.queryOne("SELECT * FROM households WHERE id = " + SqliteDb.sqlText(id) + ";");
    }

    private Map<String, Object> enrichProduct(Map<String, Object> r, DateService.WarrantyEvaluation eval) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("evaluation", DateService.toMap(eval));
        m.put("status", eval.status());
        m.put("status_label", eval.statusLabel());
        m.put("effective_end_date", eval.effectiveEnd());
        m.put("formatted_end", eval.formattedEnd());
        m.put("countdown_text", eval.countdownText());
        m.put("date_source_label", eval.dateSourceLabel());
        m.put("createdAt", r.get("created_at"));
        Long priceMinor = Json.longVal(r, "purchase_price_minor");
        m.put("priceFormatted", priceMinor == null ? null : DateService.formatMoneyMinor(priceMinor, Json.strOrEmpty(r, "currency")));
        return m;
    }
}
