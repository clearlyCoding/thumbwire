package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * The network going away in the middle of a tap, end to end: a stand-in relay, the app's real
 * RelayClient, McpServer and Tools, and a pretend phone that counts how often Send was tapped.
 */
public final class DropTest {
    static int pass, fail;

    static synchronized void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static boolean waitFor(BooleanSupplier c, long ms) throws Exception {
        for (long end = System.nanoTime() + ms * 1000000; System.nanoTime() < end; Thread.sleep(5)) if (c.getAsBoolean()) return true;
        return c.getAsBoolean();
    }

    /** Run with "private": everything over the private link. */
    static boolean priv;
    /** Different in every run, so that a call meant for another run's phone can't tap on this one. */
    static final String TOKEN = "tok-tok-tok-" + Long.toHexString(new java.security.SecureRandom().nextLong() | 1L << 62);
    static final String HOST = "abcdefghijklmnop.phone.test";
    static PhoneCert.Keys tlsKeys;

    static FakeRelay relay() throws Exception { return new FakeRelay(priv ? HOST : null); }

    /** The phone's TLS key with a certificate for its name, as if the relay had brought it earlier. */
    static PhoneCert.Keys keys() throws Exception {
        java.nio.file.Path f = java.nio.file.Files.createTempDirectory("tw").resolve("k.p12");
        Process p = new ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-alias", "k", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=x", "-ext", "san=dns:" + HOST, "-validity", "90", "-storetype", "PKCS12", "-storepass", "secret", "-keystore", f.toString())
                .redirectErrorStream(true).start();
        String said = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new Exception(said);
        java.security.KeyStore ks = java.security.KeyStore.getInstance(f.toFile(), "secret".toCharArray());
        java.security.PrivateKey k = (java.security.PrivateKey) ks.getKey("k", "secret".toCharArray());
        java.security.cert.Certificate c = ks.getCertificate("k");
        return new PhoneCert.Keys() {
            public java.security.PrivateKey privateKey() { return k; }
            public byte[] publicKey() { return c.getPublicKey().getEncoded(); }
            public byte[] sign(byte[] d) { throw new UnsupportedOperationException(); }
            public byte[][] savedChain() throws Exception { return new byte[][]{c.getEncoded()}; }
            public void saveChain(byte[][] c) {}
        };
    }

    private static final java.util.Set<Integer> given = new java.util.HashSet<>();

    /**
     * A port nobody else is handed. Not one the system picks (new ServerSocket(0)): between closing it
     * and the phone's server listening on it, another test's phone could get the same one, and the taps
     * meant for one landed on the other. Those are all above 32767.
     */
    static synchronized int freePort() throws Exception {
        java.util.Random rnd = new java.security.SecureRandom();
        for (int i = 0; i < 200; i++) {
            int p = 10000 + rnd.nextInt(22000);
            if (!given.add(p)) continue;
            try (ServerSocket s = new ServerSocket(p)) { return p; } catch (java.io.IOException taken) { /* the next one */ }
        }
        throw new java.io.IOException("no free port");
    }

    static final RelayClient.Signer KEY = new RelayClient.Signer() {
        public byte[] publicKey() { return new byte[]{1}; }
        public byte[] sign(byte[] d) { return new byte[]{2}; }
    };

    /** Phone, server, connection and relay, all connected. */
    static final class Rig {
        final FakeRelay relay = relay();
        final FakePhone phone = new FakePhone();
        final FakePhone.Button send = new FakePhone.Button("Send", "android.widget.Button", 900, 2150, 1040, 2290);
        final RelayClient rc;
        final McpServer server;
        final List<String> errors = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile long downAt, upAt;

        Rig() throws Exception {
            FakePhone.Window w = phone.add(new FakePhone.Window("Chat", "org.chat", 1, 0, 0, 1080, 2400).with(send));
            w.focused = true;
            send.tapped = () -> w.buttons.add(new FakePhone.Button("Sent " + send.taps, "android.widget.TextView", 40, 300 + 60 * send.taps, 400, 350 + 60 * send.taps));
            int port = freePort();
            server = new McpServer(port, TOKEN, phone.tools);
            server.start();
            rc = new RelayClient("ws://127.0.0.1:" + relay.ss.getLocalPort(), KEY, tlsKeys, port, "test", (up, base, error) -> {
                if (up) upAt = System.nanoTime();
                else { downAt = System.nanoTime(); errors.add(String.valueOf(error)); }
            });
            rc.calls = phone.tools.journal;
            rc.start();
            waitFor(() -> relay.now != null && rc.connected, 5000);
            Thread.sleep(200); // the phone's own server is listening
        }

        boolean backAfter(int n) throws Exception { return waitFor(() -> relay.count() > n && relay.now != null && rc.connected, 12000); }
    }

    static final String TAP = "{\"text\":\"Send\"}";

    /** The spec's test: the link goes at the moment the finger touches Send. */
    static void cutMidTap() throws Exception {
        Rig r = new Rig();
        boolean[] once = {false};
        r.phone.onGesture = () -> {
            if (once[0]) return;
            once[0] = true;
            r.relay.now.cut();
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        };
        CompletableFuture<JSONObject> first = r.relay.tool("tap", TAP);
        boolean back = r.backAfter(1);
        check("cut mid-tap: connected again within 5 s", back && RelayClient.ms(r.upAt - r.downAt) < 5000);
        // Claude never got an answer and tries again at once.
        String t = FakeRelay.said(r.relay.tool("tap", TAP), 60000);
        check("cut mid-tap: Send was tapped exactly once", r.send.taps == 1 && !first.isDone());
        check("cut mid-tap: Claude is told that it was done, with the screen", t != null && t.startsWith("NOT DONE AGAIN: this same tap was already done")
                && t.contains("it was done. Tapped [") && t.contains("Sent 1"));
        Thread.sleep(Journal.TOGETHER_MS + 300); // reading the answer takes Claude longer than this
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("cut mid-tap: asked for once more, it is done", r.send.taps == 2 && t.startsWith("Tapped ["));
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("and with the link up, taps aren't held", r.send.taps == 3 && t.startsWith("Tapped ["));
    }

    /** Mobile data that passes nothing any more, with no error on either side. */
    static void silentMidTap() throws Exception {
        Rig r = new Rig();
        long[] at = {0};
        r.phone.onGesture = () -> {
            if (at[0] != 0) return;
            at[0] = System.nanoTime();
            r.relay.now.dead = true;
        };
        r.relay.tool("tap", TAP);
        boolean back = r.backAfter(1);
        long took = RelayClient.ms(r.upAt - at[0]);
        check("silent link: noticed and connected again in " + took + " ms, under 5 s", back && took < 5000);
        check("silent link: and says why: " + r.errors, r.errors.size() == 1 && r.errors.get(0).contains("didn't answer for 3 seconds while Claude was using the phone"));
        // Claude looks first instead: the look carries the report, and then a tap is Claude's own decision.
        String t = FakeRelay.said(r.relay.tool("screen", "{}"), 30000);
        check("silent link: a look says what became of the tap", t != null && t.startsWith("(The phone's connection dropped earlier") && t.contains("- tap: it was done. Tapped [") && t.contains("Sent 1"));
        check("silent link: one tap", r.send.taps == 1);
        Thread.sleep(Journal.TOGETHER_MS + 300);
        t = FakeRelay.said(r.relay.tool("press_key", "{\"key\":\"back\"}"), 30000);
        check("silent link: after the report, other actions aren't held", !t.startsWith("NOT DONE"));
        // Another chat may have done that look, so the same tap is held once, then it's Claude's own decision.
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("silent link: the same tap again is held once", t.startsWith("NOT DONE AGAIN") && r.send.taps == 1);
        Thread.sleep(Journal.TOGETHER_MS + 300);
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("silent link: then done", t.startsWith("Tapped [") && r.send.taps == 2);
    }

    /** No signal for 6 seconds, then the same connection goes on: Claude gets its answer and nothing is lost. */
    static void noSignal() throws Exception {
        Rig r = new Rig();
        java.util.concurrent.atomic.AtomicInteger looks = new java.util.concurrent.atomic.AtomicInteger();
        FakeRelay.Conn c = r.relay.now;
        r.rc.reach = () -> { looks.incrementAndGet(); return false; };
        r.phone.onGesture = () -> c.stuck = true;
        CompletableFuture<JSONObject> tap = r.relay.tool("tap", TAP);
        waitFor(() -> c.stuck, 10000);
        r.phone.onGesture = () -> {};
        Thread.sleep(6000);
        c.stuck = false;
        String t = FakeRelay.said(tap, 20000);
        check("no signal for 6 s: the connection is kept and the answer arrives (" + looks + " looks)", t != null && t.startsWith("Tapped [") && r.errors.isEmpty()
                && r.relay.count() == 1 && r.send.taps == 1 && looks.get() >= 2 && looks.get() <= 5);
        r.rc.giveUpMs = 5000;
        FakeRelay.Conn d = r.relay.now;
        d.stuck = true;
        r.relay.tool("press_key", "{\"key\":\"back\"}");
        boolean back = r.backAfter(1);
        check("silent for good without a sign that it's reachable: dropped all the same " + r.errors, back && r.errors.size() == 1);
    }

    /** Two chats use the phone: the one that lost nothing gets the report first. */
    static void twoChats() throws Exception {
        Rig r = new Rig();
        r.relay.now.dropBeforeAnswer = true;
        r.relay.tool("tap", TAP, "one");
        r.backAfter(1);
        String t = FakeRelay.said(r.relay.tool("screen", "{}", "two"), 30000);
        boolean other = t != null && t.contains("- tap: it was done");
        Thread.sleep(Journal.TOGETHER_MS + 300);
        t = FakeRelay.said(r.relay.tool("tap", TAP, "one"), 30000);
        check("two chats: the one that lost the answer can't tap Send twice", other && t.startsWith("NOT DONE AGAIN") && r.send.taps == 1);
    }

    /** The link dies while a screenshot is going out: writing it blocks, and nothing can be asked behind it. */
    static void deadInScreenshot() throws Exception {
        byte[] shot = new byte[8000000]; // more than the network stacks hold between them
        Arrays.fill(shot, (byte) 'x');
        LocalServer local = new LocalServer((path, headers, in) -> new LocalServer.Answer(200, path.startsWith("/big") ? shot : new byte[]{'k'}));
        FakeRelay relay = relay();
        long[] at = new long[3];
        RelayClient rc = new RelayClient("ws://127.0.0.1:" + relay.ss.getLocalPort(), KEY, tlsKeys, local.port(), "test", (up, b, e) -> {
            if (!up && at[1] == 0) at[1] = System.nanoTime();
            if (up && at[1] != 0 && at[2] == 0) at[2] = System.nanoTime();
        });
        rc.slowMaxMs = 1000; // the time a big answer is given on a slow link; a normal screenshot gets about this
        rc.start();
        waitFor(() -> relay.now != null && rc.connected, 5000);
        FakeRelay.said0(relay.request("/a-a-a-a-a-a-a-a-a/mcp", "{}"), 5000);
        Thread.sleep(300);
        FakeRelay.Conn c = relay.now;
        c.onBig = () -> { c.dead = true; c.stuck = true; at[0] = System.nanoTime(); };
        relay.request("/big-big-big-big-big/mcp", "{}");
        waitFor(() -> at[2] != 0, 45000);
        long took = RelayClient.ms(at[2] - at[0]);
        check("dead link while a screenshot goes out: connected again in " + took + " ms", at[2] != 0 && took < 6500);
        JSONObject a = FakeRelay.said0(relay.request("/a-a-a-a-a-a-a-a-a/mcp", "{}"), 5000);
        check("and Claude can go on", a != null && FakeRelay.body(a).equals("k"));
    }


    /** The tap was done and answered, but the answer never got out of the relay's end of the link. */
    static void answerLost() throws Exception {
        Rig r = new Rig();
        r.relay.now.dropBeforeAnswer = true;
        r.relay.tool("tap", TAP);
        r.backAfter(1);
        // A different action, decided without knowing how the first ended.
        String t = FakeRelay.said(r.relay.tool("press_key", "{\"key\":\"back\"}"), 30000);
        check("lost answer: another action is held too, with the report", t != null && t.startsWith("NOT DONE YET") && t.contains("- tap: it was done") && r.phone.touches.size() == 1);
        // The report is lost as well: it comes again.
        r = new Rig();
        r.relay.now.dropBeforeAnswer = true;
        r.relay.tool("tap", TAP);
        r.backAfter(1);
        r.relay.now.dropBeforeAnswer = true;
        r.relay.tool("tap", TAP);
        r.backAfter(2);
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("lost report: held again, still one tap", t != null && t.startsWith("NOT DONE AGAIN") && r.send.taps == 1);
    }

    /** The first tap is still under way when Claude repeats it. */
    static void stillRunning() throws Exception {
        Rig r = new Rig();
        boolean[] once = {false};
        r.phone.onGesture = () -> {
            if (once[0]) return;
            once[0] = true;
            r.relay.now.cut();
            try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
        };
        r.relay.tool("tap", TAP);
        r.backAfter(1);
        CompletableFuture<JSONObject> again = r.relay.tool("tap", TAP);
        check("still running: the repeat waits", FakeRelay.said(again, 500) == null);
        String t = FakeRelay.said(again, 30000);
        check("still running: then says it was done, one tap", t != null && t.startsWith("NOT DONE AGAIN") && t.contains("it was done") && r.send.taps == 1);
    }

    /**
     * Claude has the answer, but the connection goes before the phone hears that. The phone can't tell
     * this from a lost answer, so the next same tap is held once, says so, and is done when asked again.
     */
    static void notConfirmed() throws Exception {
        Rig r = new Rig();
        r.relay.now.latePong = 2000;
        String t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        r.relay.now.cut();
        r.backAfter(1);
        check("answer not confirmed: Claude has it", t != null && t.startsWith("Tapped") && r.send.taps == 1);
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("answer not confirmed: the next same tap is held once, and Claude is told", t != null && t.startsWith("NOT DONE AGAIN") && r.send.taps == 1);
        Thread.sleep(Journal.TOGETHER_MS + 300);
        t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("answer not confirmed: asked for once more, it is done", t != null && t.startsWith("Tapped") && r.send.taps == 2);
    }

    /** Drops at random moments, again and again; Claude repeats whatever wasn't answered, and what it is told wasn't done. */
    static void atRandom(int seed) throws Exception {
        Rig r = new Rig();
        java.util.Random rnd = new java.util.Random(seed);
        int wanted = 0, held = 0;
        boolean wrong = false;
        for (int i = 0; i < 6; i++) {
            int n = r.relay.count(), before = r.send.taps;
            FakeRelay.Conn c = r.relay.now;
            CompletableFuture<JSONObject> f = r.relay.tool("tap", TAP);
            Thread.sleep(rnd.nextInt(900));
            c.cut();
            r.backAfter(n);
            wanted++;
            if (!f.isDone()) {
                String t = FakeRelay.said(r.relay.tool("tap", TAP), 60000);
                if (t.startsWith("NOT DONE AGAIN")) held++;
            } else if (FakeRelay.said(f, 0).startsWith("NOT DONE AGAIN")) {
                // The round before ended like notConfirmed(): Claude knows this tap wasn't done, and asks until it is.
                held++;
                Thread.sleep(Journal.TOGETHER_MS + 100);
                for (int k = 0; k < 3 && FakeRelay.said(r.relay.tool("tap", TAP), 60000).startsWith("NOT DONE AGAIN"); k++) Thread.sleep(Journal.TOGETHER_MS + 100);
            }
            if (r.send.taps != before + 1) { wrong = true; System.out.println("round " + i + ": " + (r.send.taps - before) + " taps"); }
            Thread.sleep(Journal.TOGETHER_MS + 100);
        }
        check("random drops (" + seed + "): each tap once, never twice, never skipped (" + held + " repeats held)", !wrong && r.send.taps == wanted);
    }

    /** A big screenshot on a slow link isn't a dead link. And an idle phone isn't kept awake. */
    static void slowAndIdle() throws Exception {
        byte[] big = new byte[500000];
        Arrays.fill(big, (byte) 'x');
        LocalServer local = new LocalServer((path, headers, in) -> new LocalServer.Answer(200, big));
        FakeRelay relay = relay();
        List<String> errors = new java.util.concurrent.CopyOnWriteArrayList<>();
        RelayClient rc = new RelayClient("ws://127.0.0.1:" + relay.ss.getLocalPort(), KEY, tlsKeys, local.port(), "test", (up, b, e) -> { if (!up) errors.add(e); });
        rc.start();
        waitFor(() -> relay.now != null && rc.connected, 5000);
        Thread.sleep(2500);
        check("idle: no signs of life asked for after the first (battery)", relay.pings == 1);
        FakeRelay.said0(relay.request("/a-a-a-a-a-a-a-a-a/mcp", "{}"), 5000);
        waitFor(() -> relay.pings >= 3, 5000);
        relay.now.slow = 60000; // bytes a second: the answer takes about 11 seconds
        long t0 = System.nanoTime();
        JSONObject a = FakeRelay.said0(relay.request("/a-a-a-a-a-a-a-a-a/mcp", "{}"), 40000);
        check("slow link: a big answer arrives whole after " + RelayClient.ms(System.nanoTime() - t0) + " ms, the link is kept", a != null && FakeRelay.body(a).length() == big.length
                && errors.isEmpty() && RelayClient.ms(System.nanoTime() - t0) > 8000);
    }

    /** What only the private link can do wrong. */
    static void privateOnly() throws Exception {
        if (!priv) return;
        // Claude's own connection goes while the phone's to the relay stays up.
        Rig r = new Rig();
        boolean[] once = {false};
        r.phone.onGesture = () -> {
            if (once[0]) return;
            once[0] = true;
            for (java.net.Socket s : r.relay.claude.values()) try { s.close(); } catch (java.io.IOException ignored) { }
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        };
        CompletableFuture<JSONObject> first = r.relay.tool("tap", TAP);
        waitFor(() -> r.send.taps == 1, 10000);
        Thread.sleep(700);
        String t = FakeRelay.said(r.relay.tool("tap", TAP), 30000);
        check("private: Claude's connection drops alone, the repeat is still held", !first.isDone() && r.relay.count() == 1 && r.send.taps == 1 && t != null && t.startsWith("NOT DONE AGAIN"));
        String seen = new String(r.relay.seen.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1);
        check("private: the relay saw neither the tap nor the secret (" + seen.length() + " bytes passed)", seen.length() > 500 && !seen.contains("Send") && !seen.contains("tap") && !seen.contains(TOKEN));
        // Strangers can find the name; their knocking doesn't count as Claude using the phone.
        Rig q = new Rig();
        Thread.sleep(500);
        int pings = q.relay.pings;
        JSONObject no = FakeRelay.said0(q.relay.request("/wrong-wrong-wrong-wrong/mcp", "{}"), 5000);
        Thread.sleep(2500);
        check("private: a stranger is refused and doesn't keep the phone awake (" + (q.relay.pings - pings) + " signs of life)", no != null && no.getInt("s") == 404 && q.relay.pings - pings <= 2);
    }

    /** ChatGPT through the private link: known by its session, its own tool list, its taps done once. */
    static void chatgptPrivately() throws Exception {
        if (!priv) return;
        Rig r = new Rig();
        String path = "/" + TOKEN + "/mcp", chat = "chatgpt-" + "ab".repeat(16);
        JSONObject hello = new JSONObject(FakeRelay.body(r.relay.request(path, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-06-18\",\"clientInfo\":{\"name\":\"openai-mcp\"}}}").get(10, java.util.concurrent.TimeUnit.SECONDS))).getJSONObject("result");
        check("private: ChatGPT connects and gets its own instructions", hello.getString("instructions").endsWith(Tools.CHATGPT_NOTE));
        String list = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
        Assistant[] who = new Assistant[1];
        McpServer.onToolsListed = () -> who[0] = Assistant.asking();
        String gpt = FakeRelay.body(r.relay.request(path, list, chat).get(10, java.util.concurrent.TimeUnit.SECONDS));
        check("private: the app hears it was ChatGPT, which gets the look-only tools", who[0] == Assistant.CHATGPT && gpt.contains("\"read_notifications\""));
        String cl = FakeRelay.body(r.relay.request(path, list, "claude-" + "cd".repeat(16)).get(10, java.util.concurrent.TimeUnit.SECONDS));
        check("private: Claude beside it keeps its own list", who[0] == Assistant.CLAUDE && !cl.contains("\"read_notifications\""));
        McpServer.onToolsListed = null;
        String t = FakeRelay.said(r.relay.tool("tap", TAP, chat), 30000);
        check("private: ChatGPT's tap is done, once", r.send.taps == 1 && t != null && t.startsWith("Tapped ["));
        // Only once Send is tapped: cut any sooner, the tap may never have reached the phone, and the repeat is rightly done.
        FakeRelay.Conn line = r.relay.now;
        r.phone.onGesture = () -> line.dropBeforeAnswer = true;
        r.relay.tool("tap", TAP, chat);
        check("private: back after a drop", r.backAfter(1));
        t = FakeRelay.said(r.relay.tool("tap", TAP, chat), 30000);
        check("private: ChatGPT's repeat after a drop isn't a second tap", r.send.taps == 2 && t != null && t.startsWith("NOT DONE AGAIN"));
    }

    static void waits() {
        long sum = 0;
        for (int i = 0; i < 4; i++) sum += RelayClient.waitMs(i, 0);
        check("four tries within the first 4 seconds", sum < 4000);
        // A relay that takes the connection and drops it at once, hour after hour.
        long clock = 0, lost = 0, wait = 0, early = 0;
        int in = 0;
        for (int brief = 1; clock < 3600000; brief++, in++) {
            lost = RelayClient.lostSince(lost, clock, brief);
            wait = RelayClient.waitMs(brief, clock - lost);
            if (brief <= 10) early = Math.max(early, wait);
            clock += wait + 200;
        }
        check("a link that keeps dropping at once: quick at first, then once a minute (" + in + " tries in an hour)", early <= 5000 && wait == 60000 && in < 180);
        long tries = 0;
        for (long t = 0; t < 60000; tries++) t += RelayClient.waitMs((int) tries, t);
        check("but under the relay's limit of 20 a minute (" + tries + ")", tries < 20);
        check("5 s at most for two minutes, 15 s to a quarter of an hour, then a minute", RelayClient.waitMs(50, 100000) == 5000
                && RelayClient.waitMs(50, 200000) == 15000 && RelayClient.waitMs(50, 1000000) == 60000);
    }

    interface Part { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        priv = args.length > 0 && args[0].equals("private");
        if (priv) tlsKeys = keys();
        waits();
        List<Thread> ts = new ArrayList<>();
        for (Part p : new Part[]{DropTest::cutMidTap, DropTest::silentMidTap, DropTest::noSignal, DropTest::answerLost, DropTest::stillRunning, DropTest::twoChats, DropTest::notConfirmed, DropTest::deadInScreenshot,
                () -> atRandom(1), () -> atRandom(2), () -> atRandom(3), DropTest::slowAndIdle, DropTest::privateOnly, DropTest::chatgptPrivately}) {
            Thread t = new Thread(() -> {
                try { p.run(); } catch (Throwable e) { e.printStackTrace(System.out); check("no crash", false); }
            });
            t.start();
            ts.add(t);
        }
        for (Thread t : ts) t.join();
        System.out.println("DropTest" + (priv ? " over the private link: " : ": ") + pass + " passed, " + fail + " failed");
        System.exit(fail > 0 ? 1 : 0);
    }
}
