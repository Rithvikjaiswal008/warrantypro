package warrantypro;

import java.util.*;

/**
 * Stage 3 partner integration boundaries.
 * - Disabled from public navigation when PARTNERS_ENABLED=false.
 * - Booking requests stay `pending_partner` until a partner confirms and returns a reference.
 * - Double booking prevented by database unique partial index.
 * - Extensions NEVER show active coverage until eligibility, terms, verified payment, and policy issuance reference all succeed.
 */
public final class PartnerSandbox {
    private final SqliteDb db;
    private final VaultService vault;
    private final AppConfig config;

    public PartnerSandbox(SqliteDb db, VaultService vault, AppConfig config) {
        this.db = db;
        this.vault = vault;
        this.config = config;
    }

    public List<Map<String, Object>> listVerifiedCenters(String brand, boolean includeSandbox) {
        StringBuilder sql = new StringBuilder("SELECT * FROM verified_service_centers WHERE 1=1");
        if (!includeSandbox) sql.append(" AND is_sandbox_fixture = 0");
        if (brand != null && !brand.isBlank()) sql.append(" AND LOWER(brand) = LOWER(").append(SqliteDb.sqlText(brand)).append(")");
        sql.append(" ORDER BY brand, name;");
        return db.query(sql.toString());
    }

    public Map<String, Object> requestBooking(AuthService.SessionContext ctx, String productId, String centerId, String date, String slot, String issue) {
        if (!config.partnersEnabled && !config.partnerSandboxMode) {
            return AuthService.err(503, "Partner booking is not active. Use verified contact and directions links directly.");
        }
        if (vault.getProductRole(ctx.userId(), productId) == null) {
            return AuthService.err(403, "Product not found or not authorized.");
        }
        if (DateService.parseDate(date) == null || slot == null || slot.isBlank() || issue == null || issue.isBlank()) {
            return AuthService.err(400, "Valid date, time slot, and issue description are required.");
        }
        Map<String, Object> center = db.queryOne("SELECT * FROM verified_service_centers WHERE id = " + SqliteDb.sqlText(centerId) + ";");
        if (center == null) return AuthService.err(404, "Service center not found.");

        String id = SecurityUtil.uuid();
        String now = DateService.nowIso();
        // NEVER mark confirmed without a real partner confirmation reference!
        try {
            db.exec("INSERT INTO booking_requests (id, owner_id, product_id, service_center_id, requested_date, requested_slot, issue, status, is_sandbox, created_at, updated_at) VALUES ("
                    + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(productId) + ", "
                    + SqliteDb.sqlText(centerId) + ", " + SqliteDb.sqlText(date) + ", " + SqliteDb.sqlText(slot) + ", "
                    + SqliteDb.sqlText(issue) + ", 'pending_partner', " + SqliteDb.sqlBool(config.partnerSandboxMode) + ", "
                    + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");
        } catch (SqliteDb.DbException e) {
            if (e.isUniqueConstraint()) {
                return AuthService.err(409, "That slot already has a pending or confirmed request. Choose a different time.");
            }
            throw e;
        }
        return Json.map("ok", true, "bookingId", id, "status", "pending_partner",
                "message", "Request submitted and pending partner confirmation. No appointment is confirmed yet.");
    }

    public Map<String, Object> failBooking(String bookingId, String reason) {
        db.exec("UPDATE booking_requests SET status='failed', failure_reason=" + SqliteDb.sqlText(reason)
                + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso()) + " WHERE id=" + SqliteDb.sqlText(bookingId) + ";");
        return Json.map("ok", true, "status", "failed");
    }

