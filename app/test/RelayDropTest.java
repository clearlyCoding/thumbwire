package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The relay connection breaking in the middle of an action, against a real relay (relay/) with a
 * proxy in between that can cut the connection or go silent, as a phone moving between networks does:
 * how fast the phone is back, that nothing runs twice, and that the phone knows which answer got lost.
 * (What Claude is then told: DropTest and JournalTest.)
 *   java -cp out:json.jar dev.phonebridge.app.bridge.RelayDropTest <relay port>
 */
public class RelayDropTest {
    static int failures;
    static final AtomicInteger taps = new AtomicInteger();
    static volatile long answerMs;
    static final List<Socket> socks = new CopyOnWriteArrayList<>();
    static volatile boolean silent;
    static volatile int bytesPerSec;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok: " : "FAIL: ") + what);
        if (!ok) failures++;
    }

    static void pump(Socket a, Socket b, Socket[] pair, boolean up) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[16384];
            try {
                for (int n; (n = a.getInputStream().read(buf)) > 0; ) {
                    while (silent && socks.contains(pair[0])) Thread.sleep(20);
                    if (up && bytesPerSec > 0) Thread.sleep(n * 1000L / bytesPerSec);
                    b.getOutputStream().write(buf, 0, n);
                }
            } catch (Exception ignored) {
            }
            try { a.close(); b.close(); } catch (Exception ignored) { }
        });
        t.setDaemon(true);
        t.start();
    }

    static String post(HttpClient h, String url, String tool, int pad) throws Exception {
        JSONObject m = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", new JSONObject().put("name", tool).put("arguments", new JSONObject().put("pad", pad)));
        HttpResponse<String> r = h.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(m.toString())).build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode() + " " + r.body();
    }

    static long until(java.util.function.BooleanSupplier c, long max) throws Exception {
        long s = System.currentTimeMillis();
        while (!c.getAsBoolean() && System.currentTimeMillis() - s < max) Thread.sleep(20);
        return System.currentTimeMillis() - s;
    }

    public static void main(String[] args) throws Exception {
        int relayPort = Integer.parseInt(args[0]);
        HttpServer phone = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        phone.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        phone.createContext("/", x -> {
            JSONObject p = new JSONObject(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getJSONObject("params");
            String text = "read";
            if (p.getString("name").equals("tap")) text = "Tapped Send (" + taps.incrementAndGet() + ").\nScreen now:\nprivate things";
            try { Thread.sleep(answerMs); } catch (InterruptedException ignored) { }
            text += "x".repeat(p.getJSONObject("arguments").optInt("pad"));
            byte[] b = new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("result", new JSONObject().put("content",
                    new JSONArray().put(new JSONObject().put("type", "text").put("text", text)))).toString().getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        phone.start();

        ServerSocket proxy = new ServerSocket(0);
        Thread acc = new Thread(() -> {
            try {
                while (true) {
                    Socket a = proxy.accept(), b = new Socket("127.0.0.1", relayPort);
                    Socket[] pair = {a, b};
                    if (!silent) { } else socks.clear(); // the silent network is left behind; new connections work
                    if (!silent) socks.add(a);
                    pump(a, b, pair, true);
                    pump(b, a, pair, false);
                }
            } catch (Exception ignored) {
            }
        });
        acc.setDaemon(true);
        acc.start();

        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        AtomicInteger connects = new AtomicInteger();
        RelayClient rc = new RelayClient("ws://127.0.0.1:" + proxy.getLocalPort(), new RelayClient.Signer() {
            public byte[] publicKey() { return kp.getPublic().getEncoded(); }

            public byte[] sign(byte[] d) throws Exception {
                Signature s = Signature.getInstance("SHA256withECDSA");
                s.initSign(kp.getPrivate());
                s.update(d);
                return s.sign();
            }
        }, phone.getAddress().getPort(), "test", (c, b, e) -> { if (c) connects.incrementAndGet(); });
        List<String> lost = new CopyOnWriteArrayList<>(), answered = new CopyOnWriteArrayList<>();
        rc.calls = new RelayClient.Calls() {
            @Override public void answered(String call) { answered.add(call); }
            @Override public void lost(String call) { lost.add(call); }
        };
        rc.start();
        until(() -> rc.connected, 5000);
        String url = "http://127.0.0.1:" + relayPort + rc.base.substring(rc.base.indexOf("/p/")) + "/" + "a".repeat(32) + "/mcp";
        HttpClient h = HttpClient.newHttpClient();

        String r = post(h, url, "tap", 0);
        check(r.startsWith("200") && r.contains("Tapped Send (1)"), "a normal tap");
        Thread.sleep(300);
        check(answered.size() == 1 && lost.isEmpty(), "its answer is known to have arrived");

        // Cut while the tap is running.
        Thread.sleep(10500); // long enough for the connection to count as a working one
        answerMs = 800;
        CompletableFuture<String> f = CompletableFuture.supplyAsync(() -> { try { return post(h, url, "tap", 0); } catch (Exception e) { return "" + e; } });
        until(() -> taps.get() == 2, 3000);
        int n = connects.get();
        for (Socket s : socks) s.close();
        long back = until(() -> connects.get() > n, 10000);
        check(!f.get().contains("Tapped Send"), "Claude gets an error when the connection is cut mid-tap: " + f.get().trim());
        check(back < 2000, "back after a cut in " + back + " ms");
        answerMs = 0;
        Thread.sleep(1000);
        r = post(h, url, "screen", 0);
        check(r.startsWith("200") && lost.size() == 1 && !answered.contains(lost.get(0)), "the phone knows which answer got lost");
        check(taps.get() == 2, "nothing ran twice");

        // The network goes silent without closing anything.
        post(h, url, "screen", 0);
        int n2 = connects.get();
        silent = true;
        long gone = until(() -> connects.get() > n2, 60000);
        silent = false;
        check(gone < 13000, "a silent connection noticed and replaced in " + gone + " ms (was up to 80 s)");

        // A big answer on a slow network isn't a dead connection.
        until(() -> rc.connected, 5000);
        int n3 = connects.get();
        bytesPerSec = 60000;
        r = post(h, url, "screen", 440000);
        bytesPerSec = 0;
        check(r.startsWith("200") && connects.get() == n3, "a 1.2 MB answer at 480 kbit/s gets through on the same connection");

        // The slowest that still counts as alive. (Smaller, because the relay itself waits 20 s for its own ping's answer.)
        int n4 = connects.get();
        bytesPerSec = 26000;
        r = post(h, url, "screen", 440000);
        bytesPerSec = 0;
        check(r.startsWith("200") && connects.get() == n4, "and at 200 kbit/s");
        rc.stop();
        System.out.println(failures == 0 ? "PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
