import com.sun.net.httpserver.HttpServer;

import dev.phonebridge.app.bridge.RelayClient;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The app's relay client against a real relay (relay/, run with -dev-listen), with a stand-in for
 * Thumbwire's MCP server. Run by app/test/relay-e2e.sh:
 *   java -cp <classes>:json.jar RelayClientTest ws://127.0.0.1:18080 [restart]
 * With "restart" it waits for the relay to be restarted (by the script) and checks the phone
 * comes back on the same address.
 */
public class RelayClientTest {
    static final String TOKEN = "0123456789abcdef0123456789abcdef0123456789abcdef";
    static volatile boolean connected;
    static volatile String base;
    static int failures;

    public static void main(String[] args) throws Exception {
        String relay = args[0];
        boolean restart = args.length > 1 && args[1].equals("restart");

        // Stand-in for Thumbwire's MCP server on 127.0.0.1.
        HttpServer mcp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcp.createContext("/", ex -> {
            byte[] in = ex.getRequestBody().readAllBytes();
            String body = new String(in, StandardCharsets.UTF_8);
            byte[] out;
            if (!ex.getRequestURI().getPath().equals("/" + TOKEN + "/mcp")) {
                out = "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(404, out.length);
            } else {
                String extra = body.contains("\"big\"") ? "x".repeat(3_000_000) : "";
                out = ("{\"echo\":" + org.json.JSONObject.quote(body) + ",\"ua\":" + org.json.JSONObject.quote(ex.getRequestHeaders().getFirst("User-Agent"))
                        + ",\"extra\":\"" + extra + "\"}").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.getResponseHeaders().set("Mcp-Session-Id", "abc");
                ex.sendResponseHeaders(200, out.length);
            }
            try (OutputStream o = ex.getResponseBody()) {
                o.write(out);
            }
        });
        mcp.setExecutor(Executors.newFixedThreadPool(8));
        mcp.start();

        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        RelayClient.Signer signer = new RelayClient.Signer() {
            public byte[] publicKey() { return kp.getPublic().getEncoded(); }

            public byte[] sign(byte[] data) throws Exception {
                Signature s = Signature.getInstance("SHA256withECDSA");
                s.initSign(kp.getPrivate());
                s.update(data);
                return s.sign();
            }
        };
        RelayClient rc = new RelayClient(relay, signer, mcp.getAddress().getPort(), "1.1.0-test", (c, b, e) -> {
            connected = c;
            if (b != null) base = b;
            System.out.println("state: connected=" + c + " base=" + b + (e != null ? " error=" + e : ""));
        });
        rc.start();
        waitFor(() -> connected, 10000, "connect");
        String first = base;

        // A normal MCP request, as Claude sends it.
        String[] r = post(first + "/" + TOKEN + "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        check(r[0].equals("200"), "status " + r[0]);
        check(r[1].contains("tools/list") && r[1].contains("Mcp-Session-Id=abc") && r[1].contains("csp=sandbox"), "answer " + r[1].substring(0, Math.min(300, r[1].length())));
        check(r[1].contains("Thumbwire") || r[1].contains("test-client"), "user agent passed on: " + r[1].substring(0, Math.min(300, r[1].length())));

        // A 3 MB answer (a large screenshot is about this size).
        r = post(first + "/" + TOKEN + "/mcp", "{\"big\":true}");
        check(r[0].equals("200") && r[1].length() > 3_000_000, "big answer: status " + r[0] + " length " + r[1].length());

        // Ten at once.
        ExecutorService ex = Executors.newFixedThreadPool(10);
        List<Future<String[]>> fs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            final int n = i;
            fs.add(ex.submit(() -> post(first + "/" + TOKEN + "/mcp", "{\"n\":" + n + "}")));
        }
        for (int i = 0; i < 10; i++) {
            String[] x = fs.get(i).get();
            check(x[0].equals("200") && x[1].contains("\\\"n\\\":" + i), "parallel " + i + ": " + x[0]);
        }
        ex.shutdown();

        // A wrong secret reaches the phone's server and gets its 404 back.
        r = post(first + "/" + "f".repeat(48) + "/mcp", "{}");
        check(r[0].equals("404"), "wrong secret: " + r[0]);

        if (restart) {
            System.out.println("READY");
            // The relay pings every 25 s: staying connected past that proves the client answers pings.
            Thread.sleep(32000);
            check(connected, "still connected after the relay's pings");
            System.out.println("PINGS-OK");
            waitFor(() -> !connected, 60000, "the relay going away");
            waitFor(() -> connected, 60000, "reconnecting");
            check(first.equals(base), "same address after reconnecting: " + first + " vs " + base);
            r = post(base + "/" + TOKEN + "/mcp", "{\"after\":\"restart\"}");
            check(r[0].equals("200") && r[1].contains("restart"), "after restart: " + r[0]);
        }
        rc.stop();
        mcp.stop(0);
        System.out.println(failures == 0 ? "PASS" : "FAIL (" + failures + ")");
        System.exit(failures == 0 ? 0 : 1);
    }

    interface Cond { boolean ok(); }

    static void waitFor(Cond c, long ms, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!c.ok()) {
            if (System.currentTimeMillis() > end) {
                System.out.println("timed out waiting for " + what);
                System.out.println("FAIL");
                System.exit(1);
            }
            Thread.sleep(100);
        }
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            failures++;
            System.out.println("FAILED: " + what);
        } else {
            System.out.println("ok: " + what.substring(0, Math.min(90, what.length())));
        }
    }

    /** {status, body + " Mcp-Session-Id=…" + " csp=…"} */
    static String[] post(String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", "test-client");
        c.setReadTimeout(60000);
        try (OutputStream o = c.getOutputStream()) {
            o.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int st = c.getResponseCode();
        InputStream in = st >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) in.transferTo(bo);
        String csp = String.valueOf(c.getHeaderField("Content-Security-Policy"));
        return new String[]{String.valueOf(st), bo.toString(StandardCharsets.UTF_8) + " Mcp-Session-Id=" + c.getHeaderField("Mcp-Session-Id")
                + " csp=" + (csp.contains("sandbox") ? "sandbox" : csp)};
    }
}
