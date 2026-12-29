import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

public class CdpShotsV3 {
    private final WebSocket ws;
    private final ConcurrentHashMap<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
    private int nextId = 1;
    private final StringBuilder partial = new StringBuilder();

    public CdpShotsV3(String wsUrl) throws Exception {
        this.ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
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

    void go(String url, int waitMs) throws Exception { send("Page.navigate", "{\"url\":\"" + url + "\"}"); Thread.sleep(waitMs); }
    String eval(String expr) throws Exception {
        String esc = expr.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        return send("Runtime.evaluate", "{\"expression\":\"" + esc + "\",\"returnByValue\":true}");
    }
    void shot(String path) throws Exception {
        String res = send("Page.captureScreenshot", "{\"format\":\"png\"}");
        Matcher m = Pattern.compile("\"data\"\\s*:\\s*\"([^\"]+)\"").matcher(res);
        if (!m.find()) throw new IllegalStateException("No data for " + path);
        byte[] png = Base64.getDecoder().decode(m.group(1));
        Files.write(Path.of(path), png);
        System.out.println("  [SHOT] " + path + " (" + png.length + " bytes)");
    }

    public static void main(String[] args) throws Exception {
        String out = "/Users/rithvikjaiswal/.gemini/antigravity/scratch/warrantypro/screenshots";
        String base = "http://127.0.0.1:8080";
        Path profile = Files.createTempDirectory("wp-chrome3-");
        Process proc = new ProcessBuilder(
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                "--headless=new", "--disable-gpu", "--no-sandbox",
                "--remote-debugging-port=9231", "--user-data-dir=" + profile, "about:blank"
        ).redirectErrorStream(true).start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            String wsUrl = null;
            for (int i = 0; i < 30; i++) {
                Thread.sleep(250);
                try {
                    String list = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:9231/json/list")).build(),
                            HttpResponse.BodyHandlers.ofString()).body();
                    Matcher m = Pattern.compile("\"webSocketDebuggerUrl\"\\s*:\\s*\"([^\"]+)\"").matcher(list);
                    if (m.find()) { wsUrl = m.group(1); break; }
                } catch (Exception ignored) {}
            }
            CdpShotsV3 cdp = new CdpShotsV3(wsUrl);
            cdp.send("Page.enable", "{}");
            cdp.send("Runtime.enable", "{}");
            cdp.send("Emulation.setDeviceMetricsOverride", "{\"width\":1440,\"height\":900,\"deviceScaleFactor\":2,\"mobile\":false}");

            cdp.go(base + "/login", 600);
            cdp.eval("document.getElementById('login-email').value='demo@warrantypro.local';document.getElementById('login-pass').value='DemoVault!2026';document.querySelector('form button[type=submit]').click();");
            Thread.sleep(1000);

            // Integrations Hub + run live LLM ping
            cdp.go(base + "/integrations", 700);
            cdp.eval("document.querySelector('button.btn-primary').click();");
            Thread.sleep(1800);
            cdp.shot(out + "/v3-integrations-hub.png");

            // Command Palette (Cmd+K)
            cdp.go(base + "/app", 600);
            cdp.eval("document.dispatchEvent(new KeyboardEvent('keydown',{key:'k',metaKey:true}));");
            Thread.sleep(500);
            cdp.shot(out + "/v3-command-palette.png");

            // Product Detail + Prepare claim tab
            cdp.go(base + "/products", 600);
            cdp.eval("document.querySelector('table tbody a.product-card-title').click();");
            Thread.sleep(700);
            cdp.shot(out + "/v3-product-detail.png");
        } finally {
            proc.destroyForcibly();
            try (var walk = Files.walk(profile)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
            } catch (IOException ignored) {}
        }
    }
}
