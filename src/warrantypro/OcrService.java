package warrantypro;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Real document scanning pipeline:
 * 1. Requires a real uploaded file (never returns mock Samsung tablet!).
 * 2. Validates file signature, size & page limits.
 * 3. Extracts selectable PDF text first.
 * 4. Uses Tesseract OCR worker if binary is available for images/scanned PDFs.
 * 5. Reports honest `ocr_unavailable` status with manual save fallback when OCR binary is missing.
 * 6. Optional consent-gated OpenLLM structuring of necessary text.
 * 7. Commits selected reviewed items & document links atomically with idempotency key.
 */
public final class OcrService {
    private final SqliteDb db;
    private final FileValidator files;
    private final VaultService vault;
    private final OpenLlmAdapter llm;
    private final AuthService auth;
    private final AppConfig config;

    public OcrService(SqliteDb db, FileValidator files, VaultService vault, OpenLlmAdapter llm, AuthService auth, AppConfig config) {
        this.db = db;
        this.files = files;
        this.vault = vault;
        this.llm = llm;
        this.auth = auth;
        this.config = config;
    }

    public Map<String, Object> scanUploadedFile(AuthService.SessionContext ctx, String filename, byte[] bytes, boolean allowAiStructuring) {
        if (bytes == null || bytes.length == 0) {
            return AuthService.err(400, "No file uploaded. Attach a JPG, PNG, or PDF invoice to scan.");
        }
        Map<String, Object> up = vault.uploadDocument(ctx, filename, bytes, "invoice", null);
        if (!Json.boolVal(up, "ok", false)) return up;

        @SuppressWarnings("unchecked")
        Map<String, Object> doc = (Map<String, Object>) up.get("document");
        String docId = String.valueOf(doc.get("id"));
        String mime = String.valueOf(doc.get("mimeType"));
        return runExtractionJob(ctx, docId, mime, bytes, allowAiStructuring);
    }