    public Map<String, Object> createExtensionOrder(AuthService.SessionContext ctx, String productId, String provider, String planCode, int months, long amountMinor, boolean eligibilityChecked, boolean termsAccepted) {
        if (!config.partnersEnabled && !config.partnerSandboxMode) {
            return AuthService.err(503, "Extended warranty partner purchases are not active yet.");
        }
        if (vault.getProductRole(ctx.userId(), productId) == null) return AuthService.err(403, "Not authorized.");
        if (!eligibilityChecked || !termsAccepted) {
            return AuthService.err(400, "Eligibility check and explicit terms acceptance are required before creating an order.");
        }
        String id = SecurityUtil.uuid();
        String now = DateService.nowIso();
        db.exec("INSERT INTO extension_orders (id, owner_id, product_id, provider_name, plan_code, duration_months, amount_minor, currency, eligibility_checked, terms_accepted_at, payment_status, policy_status, is_sandbox, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(productId) + ", "
                + SqliteDb.sqlText(provider) + ", " + SqliteDb.sqlText(planCode) + ", " + SqliteDb.sqlInt(months) + ", "
                + SqliteDb.sqlInt(amountMinor) + ", 'INR', 1, " + SqliteDb.sqlText(now) + ", 'unpaid', 'not_issued', "
                + SqliteDb.sqlBool(config.partnerSandboxMode) + ", " + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");
        return Json.map("ok", true, "orderId", id, "paymentStatus", "unpaid", "policyStatus", "not_issued", "coverageActive", false);
    }

    public Map<String, Object> getExtensionOrder(String orderId) {
        Map<String, Object> o = db.queryOne("SELECT * FROM extension_orders WHERE id = " + SqliteDb.sqlText(orderId) + ";");
        if (o == null) return null;
        boolean coverageActive = "verified_paid".equals(o.get("payment_status"))
                && "issued".equals(o.get("policy_status"))
                && o.get("policy_reference") != null;
        Map<String, Object> m = new LinkedHashMap<>(o);
        m.put("coverageActive", coverageActive);
        return m;
    }

    public List<Map<String, Object>> listBookings(AuthService.SessionContext ctx) {
        return db.query("SELECT b.*, p.name AS product_name, c.name AS center_name, c.city AS center_city "
                + "FROM booking_requests b "
                + "JOIN products p ON p.id = b.product_id "
                + "JOIN verified_service_centers c ON c.id = b.service_center_id "
                + "WHERE b.owner_id = " + SqliteDb.sqlText(ctx.userId())
                + " ORDER BY b.created_at DESC LIMIT 50;");
    }

    public List<Map<String, Object>> listBookedSlots(String centerId, String date) {
        return db.query("SELECT requested_slot, status FROM booking_requests WHERE service_center_id = "
                + SqliteDb.sqlText(centerId) + " AND requested_date = " + SqliteDb.sqlText(date)
                + " AND status IN ('pending_partner','confirmed');");
    }

    public List<Map<String, Object>> listExtensionOrders(AuthService.SessionContext ctx) {
        List<Map<String, Object>> rows = db.query("SELECT e.*, p.name AS product_name "
                + "FROM extension_orders e JOIN products p ON p.id = e.product_id "
                + "WHERE e.owner_id = " + SqliteDb.sqlText(ctx.userId())
                + " ORDER BY e.created_at DESC LIMIT 50;");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> o : rows) {
            boolean active = "verified_paid".equals(o.get("payment_status"))
                    && "issued".equals(o.get("policy_status"))
                    && o.get("policy_reference") != null;
            Map<String, Object> m = new LinkedHashMap<>(o);
            m.put("coverageActive", active);
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> listCommunityReviews(boolean includeSandbox) {
        String filter = includeSandbox ? "" : " AND is_sandbox_fixture = 0";
        return db.query("SELECT id, author_display, center_name, rating, body, is_sandbox_fixture, created_at "
                + "FROM community_reviews WHERE moderation_status = 'published'" + filter
                + " ORDER BY created_at DESC LIMIT 50;");
    }

    public List<Map<String, Object>> listCommunityTips(boolean includeSandbox) {
        String filter = includeSandbox ? "" : " AND is_sandbox_fixture = 0";
        return db.query("SELECT id, title, body, is_sandbox_fixture, created_at FROM community_tips WHERE 1=1"
                + filter + " ORDER BY created_at DESC LIMIT 20;");
    }

    public Map<String, Object> addCommunityReview(AuthService.SessionContext ctx, String centerName, int rating, String body) {
        if (!config.communityEnabled) return AuthService.err(403, "Community reviews are disabled.");
        if (centerName == null || centerName.isBlank() || body == null || body.trim().length() < 8) {
            return AuthService.err(400, "Enter a service centre name and at least 8 characters for your review.");
        }
        int r = Math.max(1, Math.min(5, rating));
        String id = SecurityUtil.uuid();
        String author = ctx.fullName().isBlank() ? "Verified Member" : ctx.fullName().split("\\s+")[0];
        String now = DateService.nowIso();
        db.exec("INSERT INTO community_reviews (id, author_user_id, author_display, center_name, rating, body, moderation_status, is_sandbox_fixture, created_at) VALUES ("
                + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                + SqliteDb.sqlText(author) + ", " + SqliteDb.sqlText(centerName.trim()) + ", "
                + SqliteDb.sqlInt(r) + ", " + SqliteDb.sqlText(body.trim()) + ", 'published', "
                + SqliteDb.sqlBool(config.partnerSandboxMode) + ", " + SqliteDb.sqlText(now) + ");");
        return Json.map("ok", true, "id", id);
    }

    public Map<String, Object> reportCommunityItem(AuthService.SessionContext ctx, String targetType, String targetId, String reason) {
        if (targetId == null || reason == null || reason.isBlank()) return AuthService.err(400, "Report reason is required.");
        db.exec("INSERT INTO community_reports (id, reporter_user_id, target_type, target_id, reason, status, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                + SqliteDb.sqlText(targetType == null ? "review" : targetType) + ", "
                + SqliteDb.sqlText(targetId) + ", " + SqliteDb.sqlText(reason.trim()) + ", 'open', "
                + SqliteDb.sqlText(DateService.nowIso()) + ");");
        return Json.map("ok", true, "message", "Report submitted for moderation review.");
    }
}
