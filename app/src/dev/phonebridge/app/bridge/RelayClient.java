package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps this phone connected to a Thumbwire relay, which gives it a public address
 * (https://relay/p/<id>) without a domain or tunnel of its own. Each request Claude sends to that
 * address arrives here and goes to Thumbwire's own MCP server on 127.0.0.1; the answer goes back.
 * The phone proves it holds its key at every connect; its address is derived from that key, so it
 * stays the same. Protocol: relay/relay.go. Plain Java (plus org.json), so it runs in tests too.
 */
public final class RelayClient {
    public static final String SUBPROTOCOL = "thumbwire-relay.v1";
    static final String SIGN_PREFIX = "thumbwire-relay-v1\n";
    static final int MAX_MESSAGE = 32 << 20, MAX_ANSWER = 24 << 20;
    static final String[] ANSWER_HEADERS = {"Content-Type", "Mcp-Session-Id", "Allow", "Access-Control-Allow-Origin",
            "Access-Control-Allow-Methods", "Access-Control-Allow-Headers", "Access-Control-Expose-Headers"};

    /** The phone's key: the public half (X.509 SubjectPublicKeyInfo, EC P-256) and signing with the private half. */
    public interface Signer {
        byte[] publicKey() throws Exception;

        byte[] sign(byte[] data) throws Exception;

        /** The key's Android attestation chain (DER, leaf first), or none: the relay checks it at every connect. */
        default byte[][] chain() throws Exception { return new byte[0][]; }
    }

    public interface Listener {
        /** connected: the relay accepted the phone; base: its address, e.g. https://relay/p/<id>; error: why not. */
        void onState(boolean connected, String base, String error);
    }

    /**
     * How long the relay may be silent before the connection counts as dead. It pings every 25
     * seconds, busy or not, so one missed ping plus 10 seconds is enough. It was 80 seconds, and a
     * phone whose mobile data went silent stayed unreachable for most of that time.
     */
    static final int QUIET_MS = 35000;
    /** QUIET_MS; a test makes it shorter. */
    int quietMs = QUIET_MS;

    private final URI uri;
    private final Signer signer;
    private final int localPort;
    private final String appVersion;
    private final Listener listener;
    private final ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "relay-request");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean stopped;
    private volatile WebSocket ws;
    private volatile Thread thread;
    private volatile long retryNow;
    /** While Claude is using the phone, a dead connection has to show quickly; otherwise the relay's slow pings do. */
    static long busyMs = 120_000, checkEveryMs = 3000, deadAfterMs = 7000;
    /** The slowest upload that still counts as alive, in bytes per millisecond (about 200 kbit/s). */
    static final long SLOWEST = 25;
    private final Object requests = new Object();
    /** Why watch() gave up on the current connection, or null. */
    private volatile String dead;
    private long lastRequest = System.nanoTime() - 3_600_000_000_000L;
    private final Undelivered undelivered = new Undelivered();
    /** Whether the phone is locked now: then a report of earlier actions names only the tools. */
    public volatile java.util.function.BooleanSupplier locked = () -> false;
    public volatile String lastError;
    public volatile String base;
    public volatile boolean connected;
    /** What the relay made of this phone's key at the last connect: verified, unverified or modified. */
    public volatile String trust;

    public RelayClient(String relay, Signer signer, int localPort, String appVersion, Listener listener) {
        this.uri = relayUri(relay);
        this.signer = signer;
        this.localPort = localPort;
        this.appVersion = appVersion;
        this.listener = listener;
    }

    /**
     * "relay.example.com", "https://relay.example.com/" or "wss://…" → wss://relay.example.com/v1/connect.
     * Plain ws:// only for this device or the emulator's host (testing).
     */
    public static URI relayUri(String relay) {
        String r = relay.trim();
        if (r.isEmpty()) throw new IllegalArgumentException("no relay address");
        if (r.startsWith("https://")) r = "wss://" + r.substring(8);
        else if (r.startsWith("http://")) r = "ws://" + r.substring(7);
        else if (!r.startsWith("wss://") && !r.startsWith("ws://")) r = "wss://" + r;
        URI u = URI.create(r);
        if (u.getHost() == null) throw new IllegalArgumentException("not a relay address: " + relay);
        if ("ws".equals(u.getScheme()) && !isLocal(u.getHost()))
            throw new IllegalArgumentException("the relay must use HTTPS (only a test relay on this device may use plain HTTP)");
        return URI.create(u.getScheme() + "://" + u.getRawAuthority() + "/v1/connect");
    }

    static boolean isLocal(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("10.0.2.2");
    }

    public void start() {
        Thread t = new Thread(this::loop, "relay");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    public void stop() {
        stopped = true;
        WebSocket w = ws;
        if (w != null) closeOffThread(w);
        Thread t = thread;
        if (t != null) t.interrupt();
        pool.shutdownNow();
        pinger.shutdownNow();
        wake();
    }

    /**
     * Closing the secure connection writes to the network, which Android forbids on the app's main
     * thread (NetworkOnMainThreadException), and stop() is called from buttons such as "New link".
     */
    static void closeOffThread(WebSocket w) {
        closer.accept(w::close);
    }

    /** Runs a close on its own thread; a test swaps it to check that stop() never closes inline. */
    static volatile java.util.function.Consumer<Runnable> closer = r -> {
        Thread t = new Thread(r, "relay-close");
        t.setDaemon(true);
        t.start();
    };

    /** The network changed: drop the connection and reconnect now instead of waiting for a timeout. */
    public void reconnectNow() {
        retryNow = System.currentTimeMillis();
        WebSocket w = ws;
        if (w != null) closeOffThread(w);
        Thread t = thread;
        if (t != null && ws == null) t.interrupt();
    }

    private void loop() {
        long backoff = 1000;
        while (!stopped) {
            long began = System.currentTimeMillis();
            String error;
            boolean refused = false;
            try {
                session();
                error = "the relay closed the connection" + (ws != null && !ws.closeReason.isEmpty() ? " (" + ws.closeReason + ")" : "");
            } catch (Refused e) {
                error = e.getMessage();
                refused = true; // blocked or full: don't hammer the relay
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (dead != null) error = dead;
            dead = null;
            WebSocket w = ws;
            ws = null;
            if (w != null) {
                w.close();
                undelivered.dropped(w, w.lastPong());
            }
            wake(); // the connection's watcher ends
            if (stopped) break;
            boolean worked = connected;
            connected = false;
            lastError = error;
            notifyState();
            long wait;
            if (refused) {
                wait = 60000;
            } else if (worked && System.currentTimeMillis() - began > 10000) {
                wait = 250; // it was working: go straight back
                backoff = 1000;
            } else {
                wait = backoff;
                backoff = Math.min(backoff * 2, 15000);
                if (busy()) wait = Math.min(wait, 3000);
            }
            wait += (long) (Math.random() * 750);
            long until = System.currentTimeMillis() + wait;
            while (!stopped && System.currentTimeMillis() < until && retryNow < began) {
                try {
                    Thread.sleep(Math.min(500, Math.max(1, until - System.currentTimeMillis())));
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    static final class Refused extends IOException {
        Refused(String m) { super(m); }
    }

    private void session() throws Exception {
        WebSocket w = WebSocket.connect(uri, SUBPROTOCOL, "Thumbwire/" + appVersion, 20000, MAX_MESSAGE);
        ws = w;
        JSONObject ch = new JSONObject(need(w.readText()));
        if (!"challenge".equals(ch.optString("t"))) throw new IOException("unexpected answer from the relay");
        String nonce = ch.getString("nonce");
        byte[] sig = signer.sign((SIGN_PREFIX + WebSocket.hostHeader(uri) + "\n" + nonce).getBytes(StandardCharsets.UTF_8));
        JSONObject hello = new JSONObject().put("t", "hello").put("key", Base64.getEncoder().encodeToString(signer.publicKey()))
                .put("sig", Base64.getEncoder().encodeToString(sig)).put("app", appVersion);
        byte[][] chain = signer.chain();
        if (chain != null && chain.length > 0) {
            org.json.JSONArray a = new org.json.JSONArray();
            for (byte[] c : chain) a.put(Base64.getEncoder().encodeToString(c));
            hello.put("chain", a);
        }
        w.sendText(hello.toString());
        JSONObject welcome = new JSONObject(need(w.readText()));
        if ("error".equals(welcome.optString("t"))) throw new Refused(welcome.optString("msg", "the relay refused this phone"));
        if (!"welcome".equals(welcome.optString("t"))) throw new IOException("unexpected answer from the relay");
        base = welcome.getString("base");
        trust = welcome.optString("trust", "");
        connected = true;
        lastError = null;
        notifyState();
        w.setReadTimeout(quietMs);
        // While Claude is using the phone, watch() notices a dead connection much sooner than that.
        Thread watcher = new Thread(() -> watch(w), "relay-watch");
        watcher.setDaemon(true);
        watcher.start();
        while (!stopped) {
            String text;
            try {
                text = w.readText();
            } catch (SocketTimeoutException e) {
                throw new IOException("nothing heard from the relay for " + quietMs / 1000 + " seconds, so the connection was dead");
            }
            if (text == null) return;
            JSONObject m = new JSONObject(text);
            String t = m.optString("t");
            if (t.equals("req")) {
                requested();
                pool.execute(() -> answer(w, m));
            }
            else if (t.equals("error")) throw new Refused(m.optString("msg", "the relay dropped this phone"));
        }
    }

    private boolean busy() {
        synchronized (requests) {
            return System.nanoTime() - lastRequest < busyMs * 1_000_000;
        }
    }

    private void requested() {
        synchronized (requests) {
            lastRequest = System.nanoTime();
            requests.notifyAll();
        }
    }

    private void wake() {
        synchronized (requests) {
            requests.notifyAll();
        }
    }

    /**
     * Moving between networks can leave a connection that looks open and carries nothing. While Claude
     * is using the phone this asks the relay for a sign of life every few seconds and drops a silent
     * connection, so the phone reconnects at once. Does nothing (and costs no battery) the rest of the time.
     */
    private void watch(WebSocket w) {
        try {
            while (!stopped && ws == w && !w.isClosed()) {
                synchronized (requests) {
                    if (System.nanoTime() - lastRequest >= busyMs * 1_000_000) {
                        requests.wait();
                        continue;
                    }
                }
                // On its own thread: sending waits while a big answer is on its way out.
                pinger.execute(() -> {
                    try {
                        w.ping();
                    } catch (IOException e) {
                        w.close();
                    }
                });
                Thread.sleep(checkEveryMs);
                long quiet = w.silentMs();
                if (quiet > deadAfterMs + w.unconfirmedBytes() / SLOWEST) {
                    dead = "nothing heard from the relay for " + quiet / 1000 + " seconds while Claude was using the phone, so the connection was dead";
                    closeOffThread(w);
                    return;
                }
            }
        } catch (InterruptedException ignored) {
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // stopping
        }
    }

    /** One ping at a time; more while one waits are pointless. */
    private final ExecutorService pinger = new java.util.concurrent.ThreadPoolExecutor(0, 1, 30, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(1), r -> {
        Thread t = new Thread(r, "relay-ping");
        t.setDaemon(true);
        return t;
    }, new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());

    private static String need(String s) throws IOException {
        if (s == null) throw new IOException("the relay closed the connection");
        return s;
    }

    private void notifyState() {
        Listener l = listener;
        if (l != null) {
            try {
                l.onState(connected, base, lastError);
            } catch (Exception ignored) {
            }
        }
    }

    /** One request from Claude: to Thumbwire's MCP server on this phone, and the answer back. */
    private void answer(WebSocket w, JSONObject m) {
        long rid = m.optLong("rid");
        JSONObject res = new JSONObject();
        String tool = null, said = "";
        java.util.List<Undelivered.Sent> before = java.util.Collections.emptyList();
        try {
            res.put("t", "res").put("rid", rid);
            String method = m.optString("m", "POST"), path = m.optString("p", "/");
            if (!path.startsWith("/") || path.contains("..")) throw new IOException("bad path");
            byte[] body = Base64.getDecoder().decode(m.optString("b", ""));
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + localPort + path).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(5000);
            c.setReadTimeout(140000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            JSONObject h = m.optJSONObject("h");
            if (h != null) {
                for (Iterator<String> it = h.keys(); it.hasNext(); ) {
                    String k = it.next();
                    c.setRequestProperty(k, h.optString(k));
                }
            }
            if (body.length > 0) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body);
                }
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] out = readAll(in);
            JSONObject rh = new JSONObject();
            for (String k : ANSWER_HEADERS) {
                String v = c.getHeaderField(k);
                if (v != null) rh.put(k, v);
            }
            c.disconnect();
            tool = Undelivered.action(body);
            if (tool != null) said = Undelivered.said(out);
            // Only an answer Claude reads as a tool's can carry the report.
            java.util.List<Undelivered.Sent> l = undelivered.take(System.currentTimeMillis());
            if (!l.isEmpty()) {
                byte[] with = Undelivered.withNote(out, Undelivered.note(l, System.currentTimeMillis(), locked.getAsBoolean()));
                if (with == null) undelivered.giveBack(l);
                else {
                    out = with;
                    before = l;
                }
            }
            res.put("s", status).put("h", rh).put("b", Base64.getEncoder().encodeToString(out));
        } catch (Exception e) {
            try {
                String msg = new JSONObject().put("error", "Thumbwire on the phone couldn't answer: " + e.getMessage()).toString();
                res.put("s", 502).put("h", new JSONObject().put("Content-Type", "application/json"))
                        .put("b", Base64.getEncoder().encodeToString(msg.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception ignored) {
            }
        }
        Undelivered.Sent s = new Undelivered.Sent(w, System.currentTimeMillis(), tool, said, before);
        undelivered.sending(s);
        try {
            w.sendText(res.toString());
            s.ping = w.ping(); // its answer proves this one arrived
            if (ws != w) undelivered.dropped(w, w.lastPong());
        } catch (IOException e) {
            // the connection dropped: Claude gets an error, and the next answer says what ran
            undelivered.missed(s);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try (InputStream s = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = s.read(b)) > 0; ) {
                o.write(b, 0, n);
                if (o.size() > MAX_ANSWER) throw new IOException("answer too large for the relay");
            }
            return o.toByteArray();
        }
    }
}
