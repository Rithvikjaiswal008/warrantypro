import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

public class CdpShotsV2 {
    private final WebSocket ws;
    private final ConcurrentHashMap<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    private int nextId = 1;
    private final StringBuilder partial = new StringBuilder();

    public CdpShotsV2(String wsUrl) throws Exception {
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
        ws.sendText("{\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}", true).get(10, TimeUnit.SECONDS);
        return f.get(20, TimeUnit.SECONDS);
    }

    void setVp(int w, int h, boolean mobile) throws Exception {
        send("Emulation.setDeviceMetricsOverride", "{\"width\":" + w + ",\"height\":" + h + ",\"deviceScaleFactor\":2,\"mobile\":" + mobile + "}");
    }

    void go(String url, int waitMs) throws Exception {
        send("Page.navigate", "{\"url\":\"" + url + "\"}");
        Thread.sleep(waitMs);
    }

    String eval(String expr) throws Exception {
        String esc = expr.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        String res = send("Runtime.evaluate", "{\"expression\":\"" + esc + "\",\"returnByValue\":true}");
        Matcher m = Pattern.compile("\"value\"\\s*:\\s*(\"[^\"]*\"|\\d+|true|false|null)").matcher(res);
        return m.find() ? m.group(1) : res;
    }

    void shot(String path) throws Exception {
        String res = send("Page.captureScreenshot", "{\"format\":\"png\"}");
        Matcher m = Pattern.compile("\"data\"\\s*:\\s*\"([^\"]+)\"").matcher(res);
        if (!m.find()) throw new IllegalStateException("No screenshot data for " + path);
        byte[] png = Base64.getDecoder().decode(m.group(1));
        Files.write(Path.of(path), png);
        System.out.println("  [SHOT] " + path + " (" + png.length + " bytes)");
    }

    public static void main(String[] args) throws Exception {
        String outDir = "/Users/rithvikjaiswal/.gemini/antigravity/scratch/warrantypro/screenshots";
        String baseUrl = "http://127.0.0.1:8080";
        Path profile = Files.createTempDirectory("wp-chrome2-");
        Process proc = new ProcessBuilder(
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                "--headless=new", "--disable-gpu", "--no-sandbox",
                "--remote-debugging-port=9230", "--user-data-dir=" + profile, "about:blank"
        ).redirectErrorStream(true).start();

        try {
            HttpClient http = HttpClient.newHttpClient();
            String wsUrl = null;
            for (int i = 0; i < 30; i++) {
                Thread.sleep(250);
                try {
                    String list = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:9230/json/list")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Matcher m = Pattern.compile("\"webSocketDebuggerUrl\"\\s*:\\s*\"([^\"]+)\"").matcher(list);
                    if (m.find()) { wsUrl = m.group(1); break; }
                } catch (Exception ignored) {}
            }
            CdpShotsV2 cdp = new CdpShotsV2(wsUrl);
            cdp.send("Page.enable", "{}");
            cdp.send("Runtime.enable", "{}");
            cdp.setVp(1440, 900, false);

            // Login
            cdp.go(baseUrl + "/login", 600);
            cdp.eval("document.getElementById('login-email').value='demo@warrantypro.local';document.getElementById('login-pass').value='DemoVault!2026';document.querySelector('form button[type=submit]').click();");
            Thread.sleep(1000);

            // Upgraded Dashboard
            cdp.go(baseUrl + "/app", 800);
            cdp.shot(outDir + "/v2-dashboard-desktop.png");

            // Insights with SVG donut + category bars + live AI button
            cdp.go(baseUrl + "/insights", 800);
            cdp.eval("document.querySelector('button.btn-primary').click();");
            Thread.sleep(3500); // wait for live Groq AI response!
            cdp.shot(outDir + "/v2-insights-ai-live.png");

            // Service Centres
            cdp.go(baseUrl + "/service-centers", 700);
            cdp.shot(outDir + "/v2-service-centers.png");

            // Book Repair
            cdp.go(baseUrl + "/booking", 700);
            cdp.shot(outDir + "/v2-booking.png");

            // Open live AI Drawer on Dashboard
            cdp.go(baseUrl + "/app", 700);
            cdp.eval("document.querySelector('button[aria-label=\"Ask WarrantyPro AI\"]').click();");
            Thread.sleep(300);
            cdp.eval("document.querySelector('.ai-drawer-foot .pill').click();");
            Thread.sleep(3500);
            cdp.shot(outDir + "/v2-ai-drawer-live.png");

            // Mobile Insights check (zero overflow)
            cdp.setVp(390, 844, true);
            cdp.go(baseUrl + "/insights", 700);
            System.out.println("  [CHECK] /insights @ 390px scrollWidth ok=" + cdp.eval("document.documentElement.scrollWidth <= window.innerWidth"));
            cdp.shot(outDir + "/v2-insights-mobile.png");
        } finally {
            proc.destroyForcibly();
            try (var walk = Files.walk(profile)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
            } catch (IOException ignored) {}
        }
    }
}
