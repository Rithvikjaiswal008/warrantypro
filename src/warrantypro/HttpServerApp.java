package warrantypro;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

public final class HttpServerApp {
    private static final String SESSION_COOKIE = "wp_session";
    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/", "/privacy", "/terms", "/help", "/contact", "/login", "/signup", "/verify-email", "/reset-password"
    );

    private final AppConfig config;
    private final SqliteDb db;
    private final FileValidator files;
    private final AuthService auth;
    private final VaultService vault;
    private final OcrService ocr;
    private final OpenLlmAdapter llm;
    private final EmailAdapter email;
    private final ReminderWorker worker;
    private final SupportService support;
    private final PartnerSandbox partners;
    private final Path publicRoot;
    private HttpServer server;
    private ScheduledExecutorService scheduler;

    public HttpServerApp(AppConfig config, SqliteDb db, FileValidator files, AuthService auth, VaultService vault,
                         OcrService ocr, OpenLlmAdapter llm, EmailAdapter email, ReminderWorker worker,
                         SupportService support, PartnerSandbox partners) {
        this.config = config;
        this.db = db;
        this.files = files;
        this.auth = auth;
        this.vault = vault;
        this.ocr = ocr;
        this.llm = llm;
        this.email = email;
        this.worker = worker;
        this.support = support;
        this.partners = partners;
        this.publicRoot = Path.of("public").toAbsolutePath().normalize();
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(config.host, config.port), 0);
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.createContext("/", this::handleRequest);
        server.start();

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "wp-reminder-worker");
            t.setDaemon(true);
            return t;
        });
        int poll = Math.max(15, config.workerPollSeconds);
        scheduler.scheduleWithFixedDelay(() -> {
            try { worker.runOnce(); } catch (Exception e) {
                System.err.println("[worker] error: " + SecurityUtil.redactPii(e.getMessage()));
            }
        }, 5, poll, TimeUnit.SECONDS);

        System.out.println("WarrantyPro listening on http://" + config.host + ":" + server.getAddress().getPort()
                + " (env=" + config.appEnv + ", tz=" + config.defaultTimezone
                + ", ai=" + llm.isConfigured() + ", email=" + email.isConfigured()
                + ", tesseract=" + config.isTesseractAvailable() + ")");
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    public void stop() {
        if (scheduler != null) scheduler.shutdownNow();
        if (server != null) server.stop(0);
    }

    private void handleRequest(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
        URI uri = ex.getRequestURI();
        String path = uri.getPath();
        Map<String, String> query = parseQuery(uri.getRawQuery());

        try {
            addSecurityHeaders(ex, path);

            if ("/robots.txt".equals(path)) {
                sendText(ex, 200, "text/plain; charset=utf-8",
                        "User-agent: *\nAllow: /\nAllow: /help\nAllow: /privacy\nAllow: /terms\n"
                                + "Disallow: /app\nDisallow: /products\nDisallow: /scan\nDisallow: /reminders\n"
                                + "Disallow: /household\nDisallow: /settings\nDisallow: /ops\nDisallow: /api/\n"
                                + "Sitemap: " + config.appBaseUrl + "/sitemap.xml\n");
                return;
            }
            if ("/sitemap.xml".equals(path)) {
                String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n"
                        + sitemapUrl("/") + sitemapUrl("/help") + sitemapUrl("/privacy") + sitemapUrl("/terms")
                        + "</urlset>\n";
                sendText(ex, 200, "application/xml; charset=utf-8", xml);
                return;
            }
            if (path.startsWith("/api/")) {
                handleApi(ex, method, path, query);
                return;
            }
            serveStaticOrSpa(ex, path);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, Json.map("ok", false, "error", SecurityUtil.redactPii(e.getMessage())));
        } catch (SecurityException e) {
            sendJson(ex, 403, Json.map("ok", false, "error", "Forbidden"));
        } catch (Exception e) {
            System.err.println("[http] " + method + " " + path + " error: " + SecurityUtil.redactPii(e.getClass().getSimpleName() + ": " + e.getMessage()));
            sendJson(ex, 500, Json.map("ok", false, "error", "Internal server error"));
        } finally {
            ex.close();
        }
    }

    private void handleApi(HttpExchange ex, String method, String path, Map<String, String> query) throws IOException {
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Robots-Tag", "noindex, nofollow");

        // Health & public runtime metadata (NO secrets!)
        if ("GET".equals(method) && "/api/health".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "service", "warrantypro", "time", DateService.nowIso()));
            return;
        }
        if ("GET".equals(method) && "/api/meta".equals(path)) {
            sendJson(ex, 200, Json.map(
                    "ok", true,
                    "region", config.defaultRegion,
                    "locale", config.defaultLocale,
                    "currency", config.defaultCurrency,
                    "timezone", config.defaultTimezone,
                    "maxUploadBytes", config.maxUploadBytes,
                    "maxPdfPages", config.maxPdfPages,
                    "googleOauthEnabled", config.googleOauthEnabled,
                    "aiConfigured", llm.isConfigured(),
                    "emailConfigured", email.isConfigured(),
                    "tesseractAvailable", config.isTesseractAvailable(),
                    "visionOcrAvailable", config.isVisionOcrAvailable(),
                    "imageOcrAvailable", config.isAnyImageOcrAvailable(),
                    "smsConfigured", config.isSmsConfigured(),
                    "whatsappConfigured", config.isWhatsAppConfigured(),
                    "pushEnabled", config.pushEnabled,
                    "smsEnabled", config.smsEnabled,
                    "whatsappEnabled", config.whatsappEnabled,
                    "partnersEnabled", config.partnersEnabled,
                    "communityEnabled", config.communityEnabled,
                    "publicPricingEnabled", config.publicPricingEnabled,
                    "demoLoginEnabled", config.enableDemoAccount,
                    "supportContactEmail", config.supportContactEmail.isBlank() ? null : config.supportContactEmail
            ));
            return;
        }
        if ("GET".equals(method) && "/api/help/faqs".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "faqs", support.searchFaqs(query.get("q"))));
            return;
        }
        if ("POST".equals(method) && "/api/webhooks/resend".equals(path)) {
            String raw = new String(readBodyLimited(ex, 256 * 1024), StandardCharsets.UTF_8);
            String eventId = ex.getRequestHeaders().getFirst("svix-id");
            if (eventId == null) eventId = ex.getRequestHeaders().getFirst("X-WP-Event-Id");
            String ts = ex.getRequestHeaders().getFirst("svix-timestamp");
            if (ts == null) ts = ex.getRequestHeaders().getFirst("X-WP-Timestamp");
            String sig = ex.getRequestHeaders().getFirst("svix-signature");
            if (sig == null) sig = ex.getRequestHeaders().getFirst("X-WP-Signature");
            Map<String, Object> res = email.processWebhookEvent(raw, eventId, ts, sig);
            sendJson(ex, Json.intVal(res, "status") == null ? 200 : Json.intVal(res, "status"), res);
            return;
        }

        // Public Auth endpoints (rate-limited)
        String ip = clientIp(ex);
        if ("POST".equals(method) && "/api/auth/signup".equals(path)) {
            if (!auth.allowRate("signup:" + ip, 10, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many requests. Wait a minute.")); return; }
            Map<String, Object> body = readJson(ex);
            Map<String, Object> res = auth.signup(Json.strVal(body, "email"), Json.strOrEmpty(body, "password"),
                    Json.strVal(body, "fullName"), Json.strVal(body, "region"), Json.strVal(body, "timezone"));
            if (Json.boolVal(res, "ok", false)) {
                setSessionCookie(ex, String.valueOf(res.get("sessionToken")));
                res.remove("sessionToken");
                sendJson(ex, 201, res);
            } else sendJson(ex, statusOf(res, 400), res);
            return;
        }
        if ("POST".equals(method) && "/api/auth/login".equals(path)) {
            if (!auth.allowRate("login:" + ip, 15, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many login attempts. Wait a minute.")); return; }
            Map<String, Object> body = readJson(ex);
            String ua = ex.getRequestHeaders().getFirst("User-Agent");
            Map<String, Object> res = auth.login(Json.strVal(body, "email"), Json.strOrEmpty(body, "password"), ua, ip);
            if (Json.boolVal(res, "ok", false)) {
                setSessionCookie(ex, String.valueOf(res.get("sessionToken")));
                res.remove("sessionToken");
                sendJson(ex, 200, res);
            } else sendJson(ex, statusOf(res, 401), res);
            return;
        }
        if ("POST".equals(method) && "/api/auth/verify-email".equals(path)) {
            Map<String, Object> body = readJson(ex);
            Map<String, Object> res = auth.verifyEmail(Json.strVal(body, "token"));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if ("POST".equals(method) && "/api/auth/request-reset".equals(path)) {
            if (!auth.allowRate("reset:" + ip, 10, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many requests.")); return; }
            Map<String, Object> body = readJson(ex);
            sendJson(ex, 200, auth.requestPasswordReset(Json.strVal(body, "email")));
            return;
        }
        if ("POST".equals(method) && "/api/auth/reset-password".equals(path)) {
            Map<String, Object> body = readJson(ex);
            Map<String, Object> res = auth.resetPassword(Json.strVal(body, "token"), Json.strOrEmpty(body, "newPassword"));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }

        // Everything below requires a valid authenticated session
        AuthService.SessionContext ctx = auth.resolveSession(extractSessionToken(ex));
        if (ctx == null) {
            sendJson(ex, 401, Json.map("ok", false, "error", "Please sign in to continue."));
            return;
        }

        // CSRF verification for state-changing cookie-authenticated requests
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            String csrfHeader = ex.getRequestHeaders().getFirst("X-CSRF-Token");
            if (csrfHeader == null || !SecurityUtil.constantTimeEquals(ctx.csrfToken(), csrfHeader)) {
                sendJson(ex, 403, Json.map("ok", false, "error", "CSRF check failed. Reload the page and retry."));
                return;
            }
        }

        // ---- Session / Account ----
        if ("GET".equals(method) && "/api/auth/me".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "user", auth.getProfilePublic(ctx.userId()), "csrfToken", ctx.csrfToken(), "mfaVerified", ctx.mfaVerified()));
            return;
        }
        if ("POST".equals(method) && "/api/auth/logout".equals(path)) {
            auth.logout(ctx.sessionId(), ctx.userId());
            clearSessionCookie(ex);
            sendJson(ex, 200, Json.map("ok", true));
            return;
        }
        if ("POST".equals(method) && "/api/auth/mfa/enroll".equals(path)) {
            sendJson(ex, 200, auth.enrollMfa(ctx));
            return;
        }
        if ("POST".equals(method) && "/api/auth/mfa/confirm".equals(path)) {
            Map<String, Object> body = readJson(ex);
            Map<String, Object> res = auth.confirmMfa(ctx, Json.strVal(body, "code"));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if ("POST".equals(method) && "/api/auth/mfa/verify".equals(path)) {
            Map<String, Object> body = readJson(ex);
            Map<String, Object> res = auth.verifyMfaChallenge(ctx, Json.strVal(body, "code"));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if ("PATCH".equals(method) && "/api/settings/profile".equals(path)) {
            Map<String, Object> res = auth.updateProfile(ctx, readJson(ex));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if ("PATCH".equals(method) && "/api/settings/preferences".equals(path)) {
            Map<String, Object> res = auth.updatePreferences(ctx, readJson(ex));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if ("GET".equals(method) && "/api/account/export".equals(path)) {
            Map<String, Object> data = auth.exportUserData(ctx);
            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"warrantypro-export.json\"");
            sendJson(ex, 200, data);
            return;
        }
        if ("POST".equals(method) && "/api/account/delete".equals(path)) {
            Map<String, Object> body = readJson(ex);
            Map<String, Object> res = auth.deleteAccount(ctx, Json.strOrEmpty(body, "password"), files);
            if (Json.boolVal(res, "ok", false)) clearSessionCookie(ex);
            sendJson(ex, statusOf(res, 200), res);
            return;
        }

        // ---- Dashboard & Products ----
        if ("GET".equals(method) && "/api/dashboard".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "data", vault.getDashboardSummary(ctx)));
            return;
        }
        if ("GET".equals(method) && "/api/products/export.csv".equals(path)) {
            List<Map<String, Object>> list = vault.listAuthorizedProducts(ctx, query.get("q"), query.get("status"), query.get("sort"), true);
            String csv = ExportService.buildCsvForProducts(list);
            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"warrantypro-products.csv\"");
            sendText(ex, 200, "text/csv; charset=utf-8", csv);
            return;
        }
        if ("GET".equals(method) && "/api/calendar/export.ics".equals(path)) {
            List<Map<String, Object>> list = vault.listAuthorizedProducts(ctx, null, "all", "expiry_asc", false);
            String ics = ExportService.buildIcsForProducts(list, "WarrantyPro Renewals");
            ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"warrantypro-renewals.ics\"");
            sendText(ex, 200, "text/calendar; charset=utf-8", ics);
            return;
        }
        if ("GET".equals(method) && "/api/products".equals(path)) {
            boolean incArch = "true".equalsIgnoreCase(query.get("archived"));
            String catFilter = query.get("category");
            List<Map<String, Object>> list = vault.listAuthorizedProducts(ctx, query.get("q"), query.get("status"), query.get("sort"), incArch);
            if (catFilter != null && !catFilter.isBlank() && !"all".equalsIgnoreCase(catFilter)) {
                list = list.stream().filter(p -> catFilter.equalsIgnoreCase(Json.strOrEmpty(p, "category"))).toList();
            }
            sendJson(ex, 200, Json.map("ok", true, "products", list, "localDate", DateService.localToday(ctx.timezone()).toString()));
            return;
        }
        if ("POST".equals(method) && "/api/products".equals(path)) {
            Map<String, Object> res = vault.createProduct(ctx, readJson(ex));
            if (Json.boolVal(res, "ok", false) && !Json.boolVal(res, "deduplicated", false)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> savedProd = (Map<String, Object>) res.get("product");
                Map<String, Object> conf = worker.sendRegistrationConfirmation(ctx, savedProd);
                res.put("registrationConfirmation", conf);
            }
            sendJson(ex, Json.boolVal(res, "ok", false) ? 201 : statusOf(res, 400), res);
            return;
        }
        if (path.startsWith("/api/products/")) {
            String[] segs = path.substring("/api/products/".length()).split("/");
            String productId = segs[0];
            if (segs.length == 1) {
                if ("GET".equals(method)) {
                    Map<String, Object> detail = vault.getProductDetail(ctx, productId);
                    if (detail == null) sendJson(ex, 404, Json.map("ok", false, "error", "Product not found or access denied."));
                    else sendJson(ex, 200, Json.map("ok", true, "product", detail));
                    return;
                }
                if ("PATCH".equals(method)) {
                    Map<String, Object> res = vault.updateProduct(ctx, productId, readJson(ex));
                    sendJson(ex, statusOf(res, 200), res);
                    return;
                }
                if ("DELETE".equals(method)) {
                    Map<String, Object> res = vault.deleteProduct(ctx, productId);
                    sendJson(ex, statusOf(res, 200), res);
                    return;
                }
            } else if (segs.length == 2) {
                String sub = segs[1];
                if ("POST".equals(method) && "archive".equals(sub)) {
                    Map<String, Object> b = readJson(ex);
                    Map<String, Object> res = vault.archiveProduct(ctx, productId, Json.boolVal(b, "archived", true));
                    sendJson(ex, statusOf(res, 200), res);
                    return;
                }
                if ("POST".equals(method) && "warranties".equals(sub)) {
                    Map<String, Object> res = vault.addWarrantyPeriod(ctx, productId, readJson(ex));
                    sendJson(ex, statusOf(res, 201), res);
                    return;
                }
                if ("POST".equals(method) && "service-records".equals(sub)) {
                    Map<String, Object> res = support.addServiceRecord(ctx, productId, readJson(ex));
                    sendJson(ex, statusOf(res, 201), res);
                    return;
                }
                if ("POST".equals(method) && "claim-drafts".equals(sub)) {
                    Map<String, Object> res = support.createClaimDraft(ctx, productId, readJson(ex));
                    sendJson(ex, statusOf(res, 201), res);
                    return;
                }
                if ("GET".equals(method) && "service-centers".equals(sub)) {
                    Map<String, Object> detail = vault.getProductDetail(ctx, productId);
                    if (detail == null) { sendJson(ex, 404, Json.map("ok", false, "error", "Product not found.")); return; }
                    String brand = Json.strOrEmpty(detail, "brand");
                    List<Map<String, Object>> matching = partners.listVerifiedCenters(brand, config.partnerSandboxMode);
                    String officialUrl = officialBrandSupportUrl(brand);
                    sendJson(ex, 200, Json.map("ok", true, "brand", brand, "officialSupportUrl", officialUrl,
                            "sandboxMode", config.partnerSandboxMode, "centers", matching));
                    return;
                }
                if ("GET".equals(method) && "calendar.ics".equals(sub)) {
                    Map<String, Object> detail = vault.getProductDetail(ctx, productId);
                    if (detail == null) { sendJson(ex, 404, Json.map("ok", false, "error", "Product not found.")); return; }
                    String ics = ExportService.buildIcsForProducts(List.of(detail), Json.strOrEmpty(detail, "name") + " Warranty");
                    ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + SecurityUtil.sanitizeFilename(Json.strOrEmpty(detail, "name")) + ".ics\"");
                    sendText(ex, 200, "text/calendar; charset=utf-8", ics);
                    return;
                }
                if ("POST".equals(method) && "share".equals(sub)) {
                    Map<String, Object> b = readJson(ex);
                    List<String> docIds = new ArrayList<>();
                    if (b.get("documentIds") instanceof List<?> l) for (Object o : l) docIds.add(String.valueOf(o));
                    Map<String, Object> res = vault.shareProduct(ctx, productId, Json.strVal(b, "email"), Json.strOrEmpty(b, "role"), docIds);
                    sendJson(ex, statusOf(res, 200), res);
                    return;
                }
            } else if (segs.length == 3 && "shares".equals(segs[1]) && "DELETE".equals(method)) {
                Map<String, Object> res = vault.revokeProductShare(ctx, productId, segs[2]);
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
        }

        // ---- Claim drafts & Service records ----
        if (path.startsWith("/api/service-records/") && "DELETE".equals(method)) {
            String rid = path.substring("/api/service-records/".length());
            Map<String, Object> res = support.deleteServiceRecord(ctx, rid);
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if (path.startsWith("/api/claim-drafts/")) {
            String[] segs = path.substring("/api/claim-drafts/".length()).split("/");
            String draftId = segs[0];
            if (segs.length == 1 && "DELETE".equals(method)) {
                Map<String, Object> res = support.deleteClaimDraft(ctx, draftId);
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
            if (segs.length == 1 && "PATCH".equals(method)) {
                Map<String, Object> res = support.updateClaimDraft(ctx, draftId, readJson(ex));
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
            if (segs.length == 2 && "summary".equals(segs[1]) && "GET".equals(method)) {
                String txt = support.buildClaimSummaryText(ctx, draftId);
                if (txt == null) { sendJson(ex, 404, Json.map("ok", false, "error", "Claim draft not found.")); return; }
                ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"warranty-claim-summary.txt\"");
                sendText(ex, 200, "text/plain; charset=utf-8", txt);
                return;
            }
        }

        // ---- Private Documents ----
        if ("POST".equals(method) && "/api/documents/upload".equals(path)) {
            byte[] fileBytes = readBodyLimited(ex, config.maxUploadBytes);
            String filename = urlDecode(headerOr(ex, "X-Filename", "document.pdf"));
            String kind = headerOr(ex, "X-Doc-Kind", "invoice");
            String productId = ex.getRequestHeaders().getFirst("X-Product-Id");
            Map<String, Object> res = vault.uploadDocument(ctx, filename, fileBytes, kind, productId);
            sendJson(ex, Json.boolVal(res, "ok", false) ? 201 : statusOf(res, 400), res);
            return;
        }
        if (path.startsWith("/api/documents/")) {
            String[] segs = path.substring("/api/documents/".length()).split("/");
            String docId = segs[0];
            if (segs.length == 2 && "replace".equals(segs[1]) && "POST".equals(method)) {
                byte[] fileBytes = readBodyLimited(ex, config.maxUploadBytes);
                String filename = urlDecode(headerOr(ex, "X-Filename", "replacement.pdf"));
                Map<String, Object> res = vault.replaceDocument(ctx, docId, filename, fileBytes);
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
            if ("GET".equals(method)) {
                VaultService.DocumentDownload dl = vault.downloadDocument(ctx, docId);
                if (dl == null) { sendJson(ex, 404, Json.map("ok", false, "error", "Document not found or access denied.")); return; }
                String disp = "true".equals(query.get("inline")) ? "inline" : "attachment";
                ex.getResponseHeaders().set("Content-Type", dl.mimeType());
                ex.getResponseHeaders().set("Content-Disposition", disp + "; filename=\"" + SecurityUtil.sanitizeFilename(dl.filename()) + "\"");
                ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                ex.sendResponseHeaders(200, dl.bytes().length);
                ex.getResponseBody().write(dl.bytes());
                return;
            }
            if ("DELETE".equals(method)) {
                Map<String, Object> res = vault.deleteDocument(ctx, docId);
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
        }

        // ---- Scan / OCR ----
        if ("POST".equals(method) && "/api/scans".equals(path)) {
            if (!auth.allowRate("scan:" + ctx.userId(), 20, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many scans. Wait a moment.")); return; }
            byte[] fileBytes = readBodyLimited(ex, config.maxUploadBytes);
            String filename = urlDecode(headerOr(ex, "X-Filename", "invoice.pdf"));
            boolean allowAi = "true".equalsIgnoreCase(ex.getRequestHeaders().getFirst("X-Allow-AI"));
            Map<String, Object> res = ocr.scanUploadedFile(ctx, filename, fileBytes, allowAi);
            sendJson(ex, statusOf(res, 201), res);
            return;
        }
        if (path.startsWith("/api/scans/")) {
            String[] segs = path.substring("/api/scans/".length()).split("/");
            String jobId = segs[0];
            if (segs.length == 1 && "GET".equals(method)) {
                Map<String, Object> res = ocr.getJob(ctx, jobId);
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
            if (segs.length == 2 && "draft".equals(segs[1]) && "PUT".equals(method)) {
                Map<String, Object> b = readJson(ex);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> items = b.get("items") instanceof List<?> l ? castObjList(l) : List.of();
                Map<String, Object> res = ocr.saveDraftItems(ctx, jobId, items);
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
            if (segs.length == 2 && "commit".equals(segs[1]) && "POST".equals(method)) {
                Map<String, Object> b = readJson(ex);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> items = b.get("items") instanceof List<?> l ? castObjList(l) : List.of();
                Map<String, Object> res = ocr.commitDraft(ctx, jobId, Json.strVal(b, "idempotencyKey"), items);
                if (Json.boolVal(res, "ok", false) && !Json.boolVal(res, "deduplicated", false)) {
                    Object pidsObj = res.get("productIds");
                    if (pidsObj instanceof List<?> pids && !pids.isEmpty()) {
                        Map<String, Object> firstProd = vault.getProductDetail(ctx, String.valueOf(pids.get(0)));
                        if (firstProd != null) {
                            res.put("registrationConfirmation", worker.sendRegistrationConfirmation(ctx, firstProd));
                        }
                    }
                }
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
        }

        // ---- AI Autofill (from pasted bill/email text OR uploaded PDF/image) ----
        if ("POST".equals(method) && "/api/ai/autofill".equals(path)) {
            if (!auth.allowRate("scan:" + ctx.userId(), 25, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many autofill requests.")); return; }
            Map<String, Object> b = readJson(ex);
            String rawText = Json.strOrEmpty(b, "text");
            if (rawText.isBlank()) {
                sendJson(ex, 400, Json.map("ok", false, "error", "Paste your bill, invoice, or warranty email text first."));
                return;
            }
            sendJson(ex, 200, buildAutofillResponse(ctx, rawText, "pasted_text", Json.boolVal(b, "allowAi", true)));
            return;
        }
        if ("POST".equals(method) && "/api/ai/autofill-file".equals(path)) {
            if (!auth.allowRate("scan:" + ctx.userId(), 25, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many autofill requests.")); return; }
            byte[] fileBytes = readBodyLimited(ex, config.maxUploadBytes);
            String filename = urlDecode(headerOr(ex, "X-Filename", "bill.pdf"));
            boolean allowAi = !"false".equalsIgnoreCase(ex.getRequestHeaders().getFirst("X-Allow-AI"));
            FileValidator.ValidationResult vr = files.validate(fileBytes, filename);
            if (!vr.accepted()) {
                sendJson(ex, 400, Json.map("ok", false, "error", vr.notes()));
                return;
            }
            OcrService.OcrExtractOutput extOut = ocr.extractImageOrPdfText(fileBytes, vr.mimeType());
            if (extOut.pages().isEmpty()) {
                sendJson(ex, 200, Json.map("ok", false, "status", "none".equals(extOut.engine()) ? "ocr_unavailable" : "no_text",
                        "error", (extOut.error() != null ? extOut.error() : "No readable text found.")
                                + " Your file stays attached below so it saves with your product — paste the text manually or fill the fields below."));
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (PdfTextExtractor.PageText pt : extOut.pages()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(pt.text());
            }
            sendJson(ex, 200, buildAutofillResponse(ctx, sb.toString().trim(), extOut.engine(), allowAi));
            return;
        }

        // ---- OpenLLM Chat Assistant ----
        if ("POST".equals(method) && "/api/ai/chat".equals(path)) {
            if (!auth.allowRate("chat:" + ctx.userId(), 20, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many questions. Wait a minute.")); return; }
            Map<String, Object> b = readJson(ex);
            String question = Json.strOrEmpty(b, "question");
            if (question.isBlank()) { sendJson(ex, 400, Json.map("ok", false, "error", "Ask a question about your warranties.")); return; }
            String productId = Json.strVal(b, "productId");
            List<Map<String, Object>> authorized;
            if (productId != null) {
                Map<String, Object> one = vault.getProductDetail(ctx, productId);
                authorized = one == null ? List.of() : List.of(one);
            } else {
                authorized = vault.listAuthorizedProducts(ctx, null, "all", "expiry_asc", false);
            }
            Map<String, Object> pref = db.queryOne("SELECT ai_chat_consent FROM reminder_preferences WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
            boolean consent = pref != null && Json.boolVal(pref, "ai_chat_consent", false);
            OpenLlmAdapter.ChatResult cr = llm.answerWarrantyQuestion(ctx.userId(), consent, question, authorized, DateService.localToday(ctx.timezone()));
            sendJson(ex, 200, Json.map(
                    "ok", cr.ok(),
                    "aiUsed", cr.aiUsed(),
                    "status", cr.status(),
                    "message", cr.message(),
                    "fallbackLookup", cr.fallbackText(),
                    "citations", cr.citations(),
                    "model", cr.model()
            ));
            return;
        }

        // ---- Reminders / Notifications ----
        if ("GET".equals(method) && "/api/notifications".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "data", worker.listNotifications(ctx)));
            return;
        }
        if ("POST".equals(method) && "/api/notifications/read-all".equals(path)) {
            worker.markAllRead(ctx);
            sendJson(ex, 200, Json.map("ok", true));
            return;
        }
        if (path.startsWith("/api/notifications/") && path.endsWith("/read") && "POST".equals(method)) {
            String nid = path.substring("/api/notifications/".length(), path.length() - "/read".length());
            worker.markRead(ctx, nid);
            sendJson(ex, 200, Json.map("ok", true));
            return;
        }
        if ("POST".equals(method) && "/api/reminders/run-now".equals(path)) {
            if (!ctx.isOperator() && !"development".equalsIgnoreCase(config.appEnv)) {
                sendJson(ex, 403, Json.map("ok", false, "error", "Forbidden"));
                return;
            }
            sendJson(ex, 200, Json.map("ok", true, "result", worker.runOnce()));
            return;
        }
        if ("POST".equals(method) && "/api/reminders/send-test".equals(path)) {
            sendJson(ex, 200, worker.sendTestPreview(ctx));
            return;
        }
        if ("GET".equals(method) && "/api/db/stats".equals(path)) {
            Map<String, Object> counts = Json.map(
                    "profiles", db.count("SELECT COUNT(*) FROM profiles;"),
                    "products", db.count("SELECT COUNT(*) FROM products WHERE deleted_at IS NULL;"),
                    "warranties", db.count("SELECT COUNT(*) FROM warranties;"),
                    "documents", db.count("SELECT COUNT(*) FROM documents WHERE deleted_at IS NULL;"),
                    "service_records", db.count("SELECT COUNT(*) FROM service_records;"),
                    "claim_drafts", db.count("SELECT COUNT(*) FROM claim_drafts;"),
                    "tickets", db.count("SELECT COUNT(*) FROM tickets;"),
                    "notifications", db.count("SELECT COUNT(*) FROM notifications;"),
                    "delivery_attempts", db.count("SELECT COUNT(*) FROM delivery_attempts;"),
                    "sandbox_outbox", db.count("SELECT COUNT(*) FROM sandbox_outbox;"),
                    "booking_requests", db.count("SELECT COUNT(*) FROM booking_requests;"),
                    "extension_orders", db.count("SELECT COUNT(*) FROM extension_orders;"),
                    "community_reviews", db.count("SELECT COUNT(*) FROM community_reviews;")
            );
            sendJson(ex, 200, Json.map("ok", true, "dbPath", db.getDbPath().getFileName().toString(), "engine", "SQLite 3.51 (WAL + FKs)", "tables", counts));
            return;
        }

        // ---- Household & Invitations ----
        if ("GET".equals(method) && "/api/household".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "data", vault.getHouseholdOverview(ctx)));
            return;
        }
        if ("POST".equals(method) && "/api/household/invitations".equals(path)) {
            Map<String, Object> b = readJson(ex);
            Map<String, Object> res = vault.createInvitation(ctx, Json.strVal(b, "email"), Json.strOrEmpty(b, "role"), Json.strVal(b, "relationship"));
            sendJson(ex, statusOf(res, 201), res);
            return;
        }
        if ("POST".equals(method) && "/api/household/invitations/accept".equals(path)) {
            Map<String, Object> b = readJson(ex);
            Map<String, Object> res = vault.acceptInvitation(ctx, Json.strVal(b, "token"));
            sendJson(ex, statusOf(res, 200), res);
            return;
        }
        if (path.startsWith("/api/household/invitations/") && "DELETE".equals(method)) {
            String invId = path.substring("/api/household/invitations/".length());
            sendJson(ex, 200, vault.revokeInvitation(ctx, invId));
            return;
        }

        // ---- Support Tickets ----
        if ("GET".equals(method) && "/api/tickets".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "tickets", support.listTickets(ctx, query.get("status"))));
            return;
        }
        if ("POST".equals(method) && "/api/tickets".equals(path)) {
            Map<String, Object> res = support.createTicket(ctx, readJson(ex));
            sendJson(ex, Json.boolVal(res, "ok", false) ? 201 : statusOf(res, 400), res);
            return;
        }
        if (path.startsWith("/api/tickets/")) {
            String[] segs = path.substring("/api/tickets/".length()).split("/");
            String tid = segs[0];
            if (segs.length == 1 && "GET".equals(method)) {
                Map<String, Object> t = support.getTicket(ctx, tid);
                if (t == null) sendJson(ex, 404, Json.map("ok", false, "error", "Ticket not found."));
                else sendJson(ex, 200, Json.map("ok", true, "ticket", t));
                return;
            }
            if (segs.length == 2 && "messages".equals(segs[1]) && "POST".equals(method)) {
                Map<String, Object> b = readJson(ex);
                Map<String, Object> res = support.replyTicket(ctx, tid, Json.strOrEmpty(b, "body"), Json.boolVal(b, "asStaff", false));
                sendJson(ex, statusOf(res, 201), res);
                return;
            }
            if (segs.length == 2 && "status".equals(segs[1]) && "PATCH".equals(method)) {
                Map<String, Object> b = readJson(ex);
                Map<String, Object> res = support.updateTicketStatus(ctx, tid, Json.strOrEmpty(b, "status"), Json.boolVal(b, "assignToMe", false) ? "true" : "false");
                sendJson(ex, statusOf(res, 200), res);
                return;
            }
        }

        // ---- MFA-Protected Operations Console ----
        if ("GET".equals(method) && "/api/ops/summary".equals(path)) {
            int days = 30;
            try { if (query.get("days") != null) days = Integer.parseInt(query.get("days")); } catch (NumberFormatException ignored) {}
            Map<String, Object> res = support.getOpsSummary(ctx, days);
            sendJson(ex, statusOf(res, 200), res);
            return;
        }

        // ---- Insights (real computed analytics from authorized records) ----
        if ("GET".equals(method) && "/api/insights".equals(path)) {
            List<Map<String, Object>> all = vault.listAuthorizedProducts(ctx, null, "all", "expiry_asc", false);
            LocalDate today = DateService.localToday(ctx.timezone());
            Map<String, Integer> byStatus = new LinkedHashMap<>();
            Map<String, Integer> byCategory = new LinkedHashMap<>();
            long totalPurchaseMinor = 0;
            long totalServiceMinor = 0;
            int missingDocs = 0;
            List<Map<String, Object>> upcoming90 = new ArrayList<>();
            for (Map<String, Object> p : all) {
                String st = Json.strOrEmpty(p, "status");
                byStatus.put(st, byStatus.getOrDefault(st, 0) + 1);
                String cat = Json.strOrEmpty(p, "category").isBlank() ? "Other" : Json.strOrEmpty(p, "category");
                byCategory.put(cat, byCategory.getOrDefault(cat, 0) + 1);
                Long pr = Json.longVal(p, "purchase_price_minor");
                if (pr != null) totalPurchaseMinor += pr;
                Long sc = Json.longVal(p, "service_cost_minor");
                if (sc != null) totalServiceMinor += sc;
                Long dc = Json.longVal(p, "doc_count");
                if (dc == null || dc == 0) missingDocs++;
                String endStr = Json.strVal(p, "effective_end_date");
                LocalDate endD = DateService.parseDate(endStr);
                if (endD != null) {
                    long days = java.time.temporal.ChronoUnit.DAYS.between(today, endD);
                    if (days >= 0 && days <= 90) {
                        upcoming90.add(Json.map("id", p.get("id"), "name", p.get("name"), "brand", p.get("brand"),
                                "endDate", endStr, "formattedEnd", p.get("formatted_end"), "daysRemaining", days,
                                "status", st, "statusLabel", p.get("status_label")));
                    }
                }
            }
            sendJson(ex, 200, Json.map("ok", true, "data", Json.map(
                    "totalProducts", all.size(),
                    "byStatus", byStatus,
                    "byCategory", byCategory,
                    "missingDocuments", missingDocs,
                    "totalPurchaseMinor", totalPurchaseMinor,
                    "totalPurchaseFormatted", DateService.formatMoneyMinor(totalPurchaseMinor, ctx.currency()),
                    "totalServiceMinor", totalServiceMinor,
                    "totalServiceFormatted", DateService.formatMoneyMinor(totalServiceMinor, ctx.currency()),
                    "upcoming90", upcoming90,
                    "aiConfigured", llm.isConfigured()
            )));
            return;
        }
        if ("POST".equals(method) && "/api/ai/insights-brief".equals(path)) {
            if (!auth.allowRate("chat:" + ctx.userId(), 20, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many requests.")); return; }
            List<Map<String, Object>> all = vault.listAuthorizedProducts(ctx, null, "all", "expiry_asc", false);
            long svcTotal = 0;
            for (Map<String, Object> p : all) {
                Long sc = Json.longVal(p, "service_cost_minor");
                if (sc != null) svcTotal += sc;
            }
            Map<String, Object> pref = db.queryOne("SELECT ai_chat_consent FROM reminder_preferences WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
            boolean consent = pref != null && Json.boolVal(pref, "ai_chat_consent", false);
            OpenLlmAdapter.ChatResult cr = llm.generateInsightsSummary(ctx.userId(), consent, all, svcTotal, ctx.currency(), DateService.localToday(ctx.timezone()));
            sendJson(ex, 200, Json.map("ok", cr.ok(), "aiUsed", cr.aiUsed(), "status", cr.status(),
                    "message", cr.message(), "fallbackLookup", cr.fallbackText(), "citations", cr.citations(), "model", cr.model()));
            return;
        }
        if ("POST".equals(method) && "/api/ai/consent".equals(path)) {
            Map<String, Object> b = readJson(ex);
            boolean enableChat = Json.boolVal(b, "aiChatConsent", true);
            boolean enableExt = Json.boolVal(b, "aiExtractionConsent", true);
            String now = DateService.nowIso();
            db.execTx(
                    "UPDATE reminder_preferences SET ai_chat_consent=" + SqliteDb.sqlBool(enableChat)
                            + ", ai_extraction_consent=" + SqliteDb.sqlBool(enableExt)
                            + ", updated_at=" + SqliteDb.sqlText(now)
                            + " WHERE user_id=" + SqliteDb.sqlText(ctx.userId()),
                    "INSERT INTO consent_events (id, user_id, consent_type, granted, source, created_at) VALUES ("
                            + SqliteDb.sqlText(SecurityUtil.uuid()) + ", " + SqliteDb.sqlText(ctx.userId())
                            + ", 'ai_chat', " + SqliteDb.sqlBool(enableChat) + ", 'ai_drawer', " + SqliteDb.sqlText(now) + ")"
            );
            sendJson(ex, 200, Json.map("ok", true, "user", auth.getProfilePublic(ctx.userId())));
            return;
        }

        // ---- Integrations Status & Diagnostics (ZERO secrets leaked!) ----
        if ("GET".equals(method) && "/api/integrations/status".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "data", Json.map(
                    "llm", Json.map(
                            "provider", config.llmProvider,
                            "configured", llm.isConfigured(),
                            "host", llm.getEndpointHost(),
                            "model", llm.getModelName(),
                            "dailyQuota", llm.getDailyQuota(),
                            "dailyUsed", llm.getDailyUsed(ctx.userId())
                    ),
                    "email", Json.map(
                            "provider", "Resend",
                            "configured", email.isConfigured(),
                            "webhookSecretConfigured", !config.resendWebhookSecret.isBlank(),
                            "fromConfigured", !config.resendFromEmail.isBlank()
                    ),
                    "ocr", Json.map(
                            "pdfTextBuiltIn", true,
                            "tesseractInstalled", config.isTesseractAvailable(),
                            "pdftoppmInstalled", !config.ocrPdftoppmPath.isBlank(),
                            "visionOcrAvailable", config.isVisionOcrAvailable(),
                            "imageOcrAvailable", config.isAnyImageOcrAvailable()
                    ),
                    "sms", Json.map(
                            "provider", config.smsProvider,
                            "configured", config.isSmsConfigured()
                    ),
                    "whatsapp", Json.map(
                            "provider", "Meta WhatsApp Cloud API",
                            "configured", config.isWhatsAppConfigured(),
                            "templateConfigured", !config.whatsappTemplateName.isBlank()
                    ),
                    "database", Json.map(
                            "activeBackend", "SQLite 3.51 (WAL + FKs)",
                            "supabaseMigrationsReady", true,
                            "rlsPoliciesIncluded", true
                    ),
                    "channels", Json.map(
                            "inApp", true,
                            "calendarIcs", true,
                            "csvExport", true,
                            "pushEnabled", config.pushEnabled,
                            "smsEnabled", config.smsEnabled,
                            "whatsappEnabled", config.whatsappEnabled
                    ),
                    "auth", Json.map(
                            "totpMfa", true,
                            "googleOauthEnabled", config.googleOauthEnabled
                    ),
                    "partners", Json.map(
                            "partnersEnabled", config.partnersEnabled,
                            "sandboxMode", config.partnerSandboxMode,
                            "communityEnabled", config.communityEnabled
                    )
            )));
            return;
        }
        if ("POST".equals(method) && "/api/integrations/test-llm".equals(path)) {
            sendJson(ex, 200, llm.pingLive(ctx.userId()));
            return;
        }
        if ("POST".equals(method) && "/api/ai/tailor-checklist".equals(path)) {
            if (!auth.allowRate("chat:" + ctx.userId(), 20, 60_000)) { sendJson(ex, 429, Json.map("ok", false, "error", "Too many requests.")); return; }
            Map<String, Object> b = readJson(ex);
            String productId = Json.strVal(b, "productId");
            String issue = Json.strOrEmpty(b, "issueSummary");
            Map<String, Object> p = productId == null ? null : vault.getProductDetail(ctx, productId);
            if (p == null) { sendJson(ex, 404, Json.map("ok", false, "error", "Product not found.")); return; }
            Map<String, Object> pref = db.queryOne("SELECT ai_chat_consent FROM reminder_preferences WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
            boolean consent = pref != null && Json.boolVal(pref, "ai_chat_consent", false);
            String prompt = "List 4 concise practical items/steps to prepare before visiting the service centre for " + Json.strOrEmpty(p, "name")
                    + " regarding: " + (issue.isBlank() ? "warranty inspection" : issue)
                    + ". Mention relevant saved exclusions if applicable, and never promise claim approval.";
            OpenLlmAdapter.ChatResult cr = llm.answerWarrantyQuestion(ctx.userId(), consent, prompt, List.of(p), DateService.localToday(ctx.timezone()));
            sendJson(ex, 200, Json.map("ok", cr.ok(), "aiUsed", cr.aiUsed(), "status", cr.status(),
                    "message", cr.message(), "fallbackLookup", cr.fallbackText(), "model", cr.model()));
            return;
        }

        // ---- Gated Stage 3 Partner Endpoints (active in local sandbox when PARTNERS_ENABLED=true) ----
        if ("GET".equals(method) && "/api/partners/service-centers".equals(path)) {
            if (!config.partnersEnabled) {
                sendJson(ex, 200, Json.map("ok", true, "partnersEnabled", false, "centers", List.of(),
                        "message", "Partner directory is disabled until verified service-centre partnerships are configured."));
                return;
            }
            sendJson(ex, 200, Json.map("ok", true, "partnersEnabled", true, "sandboxMode", config.partnerSandboxMode,
                    "centers", partners.listVerifiedCenters(query.get("brand"), config.partnerSandboxMode)));
            return;
        }
        if ("GET".equals(method) && "/api/partners/bookings".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "sandboxMode", config.partnerSandboxMode, "bookings", partners.listBookings(ctx)));
            return;
        }
        if ("GET".equals(method) && "/api/partners/slots".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "booked", partners.listBookedSlots(query.get("centerId"), query.get("date"))));
            return;
        }
        if ("POST".equals(method) && "/api/partners/bookings".equals(path)) {
            Map<String, Object> b = readJson(ex);
            Map<String, Object> res = partners.requestBooking(ctx, Json.strVal(b, "productId"), Json.strVal(b, "serviceCenterId"),
                    Json.strVal(b, "requestedDate"), Json.strVal(b, "requestedSlot"), Json.strVal(b, "issue"));
            sendJson(ex, Json.boolVal(res, "ok", false) ? 201 : statusOf(res, 400), res);
            return;
        }
        if ("GET".equals(method) && "/api/partners/extensions".equals(path)) {
            sendJson(ex, 200, Json.map("ok", true, "sandboxMode", config.partnerSandboxMode, "orders", partners.listExtensionOrders(ctx)));
            return;
        }
        if ("POST".equals(method) && "/api/partners/extensions".equals(path)) {
            Map<String, Object> b = readJson(ex);
            Map<String, Object> res = partners.createExtensionOrder(ctx, Json.strVal(b, "productId"),
                    Json.strOrEmpty(b, "providerName").isBlank() ? "Sandbox Protect India" : Json.strOrEmpty(b, "providerName"),
                    Json.strOrEmpty(b, "planCode").isBlank() ? "EXT_1Y" : Json.strOrEmpty(b, "planCode"),
                    Json.intVal(b, "durationMonths") == null ? 12 : Json.intVal(b, "durationMonths"),
                    Json.longVal(b, "amountMinor") == null ? 199900L : Json.longVal(b, "amountMinor"),
                    Json.boolVal(b, "eligibilityChecked", false),
                    Json.boolVal(b, "termsAccepted", false));
            sendJson(ex, Json.boolVal(res, "ok", false) ? 201 : statusOf(res, 400), res);
            return;
        }
        if ("GET".equals(method) && "/api/community".equals(path)) {
            if (!config.communityEnabled) {
                sendJson(ex, 200, Json.map("ok", true, "enabled", false, "reviews", List.of(), "tips", List.of()));
                return;
            }
            sendJson(ex, 200, Json.map("ok", true, "enabled", true, "sandboxMode", config.partnerSandboxMode,
                    "reviews", partners.listCommunityReviews(config.partnerSandboxMode),
                    "tips", partners.listCommunityTips(config.partnerSandboxMode)));
            return;
        }
        if ("POST".equals(method) && "/api/community/reviews".equals(path)) {
            Map<String, Object> b = readJson(ex);
            Map<String, Object> res = partners.addCommunityReview(ctx, Json.strVal(b, "centerName"),
                    Json.intVal(b, "rating") == null ? 5 : Json.intVal(b, "rating"), Json.strVal(b, "body"));
            sendJson(ex, Json.boolVal(res, "ok", false) ? 201 : statusOf(res, 400), res);
            return;
        }
        if ("POST".equals(method) && "/api/community/reports".equals(path)) {
            Map<String, Object> b = readJson(ex);
            Map<String, Object> res = partners.reportCommunityItem(ctx, Json.strVal(b, "targetType"), Json.strVal(b, "targetId"), Json.strVal(b, "reason"));
            sendJson(ex, statusOf(res, 201), res);
            return;
        }

        sendJson(ex, 404, Json.map("ok", false, "error", "API endpoint not found."));
    }

    private void serveStaticOrSpa(HttpExchange ex, String rawPath) throws IOException {
        String path = (rawPath == null || rawPath.isEmpty()) ? "/" : rawPath;
        if (path.contains("..")) { sendText(ex, 400, "text/plain", "Bad request"); return; }

        // Serve actual static files (css, js, svg, png, ico, etc.)
        String reqMethod = ex.getRequestMethod();
        boolean isHead = "HEAD".equalsIgnoreCase(reqMethod);
        if (!"/".equals(path) && path.contains(".")) {
            Path target = publicRoot.resolve(path.substring(1)).normalize();
            if (target.startsWith(publicRoot) && Files.isRegularFile(target)) {
                byte[] bytes = Files.readAllBytes(target);
                String mime = guessMime(target.toString());
                ex.getResponseHeaders().set("Content-Type", mime);
                ex.getResponseHeaders().set("Cache-Control", "public, max-age=300");
                if (isHead) {
                    ex.getResponseHeaders().set("Content-Length", String.valueOf(bytes.length));
                    ex.sendResponseHeaders(200, -1);
                } else {
                    ex.sendResponseHeaders(200, bytes.length);
                    ex.getResponseBody().write(bytes);
                }
                return;
            }
            sendText(ex, 404, "text/plain", "Not found");
            return;
        }

        if (!PUBLIC_PATHS.contains(path)) {
            ex.getResponseHeaders().set("X-Robots-Tag", "noindex, nofollow");
        }
        Path index = publicRoot.resolve("index.html");
        byte[] html = Files.readAllBytes(index);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        if (isHead) {
            ex.getResponseHeaders().set("Content-Length", String.valueOf(html.length));
            ex.sendResponseHeaders(200, -1);
        } else {
            ex.sendResponseHeaders(200, html.length);
            ex.getResponseBody().write(html);
        }
    }

    private void addSecurityHeaders(HttpExchange ex, String path) {
        Headers h = ex.getResponseHeaders();
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "strict-origin-when-cross-origin");
        h.set("Permissions-Policy", "camera=(self), microphone=(), geolocation=()");
        h.set("Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; "
                        + "font-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'");
        if (config.cookieSecure) {
            h.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        }
    }

    private void setSessionCookie(HttpExchange ex, String token) {
        String secure = config.cookieSecure ? "; Secure" : "";
        ex.getResponseHeaders().add("Set-Cookie",
                SESSION_COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Lax; Max-Age=" + (config.sessionTtlHours * 3600) + secure);
    }

    private void clearSessionCookie(HttpExchange ex) {
        String secure = config.cookieSecure ? "; Secure" : "";
        ex.getResponseHeaders().add("Set-Cookie", SESSION_COOKIE + "=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0" + secure);
    }

    private String extractSessionToken(HttpExchange ex) {
        String cookie = ex.getRequestHeaders().getFirst("Cookie");
        if (cookie == null) return null;
        for (String part : cookie.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(SESSION_COOKIE + "=")) {
                return trimmed.substring((SESSION_COOKIE + "=").length()).trim();
            }
        }
        return null;
    }

    private String clientIp(HttpExchange ex) {
        if (config.trustProxyHeaders) {
            String xff = ex.getRequestHeaders().getFirst("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) return xff.split(",")[0].trim();
        }
        return ex.getRemoteAddress() == null ? "local" : ex.getRemoteAddress().getAddress().getHostAddress();
    }

    private Map<String, Object> readJson(HttpExchange ex) throws IOException {
        byte[] b = readBodyLimited(ex, 1024 * 1024);
        if (b.length == 0) return Map.of();
        return Json.parseObject(new String(b, StandardCharsets.UTF_8));
    }

    private byte[] readBodyLimited(HttpExchange ex, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        try (InputStream is = ex.getRequestBody()) {
            int n;
            while ((n = is.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) throw new IllegalArgumentException("Request body exceeds maximum allowed size.");
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private void sendJson(HttpExchange ex, int status, Object obj) throws IOException {
        byte[] bytes = Json.stringify(obj).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
    }

    private void sendText(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
    }

    private static int statusOf(Map<String, Object> res, int okDefault) {
        if (Json.boolVal(res, "ok", false)) return okDefault;
        Integer st = Json.intVal(res, "status");
        return st == null ? 400 : st;
    }

    private static String guessMime(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html")) return "text/html; charset=utf-8";
        if (p.endsWith(".css")) return "text/css; charset=utf-8";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".json")) return "application/json; charset=utf-8";
        if (p.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null || raw.isBlank()) return m;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1)));
            }
        }
        return m;
    }

    private static String urlDecode(String s) {
        try { return URLDecoder.decode(s, StandardCharsets.UTF_8); } catch (Exception e) { return s; }
    }

    private static String headerOr(HttpExchange ex, String name, String def) {
        String v = ex.getRequestHeaders().getFirst(name);
        return (v == null || v.isBlank()) ? def : v;
    }

    private Map<String, Object> buildAutofillResponse(AuthService.SessionContext ctx, String rawText, String baseEngine, boolean allowAi) {
        Map<String, Object> pref = db.queryOne("SELECT ai_extraction_consent FROM reminder_preferences WHERE user_id = " + SqliteDb.sqlText(ctx.userId()) + ";");
        boolean consent = pref != null && Json.boolVal(pref, "ai_extraction_consent", false);
        boolean aiUsed = false;
        String engine = baseEngine;
        List<InvoiceParser.ExtractedDraftItem> items = List.of();

        if (allowAi && consent && llm.isConfigured()) {
            List<InvoiceParser.ExtractedDraftItem> aiItems = llm.structureInvoiceText(ctx.userId(), true, rawText);
            if (aiItems != null && !aiItems.isEmpty()) {
                items = aiItems;
                aiUsed = true;
                engine = baseEngine + "+openllm";
            }
        }
        if (items.isEmpty()) {
            items = InvoiceParser.parsePages(List.of(new PdfTextExtractor.PageText(1, rawText)));
            engine = baseEngine + "+parser";
        }
        if (items.isEmpty()) {
            return Json.map("ok", false, "status", "no_fields", "error", "Could not detect product fields in that text. Fill the fields manually below.");
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (InvoiceParser.ExtractedDraftItem it : items) {
            Map<String, Object> ev = it.evidence();
            String covSum = extractEvSnippet(ev, "coverageSummary");
            String excl = extractEvSnippet(ev, "exclusions");
            out.add(Json.map(
                    "productName", it.productName(),
                    "brand", it.brand(),
                    "category", it.category(),
                    "modelNumber", it.modelNumber(),
                    "serialNumber", it.serialNumber(),
                    "retailer", it.retailer(),
                    "purchaseDate", it.purchaseDate(),
                    "purchasePriceMinor", it.purchasePriceMinor(),
                    "termMode", it.termMode(),
                    "durationMonths", it.durationMonths(),
                    "explicitEndDate", it.explicitEndDate(),
                    "coverageSummary", covSum,
                    "exclusions", excl,
                    "needsReview", it.needsReview(),
                    "reviewReasons", it.reviewReasons(),
                    "evidence", ev
            ));
        }
        return Json.map(
                "ok", true,
                "aiUsed", aiUsed,
                "engine", engine,
                "model", aiUsed ? llm.getModelName() : null,
                "extractedText", rawText.length() > 4000 ? rawText.substring(0, 4000) : rawText,
                "items", out
        );
    }

    private static String extractEvSnippet(Map<String, Object> ev, String key) {
        if (ev == null || !(ev.get(key) instanceof Map<?, ?> m)) return null;
        Object s = m.get("snippet");
        return s == null || String.valueOf(s).isBlank() ? null : String.valueOf(s);
    }

    private static String officialBrandSupportUrl(String brand) {
        if (brand == null) return "";
        return switch (brand.trim().toLowerCase(Locale.ROOT)) {
            case "samsung" -> "https://www.samsung.com/in/support/service-center/";
            case "apple" -> "https://locate.apple.com/in/en/";
            case "lg" -> "https://www.lg.com/in/support/find-service-center";
            case "sony" -> "https://locator.sony/en_IN/servicecenters/";
            case "dell" -> "https://www.dell.com/support/home/en-in";
            case "bosch" -> "https://www.bosch-home.in/service/contact-and-service";
            case "hp" -> "https://support.hp.com/in-en/service-center";
            case "lenovo" -> "https://support.lenovo.com/in/en/servicelocator";
            case "whirlpool" -> "https://www.whirlpoolindia.com/service-support";
            case "daikin" -> "https://www.daikinindia.com/service-locator";
            case "oneplus" -> "https://www.oneplus.in/support/service-center";
            default -> "";
        };
    }

    private String sitemapUrl(String path) {
        return "  <url><loc>" + SecurityUtil.escapeHtml(config.appBaseUrl + path) + "</loc></url>\n";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castObjList(List<?> l) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : l) if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
        return out;
    }
}
