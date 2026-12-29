package warrantypro;

import java.time.*;
import java.util.*;

/**
 * Service history, claim preparation checklists, support tickets, help FAQs, and MFA-protected Ops dashboard.
 */
public final class SupportService {
    private static final List<Map<String, Object>> HELP_FAQS = List.of(
            Json.map("id", "add", "q", "How do I add my first product?", "a", "Tap Add (on mobile) or Add product (on desktop). Choose Scan invoice to upload a receipt or Enter manually to type purchase and warranty dates directly."),
            Json.map("id", "dates", "q", "How are warranty expiry dates calculated?", "a", "A confirmed printed end date always takes precedence. If you enter a duration in months, we clamp to the last valid calendar day (for example, 31 Jan 2026 + 1 month estimates 28 Feb 2026). If terms are unknown, we never guess 12 months."),
            Json.map("id", "scan", "q", "What happens when I upload an invoice?", "a", "Files up to 20 MB (JPG, PNG, PDF) are checked in private storage. Selectable PDF text is extracted first. Image OCR requires Tesseract on the worker. You review and edit every draft field before saving."),
            Json.map("id", "reminders", "q", "Which expiry reminders will I receive?", "a", "In-app reminders work out of the box at configurable 30, 14, 7, and 1 day thresholds in your local timezone. Email reminders require verified email opt-in and a configured email sender. Unknown dates never schedule alerts."),
            Json.map("id", "sharing", "q", "Does sharing a product share my entire invoice?", "a", "No. Products are private by default. Sharing a product never implicitly reveals linked invoices — you grant document access explicitly per file and can revoke access at any time."),
            Json.map("id", "claim", "q", "Does Prepare claim submit a claim to the brand?", "a", "No. Prepare claim builds an editable checklist and downloadable summary of the documents to take to the service centre. It clearly distinguishes a draft from a claim you filed with the manufacturer."),
            Json.map("id", "ai", "q", "Is AI required to use WarrantyPro?", "a", "No. Manual entry, private document retrieval, search, service history, and reminders work independently of AI. When enabled and consented, AI assists with questions and cites your authorized records."),
            Json.map("id", "delete", "q", "How do I export or delete my account?", "a", "Go to Settings to export your records as JSON or permanently delete your account and linked files after re-entering your password.")
    );

    private final SqliteDb db;
    private final VaultService vault;
    private final AuthService auth;
    private final AppConfig config;

    public SupportService(SqliteDb db, VaultService vault, AuthService auth, AppConfig config) {
        this.db = db;
        this.vault = vault;
        this.auth = auth;
        this.config = config;
    }

    public List<Map<String, Object>> searchFaqs(String query) {
        if (query == null || query.isBlank()) return HELP_FAQS;
        String q = query.trim().toLowerCase(Locale.ROOT);
        return HELP_FAQS.stream()
                .filter(f -> (Json.strOrEmpty(f, "q") + " " + Json.strOrEmpty(f, "a")).toLowerCase(Locale.ROOT).contains(q))
                .toList();
    }