    public Map<String, Object> runExtractionJob(AuthService.SessionContext ctx, String documentId, String mime, byte[] bytes, boolean allowAiStructuring) {
        String jobId = SecurityUtil.uuid();
        String now = DateService.nowIso();
        // Verify consent snapshot from DB
        Map<String, Object> pref = db.queryOne("SELECT ai_extraction_consent FROM reminder_preferences WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        boolean consentGranted = allowAiStructuring && pref != null && Json.boolVal(pref, "ai_extraction_consent", false);

        db.exec("INSERT INTO extraction_jobs (id, owner_id, document_id, status, engine, llm_used, llm_consent_snapshot, attempts, created_at, updated_at) VALUES ("
                + SqliteDb.sqlText(jobId) + ", " + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(documentId)
                + ", 'processing', 'pending', 0, " + SqliteDb.sqlBool(consentGranted) + ", 1, "
                + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ");");

        List<PdfTextExtractor.PageText> pages = List.of();
        String engine = "none";
        String status = "needs_review";
        String errorMsg = null;

        try {
            if ("application/pdf".equals(mime)) {
                if (config.isPdftotextAvailable()) {
                    pages = runPdftotextOnPdf(bytes);
                    if (!pages.isEmpty()) engine = "pdftotext";
                }
                if (pages.isEmpty()) {
                    pages = PdfTextExtractor.extract(bytes);
                    if (!pages.isEmpty()) engine = "pdf_text";
                }
                if (pages.isEmpty() && config.isTesseractAvailable() && !config.ocrPdftoppmPath.isBlank()) {
                    pages = runTesseractOnPdf(bytes);
                    engine = pages.isEmpty() ? "none" : "tesseract_pdf";
                } else if (pages.isEmpty() && config.isVisionOcrAvailable()) {
                    pages = runVisionOcr(bytes, ".pdf");
                    engine = pages.isEmpty() ? "none" : "apple_vision_pdf";
                } else if (pages.isEmpty()) {
                    status = "ocr_unavailable";
                    errorMsg = "This PDF appears to be scanned/image-only and no OCR engine is available on this server. Your file is saved safely — enter the product details manually.";
                }
            } else {
                // Image (JPG / PNG / WEBP)
                String ext = "image/png".equals(mime) ? ".png" : ("image/webp".equals(mime) ? ".webp" : ".jpg");
                if (config.isTesseractAvailable()) {
                    String text = runTesseractOnImage(bytes, ext);
                    if (!text.isBlank()) {
                        pages = List.of(new PdfTextExtractor.PageText(1, text));
                        engine = "tesseract_image";
                    } else {
                        status = "failed";
                        errorMsg = "OCR ran but could not read clear text from this image. Try a sharper, well-lit photo or enter details manually.";
                    }
                } else if (config.isVisionOcrAvailable()) {
                    pages = runVisionOcr(bytes, ext);
                    if (!pages.isEmpty()) {
                        engine = "apple_vision_image";
                    } else {
                        status = "failed";
                        errorMsg = "Apple Vision OCR ran but could not read clear text from this image. Try a sharper photo or enter details manually.";
                    }
                } else {
                    status = "ocr_unavailable";
                    errorMsg = "No image OCR engine (Tesseract or Apple Vision) is available on this server. Your invoice image is saved securely — enter the details manually below.";
                }
            }
        } catch (Exception e) {
            System.err.println("[ocr] scan failed mime=" + mime + " err=" + SecurityUtil.redactPii(e.getClass().getSimpleName() + ": " + e.getMessage()));
            status = "failed";
            errorMsg = "Could not extract text from this document. Your file is still saved — enter details manually.";
        }

        StringBuilder rawCombined = new StringBuilder();
        for (PdfTextExtractor.PageText pt : pages) {
            if (rawCombined.length() > 0) rawCombined.append("\n\n--- Page ").append(pt.page()).append(" ---\n");
            rawCombined.append(pt.text());
        }
        String rawText = rawCombined.toString();

        List<InvoiceParser.ExtractedDraftItem> items = List.of();
        boolean llmUsed = false;
        if (!pages.isEmpty()) {
            // Optional consent-gated OpenLLM structuring first; deterministic parser otherwise
            if (consentGranted && llm.isConfigured()) {
                List<InvoiceParser.ExtractedDraftItem> aiItems = llm.structureInvoiceText(ctx.userId(), true, rawText);
                if (aiItems != null && !aiItems.isEmpty()) {
                    items = aiItems;
                    llmUsed = true;
                    engine = engine + "+openllm";
                }
            }
            if (items.isEmpty()) {
                items = InvoiceParser.parsePages(pages);
            }
            if (items.isEmpty()) {
                status = "failed";
                errorMsg = "No product or warranty fields could be extracted. You can still link this document manually.";
            }
        }

        List<String> stmts = new ArrayList<>();
        stmts.add("UPDATE extraction_jobs SET status=" + SqliteDb.sqlText(status)
                + ", engine=" + SqliteDb.sqlText(engine)
                + ", llm_used=" + SqliteDb.sqlBool(llmUsed)
                + ", raw_text_extracted=" + SqliteDb.sqlText(rawText.isEmpty() ? null : rawText.substring(0, Math.min(rawText.length(), 12000)))
                + ", page_count=" + SqliteDb.sqlInt(pages.isEmpty() ? null : pages.size())
                + ", error_message=" + SqliteDb.sqlText(errorMsg)
                + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                + " WHERE id=" + SqliteDb.sqlText(jobId));

        for (InvoiceParser.ExtractedDraftItem item : items) {
            String itemId = SecurityUtil.uuid();
            stmts.add("INSERT INTO extraction_items (id, job_id, selected, product_name, brand, category, model_number, serial_number, retailer, purchase_date, purchase_price_minor, term_mode, duration_months, explicit_end_date, needs_review, review_reasons_json, evidence_json, created_at, updated_at) VALUES ("
                    + SqliteDb.sqlText(itemId) + ", " + SqliteDb.sqlText(jobId) + ", 1, "
                    + SqliteDb.sqlText(item.productName()) + ", " + SqliteDb.sqlText(item.brand()) + ", "
                    + SqliteDb.sqlText(item.category()) + ", " + SqliteDb.sqlText(item.modelNumber()) + ", "
                    + SqliteDb.sqlText(item.serialNumber()) + ", " + SqliteDb.sqlText(item.retailer()) + ", "
                    + SqliteDb.sqlText(item.purchaseDate()) + ", " + SqliteDb.sqlInt(item.purchasePriceMinor()) + ", "
                    + SqliteDb.sqlText(item.termMode()) + ", " + SqliteDb.sqlInt(item.durationMonths()) + ", "
                    + SqliteDb.sqlText(item.explicitEndDate()) + ", " + SqliteDb.sqlBool(item.needsReview()) + ", "
                    + SqliteDb.sqlText(Json.stringify(item.reviewReasons())) + ", "
                    + SqliteDb.sqlText(Json.stringify(item.evidence())) + ", "
                    + SqliteDb.sqlText(DateService.nowIso()) + ", " + SqliteDb.sqlText(DateService.nowIso()) + ")");
        }
        db.execTx(stmts.toArray(new String[0]));
        auth.recordAudit(ctx.userId(), "scan.processed", "extraction_job", jobId, Json.map("status", status, "engine", engine, "items", items.size()));
        return getJob(ctx, jobId);
    }

    public Map<String, Object> getJob(AuthService.SessionContext ctx, String jobId) {
        Map<String, Object> job = db.queryOne("SELECT j.*, d.original_filename, d.mime_type, d.byte_size, d.page_count AS doc_pages "
                + "FROM extraction_jobs j JOIN documents d ON d.id = j.document_id "
                + "WHERE j.id = " + SqliteDb.sqlText(jobId) + " AND j.owner_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (job == null) return AuthService.err(404, "Scan job not found.");

        List<Map<String, Object>> itemsRaw = db.query("SELECT * FROM extraction_items WHERE job_id = " + SqliteDb.sqlText(jobId) + " ORDER BY created_at ASC;");
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : itemsRaw) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("selected", Json.boolVal(r, "selected", true));
            m.put("needsReview", Json.boolVal(r, "needs_review", true));
            try { m.put("reviewReasons", Json.parseArray(Json.strOrEmpty(r, "review_reasons_json"))); }
            catch (Exception e) { m.put("reviewReasons", List.of()); }
            try { m.put("evidence", Json.parseObject(Json.strOrEmpty(r, "evidence_json"))); }
            catch (Exception e) { m.put("evidence", Map.of()); }
            items.add(m);
        }
        return Json.map("ok", true, "job", job, "items", items,
                "tesseractAvailable", config.isTesseractAvailable(),
                "visionOcrAvailable", config.isVisionOcrAvailable(),
                "imageOcrAvailable", config.isAnyImageOcrAvailable(),
                "aiConfigured", config.isAiConfigured());
    }

