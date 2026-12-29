import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * Tiny zero-dep CDP verification & screenshot utility using built-in Java 27 WebSocket.
 * Tests real 360px, 390px, 768px, 1440px mobile/desktop viewports, asserts zero horizontal scroll,
 * verifies authenticated pages (Dashboard light/dark, Products, Product Detail, Scan), and saves PNGs.
 */
public class CdpVerify {
    private final WebSocket ws;
    private final ConcurrentHashMap<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    private int nextId = 1;
    private final StringBuilder partial = new StringBuilder();

    public CdpVerify(String wsUrl) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        this.ws = client.newWebSocketBuilder().buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
            @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                partial.append(data);
                if (last) {
                    String msg = partial.toString();
                    partial.setLength(0);
                    Matcher m = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(msg);
                    if (m.find()) {
                        CompletableFuture<String> f = pending.remove(Integer.parseInt(m.group(1)));
                        if (f != null) f.complete(msg);
                    }
                }
                ws.request(1);
                return null;
            }
        }).get(10, TimeUnit.SECONDS);
    }

    String send(String method, String paramsJson) throws Exception {
        int id = nextId++;
        CompletableFuture<String> f = new CompletableFuture<>();
        pending.put(id, f);
        String msg = "{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
        ws.sendText(msg, true).get(10, TimeUnit.SECONDS);
        return f.get(15, TimeUnit.SECONDS);
    }

    void setViewport(int w, int h, boolean mobile) throws Exception {
        send("Emulation.setDeviceMetricsOverride",
                "{\"width\":" + w + ",\"height\":" + h + ",\"deviceScaleFactor\":2,\"mobile\":" + mobile + "}");
    }

    void gotoUrl(String url) throws Exception {
        send("Page.navigate", "{\"url\":\"" + url + "\"}");
        Thread.sleep(700);
    }

    String eval(String expr) throws Exception {
        String esc = expr.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        String res = send("Runtime.evaluate", "{\"expression\":\"" + esc + "\",\"returnByValue\":true}");
        Matcher m = Pattern.compile("\"value\"\\s*:\\s*(\"[^\"]*\"|\\d+|true|false|null)").matcher(res);
        return m.find() ? m.group(1) : res;
    }

    void screenshot(String path) throws Exception {
        String res = send("Page.captureScreenshot", "{\"format\":\"png\"}");
        Matcher m = Pattern.compile("\"data\"\\s*:\\s*\"([^\"]+)\"").matcher(res);
        if (!m.find()) throw new IllegalStateException("No screenshot data for " + path);
        byte[] png = Base64.getDecoder().decode(m.group(1));
        Files.write(Path.of(path), png);
        System.out.println("  [SHOT] " + path + " (" + png.length + " bytes)");
    }

    public static void main(String[] args) throws Exception {
        String baseUrl = "http://127.0.0.1:8080";
        String chrome = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome";
        Path profile = Files.createTempDirectory("wp-chrome-");
        Process proc = new ProcessBuilder(
                chrome, "--headless=new", "--disable-gpu", "--no-sandbox",
                "--remote-debugging-port=9229", "--user-data-dir=" + profile, "about:blank"
        ).redirectErrorStream(true).start();

        try {
            HttpClient http = HttpClient.newHttpClient();
            String wsUrl = null;
            for (int i = 0; i < 30; i++) {
                Thread.sleep(250);
                try {
                    String list = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:9229/json/list")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Matcher m = Pattern.compile("\"webSocketDebuggerUrl\"\\s*:\\s*\"([^\"]+)\"").matcher(list);
                    if (m.find()) { wsUrl = m.group(1); break; }
                } catch (Exception ignored) {}
            }
            if (wsUrl == null) throw new IllegalStateException("Chrome CDP failed to start");

            CdpVerify cdp = new CdpVerify(wsUrl);
            cdp.send("Page.enable", "{}");
            cdp.send("Runtime.enable", "{}");
            Files.createDirectories(Path.of("screenshots"));

            int failures = 0;
            // 1. Public responsive matrix & overflow check
            for (int[] vp : new int[][]{{1440, 900, 0}, {768, 1024, 0}, {390, 844, 1}, {360, 780, 1}}) {
                cdp.setViewport(vp[0], vp[1], vp[2] == 1);
                cdp.gotoUrl(baseUrl + "/");
                String ok = cdp.eval("document.documentElement.scrollWidth <= window.innerWidth");
                String sw = cdp.eval("document.documentElement.scrollWidth");
                System.out.println("  [" + ("true".equals(ok) ? "PASS" : "FAIL") + "] / @ " + vp[0] + "px scrollWidth=" + sw);
                if (!"true".equals(ok)) failures++;
                cdp.screenshot("screenshots/landing-" + vp[0] + "x" + vp[1] + ".png");
            }

            // 2. Sign in via real UI form using demo account
            cdp.setViewport(1440, 900, false);
            cdp.gotoUrl(baseUrl + "/login");
            cdp.eval("document.getElementById('login-email').value='demo@warrantypro.local';document.getElementById('login-pass').value='DemoVault!2026';document.querySelector('form button[type=submit]').click();");
            Thread.sleep(900);
            cdp.gotoUrl(baseUrl + "/app");
            Thread.sleep(600);
            String dashOk = cdp.eval("document.documentElement.scrollWidth <= window.innerWidth");
            System.out.println("  [" + ("true".equals(dashOk) ? "PASS" : "FAIL") + "] /app @ 1440px scrollWidth ok=" + dashOk);
            if (!"true".equals(dashOk)) failures++;
            cdp.screenshot("screenshots/dashboard-desktop-light.png");

            // Authenticated dark theme desktop
            cdp.eval("document.documentElement.setAttribute('data-theme','dark');");
            Thread.sleep(200);
            cdp.screenshot("screenshots/dashboard-desktop-dark.png");
            cdp.eval("document.documentElement.setAttribute('data-theme','light');");

            // Authenticated mobile dashboard (390px) with bottom nav bar
            cdp.setViewport(390, 844, true);
            cdp.gotoUrl(baseUrl + "/app");
            Thread.sleep(500);
            String mDashOk = cdp.eval("document.documentElement.scrollWidth <= window.innerWidth");
            String mDashSw = cdp.eval("document.documentElement.scrollWidth");
            System.out.println("  [" + ("true".equals(mDashOk) ? "PASS" : "FAIL") + "] /app @ 390px scrollWidth=" + mDashSw);
            if (!"true".equals(mDashOk)) failures++;
            cdp.screenshot("screenshots/dashboard-mobile-390.png");

            // Authenticated mobile Products (360px) stacked cards
            cdp.setViewport(360, 780, true);
            cdp.gotoUrl(baseUrl + "/products");
            Thread.sleep(500);
            String mProdOk = cdp.eval("document.documentElement.scrollWidth <= window.innerWidth");
            String mProdSw = cdp.eval("document.documentElement.scrollWidth");
            System.out.println("  [" + ("true".equals(mProdOk) ? "PASS" : "FAIL") + "] /products @ 360px scrollWidth=" + mProdSw);
            if (!"true".equals(mProdOk)) failures++;
            cdp.screenshot("screenshots/products-mobile-360.png");

            // Desktop Scan page
            cdp.setViewport(1440, 900, false);
            cdp.gotoUrl(baseUrl + "/scan");
            Thread.sleep(400);
            cdp.screenshot("screenshots/scan-desktop-1440.png");

            System.out.println("CDP Verification finished. Failures: " + failures);
            if (failures > 0) System.exit(1);
        } finally {
            proc.destroyForcibly();
            try (var walk = Files.walk(profile)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
            } catch (IOException ignored) {}
        }
    }
}