    // ---- Service History ----
    public Map<String, Object> addServiceRecord(AuthService.SessionContext ctx, String productId, Map<String, Object> body) {
        String role = vault.getProductRole(ctx.userId(), productId);
        if (role == null || "viewer".equals(role)) {
            return AuthService.err(403, "You do not have permission to log service history for this product.");
        }
        String serviceDate = Json.strVal(body, "serviceDate");
        String provider = Json.strVal(body, "providerName");
        String issue = Json.strVal(body, "issue");
        if (serviceDate == null || DateService.parseDate(serviceDate) == null || provider == null || issue == null) {
            return AuthService.err(400, "Service date, provider, and issue are required.");
        }
        long costMinor = Json.longVal(body, "costMinor") == null ? 0L : Math.max(0L, Json.longVal(body, "costMinor"));
        String outcome = Json.strVal(body, "outcome") != null ? Json.strVal(body, "outcome") : "completed";
        String docId = Json.strVal(body, "supportingDocumentId");
        if (docId != null && !vault.canReadDocument(ctx.userId(), docId)) docId = null;

        String id = SecurityUtil.uuid();
        String now = DateService.nowIso();
        db.exec("INSERT INTO service_records (id, product_id, owner_id, service_date, provider_name, issue, cost_minor, currency, outcome, notes, supporting_document_id, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                + SqliteDb.sqlText(serviceDate) + ", " + SqliteDb.sqlText(provider) + ", " + SqliteDb.sqlText(issue) + ", "
                + SqliteDb.sqlInt(costMinor) + ", " + SqliteDb.sqlText(ctx.currency()) + ", "
                + SqliteDb.sqlText(outcome) + ", " + SqliteDb.sqlText(Json.strVal(body, "notes")) + ", "
                + SqliteDb.sqlText(docId) + ", " + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");
        return Json.map("ok", true, "id", id, "product", vault.getProductDetail(ctx, productId));
    }

    public Map<String, Object> deleteServiceRecord(AuthService.SessionContext ctx, String recordId) {
        Map<String, Object> row = db.queryOne("SELECT product_id, owner_id FROM service_records WHERE id = " + SqliteDb.sqlText(recordId) + ";");
        if (row == null) return AuthService.err(404, "Service record not found.");
        String pid = String.valueOf(row.get("product_id"));
        String role = vault.getProductRole(ctx.userId(), pid);
        if (!ctx.userId().equals(String.valueOf(row.get("owner_id"))) && !"owner".equals(role)) {
            return AuthService.err(403, "Not authorized to delete this service record.");
        }
        db.exec("DELETE FROM service_records WHERE id = " + SqliteDb.sqlText(recordId) + ";");
        return Json.map("ok", true);
    }

    public Map<String, Object> deleteClaimDraft(AuthService.SessionContext ctx, String draftId) {
        Map<String, Object> row = db.queryOne("SELECT owner_id FROM claim_drafts WHERE id = " + SqliteDb.sqlText(draftId) + ";");
        if (row == null) return AuthService.err(404, "Claim draft not found.");
        if (!ctx.userId().equals(String.valueOf(row.get("owner_id")))) {
            return AuthService.err(403, "Not authorized to delete this claim draft.");
        }
        db.exec("DELETE FROM claim_drafts WHERE id = " + SqliteDb.sqlText(draftId) + ";");
        return Json.map("ok", true);
    }

    // ---- Claim Preparation ----
    public Map<String, Object> createClaimDraft(AuthService.SessionContext ctx, String productId, Map<String, Object> body) {
        Map<String, Object> product = vault.getProductDetail(ctx, productId);
        if (product == null) return AuthService.err(404, "Product not found.");
        String issue = Json.strVal(body, "issueSummary");
        if (issue == null) return AuthService.err(400, "Describe the issue for your claim checklist.");

        List<Map<String, Object>> checklist = List.of(
                Json.map("item", "Purchase invoice / proof of purchase", "done", false),
                Json.map("item", "Warranty card or printed terms", "done", false),
                Json.map("item", "Device serial / model number noted (" + Json.strOrEmpty(product, "model_number") + ")", "done", false),
                Json.map("item", "Photos or short video showing the defect", "done", false),
                Json.map("item", "Back up personal data / remove SIM & accessories", "done", false),
                Json.map("item", "Government photo ID (if requested by service centre)", "done", false)
        );
        Object customChecklist = body.get("checklist");
        if (customChecklist instanceof List<?> l && !l.isEmpty()) {
            checklist = castList(l);
        }

        List<String> selectedDocIds = new ArrayList<>();
        if (body.get("selectedDocumentIds") instanceof List<?> docs) {
            for (Object d : docs) {
                String did = String.valueOf(d);
                if (vault.canReadDocument(ctx.userId(), did)) selectedDocIds.add(did);
            }
        }

        String id = SecurityUtil.uuid();
        String now = DateService.nowIso();
        db.exec("INSERT INTO claim_drafts (id, product_id, owner_id, status, issue_summary, checklist_json, selected_document_ids_json, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'draft', "
                + SqliteDb.sqlText(issue) + ", " + SqliteDb.sqlText(Json.stringify(checklist)) + ", "
                + SqliteDb.sqlText(Json.stringify(selectedDocIds)) + ", " + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");
        return Json.map("ok", true, "id", id, "status", "draft", "product", vault.getProductDetail(ctx, productId));
    }

    public Map<String, Object> updateClaimDraft(AuthService.SessionContext ctx, String draftId, Map<String, Object> body) {
        Map<String, Object> existing = db.queryOne("SELECT * FROM claim_drafts WHERE id = " + SqliteDb.sqlText(draftId)
                + " AND owner_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (existing == null) return AuthService.err(404, "Claim draft not found.");
        String status = Json.strOrEmpty(body, "status");
        if (!Set.of("draft", "filed_externally", "closed").contains(status)) status = Json.strOrEmpty(existing, "status");
        String ref = Json.strVal(body, "manufacturerRef");
        String filedAt = "filed_externally".equals(status) && existing.get("filed_at") == null ? DateService.nowIso() : Json.strVal(existing, "filed_at");
        String checklistJson = body.get("checklist") instanceof List<?> ? Json.stringify(body.get("checklist")) : Json.strOrEmpty(existing, "checklist_json");
        db.exec("UPDATE claim_drafts SET status=" + SqliteDb.sqlText(status)
                + ", manufacturer_ref=" + SqliteDb.sqlText(ref)
                + ", filed_at=" + SqliteDb.sqlText(filedAt)
                + ", checklist_json=" + SqliteDb.sqlText(checklistJson)
                + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id=" + SqliteDb.sqlText(draftId) + ";");
        return Json.map("ok", true, "status", status);
    }

    public String buildClaimSummaryText(AuthService.SessionContext ctx, String draftId) {
        Map<String, Object> draft = db.queryOne("SELECT * FROM claim_drafts WHERE id = " + SqliteDb.sqlText(draftId)
                + " AND owner_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (draft == null) return null;
        Map<String, Object> p = vault.getProductDetail(ctx, String.valueOf(draft.get("product_id")));
        if (p == null) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("WARRANTYPRO CLAIM PREPARATION SUMMARY\n");
        sb.append("Status: ").append("draft".equals(draft.get("status")) ? "DRAFT (not yet filed with manufacturer)" : draft.get("status")).append("\n");
        if (draft.get("manufacturer_ref") != null) sb.append("Manufacturer Reference: ").append(draft.get("manufacturer_ref")).append("\n");
        sb.append("Generated: ").append(DateService.localToday(ctx.timezone())).append(" (").append(ctx.timezone()).append(")\n\n");
        sb.append("PRODUCT\n");
        sb.append("Name: ").append(Json.strOrEmpty(p, "name")).append("\n");
        sb.append("Brand: ").append(Json.strOrEmpty(p, "brand")).append("\n");
        sb.append("Category: ").append(Json.strOrEmpty(p, "category")).append("\n");
        sb.append("Model: ").append(Json.strOrEmpty(p, "model_number")).append("\n");
        sb.append("Serial: ").append(Json.strOrEmpty(p, "serial_number")).append("\n");
        sb.append("Purchase Date: ").append(Json.strOrEmpty(p, "purchase_date")).append("\n");
        sb.append("Warranty Status: ").append(Json.strOrEmpty(p, "status_label")).append(" — Ends ").append(Json.strOrEmpty(p, "formatted_end")).append(" (").append(Json.strOrEmpty(p, "date_source_label")).append(")\n\n");
        sb.append("ISSUE SUMMARY\n").append(Json.strOrEmpty(draft, "issue_summary")).append("\n\n");
        sb.append("CHECKLIST\n");
        try {
            List<Object> list = Json.parseArray(Json.strOrEmpty(draft, "checklist_json"));
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    boolean done = Boolean.TRUE.equals(m.get("done"));
                    sb.append(done ? "[x] " : "[ ] ").append(m.get("item")).append("\n");
                }
            }
        } catch (Exception ignored) {}
        sb.append("\nNote: Confirm actual coverage and service terms directly with the manufacturer or authorised service centre.\n");
        return sb.toString();
    }

    // ---- Support Tickets ----
    public Map<String, Object> createTicket(AuthService.SessionContext ctx, Map<String, Object> body) {
        String subject = Json.strVal(body, "subject");
        String description = Json.strVal(body, "description");
        if (subject == null || description == null) {
            return AuthService.err(400, "Subject and description are required.");
        }
        String category = Json.strOrEmpty(body, "category").isBlank() ? "Warranty Claim" : Json.strOrEmpty(body, "category");
        String priority = Json.strOrEmpty(body, "priority").toLowerCase(Locale.ROOT);
        if (!Set.of("low", "medium", "high", "critical").contains(priority)) priority = "medium";

        // Persist linked product ONLY if user is authorized to view it!
        String productId = Json.strVal(body, "productId");
        if (productId != null && vault.getProductRole(ctx.userId(), productId) == null) {
            return AuthService.err(403, "Cannot link a product you do not have access to.");
        }

        String id = SecurityUtil.uuid();
        long seq = db.count("SELECT COUNT(*) FROM tickets;") + 1L;
        String code = String.format("WP-%04d", seq);
        String now = DateService.nowIso();

        List<String> stmts = new ArrayList<>();
        stmts.add("INSERT INTO tickets (id, ticket_code, owner_id, product_id, category, priority, status, subject, description, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(code) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                + SqliteDb.sqlText(productId) + ", " + SqliteDb.sqlText(category) + ", " + SqliteDb.sqlText(priority) + ", 'open', "
                + SqliteDb.sqlText(subject) + ", " + SqliteDb.sqlText(description) + ", "
                + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")");
        stmts.add("INSERT INTO ticket_messages (id, ticket_id, author_user_id, author_role, body, created_at) VALUES ("
                + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(id) + ", " + SqliteDb.sqlText(ctx.userId())
                + ", 'user', " + SqliteDb.sqlText(description) + ", " + SqliteDb.sqlText(now) + ")");

        String attachmentDocId = Json.strVal(body, "attachmentDocumentId");
        if (attachmentDocId != null && vault.isDocumentOwner(ctx.userId(), attachmentDocId)) {
            stmts.add("INSERT INTO ticket_attachments (id, ticket_id, document_id, created_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(id) + ", "
                    + SqliteDb.sqlText(attachmentDocId) + ", " + SqliteDb.sqlText(now) + ")");
        }

        db.execTx(stmts.toArray(new String[0]));
        auth.recordAudit(ctx.userId(), "ticket.created", "ticket", id, Json.map("priority", priority, "hasProduct", productId != null));
        return Json.map("ok", true, "ticket", getTicket(ctx, id));
    }

    public List<Map<String, Object>> listTickets(AuthService.SessionContext ctx, String statusFilter) {
        String filter = (statusFilter == null || statusFilter.isBlank() || "all".equals(statusFilter))
                ? "" : " AND t.status = " + SqliteDb.sqlText(statusFilter);
        return db.query("SELECT t.*, p.name AS product_name, p.brand AS product_brand "
                + "FROM tickets t LEFT JOIN products p ON p.id = t.product_id "
                + "WHERE t.owner_id = " + SqliteDb.sqlText(ctx.userId()) + filter
                + " ORDER BY t.updated_at DESC;");
    }

    public Map<String, Object> getTicket(AuthService.SessionContext ctx, String ticketId) {
        boolean isStaffMfa = ctx.isOperator() && (!ctx.mfaEnabled() || ctx.mfaVerified());
        Map<String, Object> t = db.queryOne("SELECT t.*, p.name AS product_name, p.brand AS product_brand "
                + "FROM tickets t LEFT JOIN products p ON p.id = t.product_id "
                + "WHERE t.id = " + SqliteDb.sqlText(ticketId) + ";");
        if (t == null) return null;
        boolean isOwner = ctx.userId().equals(String.valueOf(t.get("owner_id")));
        if (!isOwner && !isStaffMfa) return null;

        List<Map<String, Object>> messages = db.query(
                "SELECT m.id, m.author_role, m.body, m.created_at, pr.full_name AS author_name "
                        + "FROM ticket_messages m LEFT JOIN profiles pr ON pr.id = m.author_user_id "
                        + "WHERE m.ticket_id = " + SqliteDb.sqlText(ticketId) + " ORDER BY m.created_at ASC;"
        );
        List<Map<String, Object>> attachments = db.query(
                "SELECT d.id, d.original_filename, d.mime_type, d.byte_size FROM ticket_attachments ta "
                        + "JOIN documents d ON d.id = ta.document_id WHERE ta.ticket_id = " + SqliteDb.sqlText(ticketId) + ";"
        );
        Map<String, Object> out = new LinkedHashMap<>(t);
        out.put("messages", messages);
        out.put("attachments", attachments);
        return out;
    }

    public Map<String, Object> replyTicket(AuthService.SessionContext ctx, String ticketId, String bodyText, boolean asStaff) {
        if (bodyText == null || bodyText.isBlank()) return AuthService.err(400, "Message body is required.");
        Map<String, Object> t = db.queryOne("SELECT owner_id, status FROM tickets WHERE id = " + SqliteDb.sqlText(ticketId) + ";");
        if (t == null) return AuthService.err(404, "Ticket not found.");
        boolean isOwner = ctx.userId().equals(String.valueOf(t.get("owner_id")));
        boolean isVerifiedOp = ctx.isOperator() && ctx.mfaEnabled() && ctx.mfaVerified();
        if (asStaff && !isVerifiedOp) return AuthService.err(403, "MFA-verified operator access required for staff replies.");
        if (!isOwner && !isVerifiedOp) return AuthService.err(403, "Not authorized for this ticket.");

        String role = asStaff ? "staff" : "user";
        String now = DateService.nowIso();
        String newStatus = asStaff ? "waiting_user" : ("resolved".equals(t.get("status")) ? "reopened" : String.valueOf(t.get("status")));

        db.execTx(
                "INSERT INTO ticket_messages (id, ticket_id, author_user_id, author_role, body, created_at) VALUES ("
                        + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ticketId) + ", "
                        + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(role) + ", "
                        + SqliteDb.sqlText(bodyText.trim()) + ", " + SqliteDb.sqlText(now) + ")",
                "UPDATE tickets SET status=" + SqliteDb.sqlText(newStatus) + ", updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE id=" + SqliteDb.sqlText(ticketId)
        );
        if (asStaff) {
            db.exec("INSERT INTO notifications (id, user_id, kind, title, body, link_path, created_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(String.valueOf(t.get("owner_id")))
                    + ", 'ticket_update', 'Staff reply on your support ticket', 'Open Help -> Tickets to read the response.', '/help/tickets', "
                    + SqliteDb.sqlText(now) + ");");
        }
        return Json.map("ok", true, "ticket", getTicket(ctx, ticketId));
    }

    public Map<String, Object> updateTicketStatus(AuthService.SessionContext ctx, String ticketId, String newStatus, String assignToMe) {
        if (!Set.of("open", "in_progress", "waiting_user", "resolved", "reopened").contains(newStatus)) {
            return AuthService.err(400, "Invalid ticket status.");
        }
        Map<String, Object> t = db.queryOne("SELECT owner_id FROM tickets WHERE id = " + SqliteDb.sqlText(ticketId) + ";");
        if (t == null) return AuthService.err(404, "Ticket not found.");
        boolean isOwner = ctx.userId().equals(String.valueOf(t.get("owner_id")));
        boolean isVerifiedOp = ctx.isOperator() && ctx.mfaEnabled() && ctx.mfaVerified();
        if (!isOwner && !isVerifiedOp) return AuthService.err(403, "Not authorized.");
        if (!isVerifiedOp && !Set.of("resolved", "reopened").contains(newStatus)) {
            return AuthService.err(403, "Only staff can assign or move tickets to in progress.");
        }
        String now = DateService.nowIso();
        String resolvedAt = "resolved".equals(newStatus) ? SqliteDb.sqlText(now) : "NULL";
        String assignClause = (isVerifiedOp && "true".equals(assignToMe)) ? ", assigned_to_user_id=" + SqliteDb.sqlText(ctx.userId()) : "";
        db.exec("UPDATE tickets SET status=" + SqliteDb.sqlText(newStatus)
                + ", resolved_at=" + resolvedAt + assignClause + ", updated_at=" + SqliteDb.sqlText(now)
                + " WHERE id=" + SqliteDb.sqlText(ticketId) + ";");
        return Json.map("ok", true, "ticket", getTicket(ctx, ticketId));
    }

    // ---- MFA-Protected Operations Console (NO invoice/file/chat/PII browsing) ----
    public Map<String, Object> getOpsSummary(AuthService.SessionContext ctx, int days) {
        if (!ctx.isOperator()) return AuthService.err(403, "Operator access required.");
        if (!ctx.mfaEnabled() || !ctx.mfaVerified()) {
            return Json.map("ok", false, "status", 403, "mfaRequired", true,
                    "error", "Multi-factor authentication (TOTP) is required to access the operations console.");
        }
        int windowDays = Math.max(1, Math.min(365, days));
        String since = Instant.now().minus(Duration.ofDays(windowDays)).toString();

        long signups = db.count("SELECT COUNT(*) FROM profiles WHERE created_at >= " + SqliteDb.sqlText(since) + ";");
        long firstProd = db.count("SELECT COUNT(DISTINCT user_bucket) FROM analytics_events WHERE event_name='first_product_saved' AND created_at >= " + SqliteDb.sqlText(since) + ";");
        long secondProd = db.count("SELECT COUNT(DISTINCT user_bucket) FROM analytics_events WHERE event_name='second_product_saved' AND created_at >= " + SqliteDb.sqlText(since) + ";");
        long scansReviewed = db.count("SELECT COUNT(*) FROM analytics_events WHERE event_name='scan_reviewed' AND created_at >= " + SqliteDb.sqlText(since) + ";");
        long fieldCorrections = db.count("SELECT COALESCE(SUM(numeric_value), 0) FROM analytics_events WHERE event_name='scan_field_corrections' AND created_at >= " + SqliteDb.sqlText(since) + ";");
        long invoicesRetrieved = db.count("SELECT COUNT(*) FROM analytics_events WHERE event_name='invoice_retrieved' AND created_at >= " + SqliteDb.sqlText(since) + ";");
        long remDelivered = db.count("SELECT COUNT(*) FROM delivery_attempts WHERE state='delivered' AND updated_at >= " + SqliteDb.sqlText(since) + ";");
        long remAccepted = db.count("SELECT COUNT(*) FROM delivery_attempts WHERE state='accepted' AND updated_at >= " + SqliteDb.sqlText(since) + ";");
        long remFailed = db.count("SELECT COUNT(*) FROM delivery_attempts WHERE state='failed' AND updated_at >= " + SqliteDb.sqlText(since) + ";");
        long unresolvedTickets = db.count("SELECT COUNT(*) FROM tickets WHERE status IN ('open','in_progress','waiting_user','reopened');");
        long aiCostMicros = db.count("SELECT COALESCE(SUM(estimated_cost_micros_usd), 0) FROM ai_usage_events WHERE created_at >= " + SqliteDb.sqlText(since) + ";");
        long aiErrors = db.count("SELECT COUNT(*) FROM ai_usage_events WHERE status != 'ok' AND created_at >= " + SqliteDb.sqlText(since) + ";");

        List<Map<String, Object>> ticketQueue = db.query(
                "SELECT id, ticket_code, category, priority, status, subject, assigned_to_user_id, created_at, updated_at FROM tickets ORDER BY updated_at DESC LIMIT 30;"
        );
        List<Map<String, Object>> recentAudits = db.query(
                "SELECT action, entity_type, metadata_redacted, created_at FROM audit_events ORDER BY created_at DESC LIMIT 25;"
        );

        return Json.map(
                "ok", true,
                "reportingPeriod", "Last " + windowDays + " days",
                "since", since,
                "privacyNote", "Aggregate metrics only. Invoice text, uploaded files, chat transcripts, serial numbers, and personal contact details are excluded.",
                "metrics", Json.map(
                        "signups", signups,
                        "firstProductUsers", firstProd,
                        "firstProductRate", ratio(firstProd, signups),
                        "secondProductUsers", secondProd,
                        "secondProductRate", ratio(secondProd, firstProd),
                        "scansReviewed", scansReviewed,
                        "fieldCorrections", fieldCorrections,
                        "invoicesRetrieved", invoicesRetrieved,
                        "remindersDelivered", remDelivered,
                        "remindersAccepted", remAccepted,
                        "remindersFailed", remFailed,
                        "reminderFailureRate", ratio(remFailed, remDelivered + remAccepted + remFailed),
                        "unresolvedTickets", unresolvedTickets,
                        "aiEstimatedCostUsd", String.format(Locale.US, "%.4f", aiCostMicros / 1_000_000.0),
                        "aiNonOkCalls", aiErrors
                ),
                "ticketQueue", ticketQueue,
                "auditEvents", recentAudits
        );
    }

    private static Map<String, Object> ratio(long num, long denom) {
        return Json.map("numerator", num, "denominator", denom, "percent", denom == 0 ? null : Math.round((num * 1000.0) / denom) / 10.0);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(List<?> l) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : l) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        return out;
    }
}