    /**
     * Save edits to a draft item without losing them on retry/refresh.
     */
    public Map<String, Object> saveDraftItems(AuthService.SessionContext ctx, String jobId, List<Map<String, Object>> edits) {
        Map<String, Object> job = db.queryOne("SELECT id FROM extraction_jobs WHERE id = " + SqliteDb.sqlText(jobId)
                + " AND owner_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (job == null) return AuthService.err(404, "Scan job not found.");
        List<String> stmts = new ArrayList<>();
        int corrections = 0;
        for (Map<String, Object> it : edits) {
            String itemId = Json.strVal(it, "id");
            if (itemId == null) continue;
            String termMode = Json.strOrEmpty(it, "termMode");
            if (!Set.of("explicit_end", "duration_months", "unknown").contains(termMode)) termMode = "unknown";
            stmts.add("UPDATE extraction_items SET selected=" + SqliteDb.sqlBool(Json.boolVal(it, "selected", true))
                    + ", product_name=" + SqliteDb.sqlText(Json.strVal(it, "productName"))
                    + ", brand=" + SqliteDb.sqlText(Json.strVal(it, "brand"))
                    + ", category=" + SqliteDb.sqlText(Json.strVal(it, "category"))
                    + ", model_number=" + SqliteDb.sqlText(Json.strVal(it, "modelNumber"))
                    + ", serial_number=" + SqliteDb.sqlText(Json.strVal(it, "serialNumber"))
                    + ", retailer=" + SqliteDb.sqlText(Json.strVal(it, "retailer"))
                    + ", purchase_date=" + SqliteDb.sqlText(Json.strVal(it, "purchaseDate"))
                    + ", purchase_price_minor=" + SqliteDb.sqlInt(Json.longVal(it, "purchasePriceMinor"))
                    + ", term_mode=" + SqliteDb.sqlText(termMode)
                    + ", duration_months=" + SqliteDb.sqlInt(Json.intVal(it, "durationMonths"))
                    + ", explicit_end_date=" + SqliteDb.sqlText(Json.strVal(it, "explicitEndDate"))
                    + ", updated_at=" + SqliteDb.sqlText(DateService.nowIso())
                    + " WHERE id=" + SqliteDb.sqlText(itemId) + " AND job_id=" + SqliteDb.sqlText(jobId));
            corrections++;
        }
        if (!stmts.isEmpty()) db.execTx(stmts.toArray(new String[0]));
        if (corrections > 0) auth.recordAnalytics("scan_field_corrections", ctx.userId(), corrections);
        return getJob(ctx, jobId);
    }

    /**
     * Atomically commits confirmed draft items and links the source document.
     * Repeated calls with the same idempotencyKey will NEVER duplicate products!
     */
    public Map<String, Object> commitDraft(AuthService.SessionContext ctx, String jobId, String idempotencyKey, List<Map<String, Object>> confirmedItems) {
        Map<String, Object> job = db.queryOne("SELECT * FROM extraction_jobs WHERE id = " + SqliteDb.sqlText(jobId)
                + " AND owner_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        if (job == null) return AuthService.err(404, "Scan job not found.");

        String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? "job:" + jobId : idempotencyKey.trim();
        if (key.equals(Json.strOrEmpty(job, "commit_idempotency_key")) || "committed".equals(Json.strOrEmpty(job, "status"))) {
            List<Map<String, Object>> prev = db.query("SELECT committed_product_id FROM extraction_items WHERE job_id = "
                    + SqliteDb.sqlText(jobId) + " AND committed_product_id IS NOT NULL;");
            List<String> ids = prev.stream().map(r -> String.valueOf(r.get("committed_product_id"))).toList();
            return Json.map("ok", true, "deduplicated", true, "productIds", ids);
        }

        String docId = String.valueOf(job.get("document_id"));
        if (confirmedItems == null || confirmedItems.isEmpty()) {
            return AuthService.err(400, "Select at least one item to save.");
        }

        // Validate all selected items before writing anything
        List<Map<String, Object>> toInsert = new ArrayList<>();
        for (Map<String, Object> it : confirmedItems) {
            if (!Json.boolVal(it, "selected", true)) continue;
            String name = Json.strVal(it, "productName");
            String brand = Json.strVal(it, "brand");
            String cat = Json.strVal(it, "category");
            if (name == null || brand == null || cat == null) {
                return AuthService.err(400, "Each selected item needs a product name, brand, and category before saving.");
            }
            toInsert.add(it);
        }
        if (toInsert.isEmpty()) {
            return AuthService.err(400, "Select at least one item to save.");
        }

        String now = DateService.nowIso();
        List<String> stmts = new ArrayList<>();
        List<String> createdIds = new ArrayList<>();

        long priorCount = db.count("SELECT COUNT(*) FROM products WHERE owner_id = " + SqliteDb.sqlText(ctx.userId()) + " AND deleted_at IS NULL;");

        int idx = 0;
        for (Map<String, Object> it : toInsert) {
            String pid = SecurityUtil.uuid();
            String wid = SecurityUtil.uuid();
            createdIds.add(pid);

            String termMode = Json.strOrEmpty(it, "termMode");
            if (!Set.of("explicit_end", "duration_months", "unknown").contains(termMode)) termMode = "unknown";
            String purchaseDate = Json.strVal(it, "purchaseDate");
            if (purchaseDate != null && DateService.parseDate(purchaseDate) == null) purchaseDate = null;
            String explicitEnd = Json.strVal(it, "explicitEndDate");
            if (explicitEnd != null && DateService.parseDate(explicitEnd) == null) explicitEnd = null;
            Integer dur = Json.intVal(it, "durationMonths");
            String eff = DateService.computeEffectiveEndDate(termMode, purchaseDate, dur, "explicit_end".equals(termMode) ? explicitEnd : null);
            String dateSrc = "explicit_end".equals(termMode) ? "ocr_reviewed"
                    : "duration_months".equals(termMode) ? "estimated_from_months" : "unknown";
            String itemIdemp = key + ":" + (idx++);

            stmts.add("INSERT INTO products (id, owner_id, name, brand, category, model_number, serial_number, retailer, purchase_date, purchase_price_minor, currency, notes, idempotency_key, created_at, updated_at) VALUES ("
                    + SqliteDb.sqlText(pid) + ", " + SqliteDb.sqlText(ctx.userId()) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "productName")) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "brand")) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "category")) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "modelNumber")) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "serialNumber")) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "retailer")) + ", "
                    + SqliteDb.sqlText(purchaseDate) + ", "
                    + SqliteDb.sqlInt(Json.longVal(it, "purchasePriceMinor")) + ", "
                    + SqliteDb.sqlText(ctx.currency()) + ", "
                    + SqliteDb.sqlText(Json.strVal(it, "notes")) + ", "
                    + SqliteDb.sqlText(itemIdemp) + ", "
                    + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")");

            stmts.add("INSERT INTO warranties (id, product_id, owner_id, coverage_type, provider_name, term_mode, start_date, duration_months, explicit_end_date, effective_end_date, date_source, revision, is_primary, created_at, updated_at) VALUES ("
                    + SqliteDb.sqlText(wid) + ", " + SqliteDb.sqlText(pid) + ", " + SqliteDb.sqlText(ctx.userId()) + ", 'standard', "
                    + SqliteDb.sqlText(Json.strVal(it, "brand")) + ", " + SqliteDb.sqlText(termMode) + ", "
                    + SqliteDb.sqlText(purchaseDate) + ", " + SqliteDb.sqlInt("duration_months".equals(termMode) ? dur : null) + ", "
                    + SqliteDb.sqlText("explicit_end".equals(termMode) ? explicitEnd : null) + ", "
                    + SqliteDb.sqlText(eff) + ", " + SqliteDb.sqlText(dateSrc) + ", 1, 1, "
                    + SqliteDb.sqlText(now) + ", " + SqliteDb.sqlText(now) + ")");

            stmts.add("INSERT OR IGNORE INTO document_links (id, document_id, product_id, owner_id, created_at) VALUES ("
                    + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(docId) + ", "
                    + SqliteDb.sqlText(pid) + ", " + SqliteDb.sqlText(ctx.userId()) + ", " + SqliteDb.sqlText(now) + ")");

            String draftItemId = Json.strVal(it, "id");
            if (draftItemId != null) {
                stmts.add("UPDATE extraction_items SET committed_product_id=" + SqliteDb.sqlText(pid)
                        + ", updated_at=" + SqliteDb.sqlText(now)
                        + " WHERE id=" + SqliteDb.sqlText(draftItemId) + " AND job_id=" + SqliteDb.sqlText(jobId));
            }
        }

        stmts.add("UPDATE extraction_jobs SET status='committed', commit_idempotency_key=" + SqliteDb.sqlText(key)
                + ", updated_at=" + SqliteDb.sqlText(now) + " WHERE id=" + SqliteDb.sqlText(jobId));

        db.execTx(stmts.toArray(new String[0]));

        auth.recordAnalytics("scan_reviewed", ctx.userId(), createdIds.size());
        if (priorCount == 0) auth.recordAnalytics("first_product_saved", ctx.userId(), 1);
        else if (priorCount == 1) auth.recordAnalytics("second_product_saved", ctx.userId(), 1);

        return Json.map("ok", true, "deduplicated", false, "productIds", createdIds);
    }

    /**
     * Extracts text pages from an image (JPG/PNG) or scanned PDF using Tesseract or native Apple Vision OCR.
     * Returns empty list when no OCR engine is available or no text is detected.
     */
    public record OcrExtractOutput(String engine, List<PdfTextExtractor.PageText> pages, String error) {}

    public OcrExtractOutput extractImageOrPdfText(byte[] bytes, String mime) {
        try {
            if ("application/pdf".equals(mime)) {
                if (config.isPdftotextAvailable()) {
                    List<PdfTextExtractor.PageText> pop = runPdftotextOnPdf(bytes);
                    if (!pop.isEmpty()) return new OcrExtractOutput("pdftotext", pop, null);
                }
                List<PdfTextExtractor.PageText> sel = PdfTextExtractor.extract(bytes);
                if (!sel.isEmpty()) return new OcrExtractOutput("pdf_text", sel, null);
                if (config.isTesseractAvailable() && !config.ocrPdftoppmPath.isBlank()) {
                    List<PdfTextExtractor.PageText> t = runTesseractOnPdf(bytes);
                    return new OcrExtractOutput("tesseract_pdf", t, t.isEmpty() ? "No readable text found in scanned PDF." : null);
                }
                if (config.isVisionOcrAvailable()) {
                    List<PdfTextExtractor.PageText> v = runVisionOcr(bytes, ".pdf");
                    return new OcrExtractOutput("apple_vision_pdf", v, v.isEmpty() ? "No readable text found in scanned PDF." : null);
                }
                return new OcrExtractOutput("none", List.of(), "No OCR engine available for scanned PDFs.");
            }
            String ext = "image/png".equals(mime) ? ".png" : ("image/webp".equals(mime) ? ".webp" : ".jpg");
            if (config.isTesseractAvailable()) {
                String txt = runTesseractOnImage(bytes, ext);
                return new OcrExtractOutput("tesseract_image", txt.isBlank() ? List.of() : List.of(new PdfTextExtractor.PageText(1, txt)),
                        txt.isBlank() ? "No clear text found in image." : null);
            }
            if (config.isVisionOcrAvailable()) {
                List<PdfTextExtractor.PageText> v = runVisionOcr(bytes, ext);
                return new OcrExtractOutput("apple_vision_image", v, v.isEmpty() ? "No clear text found in image." : null);
            }
            return new OcrExtractOutput("none", List.of(), "No image OCR engine available on this server.");
        } catch (Exception e) {
            System.err.println("[ocr] extractImageOrPdfText failed mime=" + mime + " err=" + SecurityUtil.redactPii(e.getClass().getSimpleName() + ": " + e.getMessage()));
            return new OcrExtractOutput("error", List.of(), "OCR failed: " + SecurityUtil.redactPii(e.getMessage()));
        }
    }

    @SuppressWarnings("unchecked")
    public List<PdfTextExtractor.PageText> runVisionOcr(byte[] fileBytes, String ext) throws Exception {
        Path tmp = Files.createTempFile("wp-vision-", ext);
        try {
            Files.write(tmp, fileBytes);
            ProcessBuilder pb = new ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", config.ocrVisionScriptPath, tmp.toString());
            Process proc = pb.start();
            boolean finished = proc.waitFor(config.ocrTimeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) { proc.destroyForcibly(); throw new IllegalStateException("Vision OCR timeout"); }
            String out = new String(proc.getInputStream().readAllBytes()).trim();
            if (out.isEmpty()) return List.of();
            Map<String, Object> parsed = Json.parseObject(out);
            if (!Json.boolVal(parsed, "ok", false)) return List.of();
            Object arr = parsed.get("pages");
            if (!(arr instanceof List<?> list)) return List.of();
            List<PdfTextExtractor.PageText> result = new ArrayList<>();
            for (Object o : list) {
                if (o instanceof Map<?, ?> mRaw) {
                    Map<String, Object> m = (Map<String, Object>) mRaw;
                    String txt = Json.strVal(m, "text");
                    int pg = Json.intVal(m, "page") == null ? 1 : Json.intVal(m, "page");
                    if (txt != null) result.add(new PdfTextExtractor.PageText(pg, txt));
                }
            }
            return result;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private List<PdfTextExtractor.PageText> runPdftotextOnPdf(byte[] pdfBytes) {
        Path tmp = null;
        Path errFile = null;
        try {
            tmp = Files.createTempFile("wp-pdftotext-", ".pdf");
            errFile = Files.createTempFile("wp-pdftotext-err-", ".txt");
            Files.write(tmp, pdfBytes);
            ProcessBuilder pb = new ProcessBuilder(config.ocrPdftotextPath, "-layout", "-enc", "UTF-8", tmp.toString(), "-");
            pb.redirectError(errFile.toFile());
            Process proc = pb.start();
            byte[] outBytes = proc.getInputStream().readAllBytes();
            boolean finished = proc.waitFor(config.ocrTimeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                System.err.println("[ocr] pdftotext timeout");
                return List.of();
            }
            int code = proc.exitValue();
            if (code != 0) {
                String errTxt = Files.readString(errFile).trim();
                System.err.println("[ocr] pdftotext exit=" + code + " err=" + SecurityUtil.redactPii(errTxt));
                return List.of();
            }
            String full = new String(outBytes, java.nio.charset.StandardCharsets.UTF_8);
            String[] rawPages = full.split("\f");
            List<PdfTextExtractor.PageText> pages = new ArrayList<>();
            int pNum = 1;
            for (String p : rawPages) {
                String t = p.trim();
                if (t.length() >= 8) {
                    pages.add(new PdfTextExtractor.PageText(pNum, t));
                }
                pNum++;
            }
            if (pages.isEmpty() && full.trim().length() >= 8) {
                pages.add(new PdfTextExtractor.PageText(1, full.trim()));
            }
            return pages;
        } catch (Exception e) {
            System.err.println("[ocr] pdftotext error: " + SecurityUtil.redactPii(e.getClass().getSimpleName() + ": " + e.getMessage()));
            return List.of();
        } finally {
            try { if (tmp != null) Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            try { if (errFile != null) Files.deleteIfExists(errFile); } catch (IOException ignored) {}
        }
    }

    private String runTesseractPass(Path img, String psm) throws Exception {
        Path errFile = Files.createTempFile("wp-tess-err-", ".txt");
        try {
            ProcessBuilder pb = new ProcessBuilder(config.ocrTesseractPath, img.toString(), "stdout", "-l", "eng", "--oem", "1", "--psm", psm);
            pb.redirectError(errFile.toFile());
            Process proc = pb.start();
            byte[] outBytes = proc.getInputStream().readAllBytes();
            boolean finished = proc.waitFor(config.ocrTimeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) { proc.destroyForcibly(); throw new IllegalStateException("OCR timeout"); }
            int code = proc.exitValue();
            if (code != 0) {
                String errTxt = Files.readString(errFile).trim();
                System.err.println("[ocr] tesseract psm=" + psm + " exit=" + code + " err=" + SecurityUtil.redactPii(errTxt));
                return "";
            }
            return new String(outBytes, java.nio.charset.StandardCharsets.UTF_8).trim();
        } finally {
            try { Files.deleteIfExists(errFile); } catch (IOException ignored) {}
        }
    }

    private String runTesseractOnImage(byte[] imageBytes, String ext) throws Exception {
        Path tmp = Files.createTempFile("wp-ocr-", ext);
        try {
            Files.write(tmp, imageBytes);
            String best = runTesseractPass(tmp, "3");
            if (best.length() < 25) {
                String p6 = runTesseractPass(tmp, "6");
                if (p6.length() > best.length()) best = p6;
            }
            if (best.length() < 25) {
                String p11 = runTesseractPass(tmp, "11");
                if (p11.length() > best.length()) best = p11;
            }
            System.out.println("[ocr] tesseract ext=" + ext + " chars=" + best.length());
            return best;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private List<PdfTextExtractor.PageText> runTesseractOnPdf(byte[] pdfBytes) throws Exception {
        Path dir = Files.createTempDirectory("wp-pdfocr-");
        Path errFile = dir.resolve("pdftoppm-err.txt");
        try {
            Path pdf = dir.resolve("in.pdf");
            Files.write(pdf, pdfBytes);
            ProcessBuilder pb = new ProcessBuilder(config.ocrPdftoppmPath, "-png", "-r", "220", "-f", "1", "-l", "5", pdf.toString(), dir.resolve("page").toString());
            pb.redirectError(errFile.toFile());
            Process p = pb.start();
            if (!p.waitFor(config.ocrTimeoutMs, TimeUnit.MILLISECONDS)) { p.destroyForcibly(); return List.of(); }
            if (p.exitValue() != 0) {
                String errTxt = Files.exists(errFile) ? Files.readString(errFile).trim() : "";
                System.err.println("[ocr] pdftoppm exit=" + p.exitValue() + " err=" + SecurityUtil.redactPii(errTxt));
            }
            List<Path> pngs;
            try (var s = Files.list(dir)) {
                pngs = s.filter(x -> x.toString().endsWith(".png")).sorted().toList();
            }
            List<PdfTextExtractor.PageText> out = new ArrayList<>();
            int pageNum = 1;
            for (Path png : pngs) {
                String txt = runTesseractOnImage(Files.readAllBytes(png), ".png");
                if (!txt.isBlank()) out.add(new PdfTextExtractor.PageText(pageNum, txt));
                pageNum++;
            }
            return out;
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) {} });
            } catch (IOException ignored) {}
        }
    }
}
