package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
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

    /** Linking this phone to a Thumbwire account (the relay's accounts.go). Called on the relay's thread. */
    public interface AccountListener {
        /** The page where the person signs in with Google and confirms. */
        void onLinkUrl(String url);

        /** The person confirmed on the web: ask them on the phone whether to link to this (masked) account. */
        void onLinkConfirm(String code, String account);

        /**
         * Linked: account is the masked email, and base and token are the account's connector link,
         * which this phone takes over (one phone per account; the newest wins). Unlinked: account is
         * null, base is the phone's own address, moved says that address now belongs to the account's
         * newer phone, and message says why, if the relay gave a reason.
         */
        void onAccount(String account, String base, String token, boolean moved, String message);

        /** At each connect: the account link if this phone is linked (token empty otherwise), and moved as above. */
        void onWelcome(String account, String base, String token, boolean moved);

        void onLinkError(String message);
    }

    /**
     * The plan the relay applies to this phone: "plus", "free" or "ended" (Free after paid Plus ran
     * out). Told in the welcome and again whenever it changes. A relay that doesn't say (Thumbwire 1's,
     * or a self-hosted one) never calls this. Called on the relay's thread.
     */
    public interface PlanListener {
        void onPlan(String plan);
    }

    public interface Listener {
        /** connected: the relay accepted the phone; base: its address, e.g. https://relay/p/<id>; error: why not. */
        void onState(boolean connected, String base, String error);
    }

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
    public volatile String lastError;
    public volatile String base;
    public volatile boolean connected;
    /** What the relay made of this phone's key at the last connect: verified, unverified or modified. */
    public volatile String trust;
    /** The account this phone is linked to (masked email), or "" if none. */
    public volatile String account = "";
    /** This phone's own address now belongs to its account's newer phone: it has no link of its own. */
    public volatile boolean moved;
    public volatile AccountListener accountListener;
    public volatile PlanListener planListener;
    /** The plan the relay last told this phone, or "" if it never did. */
    public volatile String plan = "";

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
        if (w != null) w.close();
        Thread t = thread;
        if (t != null) t.interrupt();
        pool.shutdownNow();
    }

    /** The network changed: drop the connection and reconnect now instead of waiting for a timeout. */
    public void reconnectNow() {
        retryNow = System.currentTimeMillis();
        WebSocket w = ws;
        if (w != null) w.close();
        Thread t = thread;
        if (t != null && ws == null) t.interrupt();
    }

    private void loop() {
        long backoff = 1000;
        while (!stopped) {
            long began = System.currentTimeMillis();
            String error;
            try {
                session();
                error = "the relay closed the connection" + (ws != null && !ws.closeReason.isEmpty() ? " (" + ws.closeReason + ")" : "");
            } catch (Refused e) {
                error = e.getMessage();
                backoff = Math.max(backoff, 60000); // blocked or full: don't hammer the relay
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            WebSocket w = ws;
            ws = null;
            if (w != null) w.close();
            if (stopped) break;
            connected = false;
            lastError = error;
            notifyState();
            if (System.currentTimeMillis() - began > 60000) backoff = 1000;
            long wait = backoff + (long) (Math.random() * 500);
            backoff = Math.min(backoff * 2, 60000);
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
        account = welcome.optString("account", "");
        moved = welcome.optBoolean("moved", false);
        connected = true;
        lastError = null;
        AccountListener al = accountListener;
        if (al != null) {
            try {
                al.onWelcome(account, base, welcome.optString("token", ""), moved);
            } catch (Exception ignored) {
            }
        }
        if (!welcome.optString("plan").isEmpty()) planMessage(welcome.optString("plan"));
        notifyState();
        // The relay pings every 25 seconds; three missed pings mean the connection is gone.
        w.setReadTimeout(80000);
        while (!stopped) {
            String text = w.readText();
            if (text == null) return;
            JSONObject m = new JSONObject(text);
            String t = m.optString("t");
            if (t.equals("req")) pool.execute(() -> answer(w, m));
            else if (t.equals("error")) throw new Refused(m.optString("msg", "the relay dropped this phone"));
            else if (t.startsWith("link") || t.equals("unlinked")) accountMessage(m);
            else if (t.equals("plan")) planMessage(m.optString("plan"));
        }
    }

    private void planMessage(String p) {
        if (!p.equals("plus") && !p.equals("free") && !p.equals("ended")) return; // a plan this app doesn't know
        plan = p;
        PlanListener l = planListener;
        if (l == null) return;
        try {
            l.onPlan(p);
        } catch (Exception ignored) {
        }
    }

    private void accountMessage(JSONObject m) {
        AccountListener l = accountListener;
        String t = m.optString("t");
        if (t.equals("linked") || t.equals("unlinked")) {
            account = t.equals("linked") ? m.optString("account", "") : "";
            moved = m.optBoolean("moved", false);
            if (!m.optString("base").isEmpty()) base = m.optString("base");
        }
        if (l == null) return;
        try {
            switch (t) {
                case "link_url": l.onLinkUrl(m.optString("url")); break;
                case "link_confirm": l.onLinkConfirm(m.optString("code"), m.optString("account")); break;
                case "linked": l.onAccount(account, base, m.optString("token", ""), false, null); break;
                case "unlinked": l.onAccount(null, base, "", moved, m.optString("msg", "")); break;
                case "link_error": l.onLinkError(m.optString("msg", "Something went wrong.")); break;
                default: break;
            }
        } catch (Exception ignored) {
        }
    }

    /** Ask the relay for a sign-in page for linking this phone (answered with onLinkUrl). */
    public void startLink() throws Exception { sendAccount(new JSONObject().put("t", "link_start")); }

    /**
     * The person's answer on the phone to onLinkConfirm. token is this phone's link secret: if the
     * account has no link yet, this phone's link becomes the account's.
     */
    public void answerLink(String code, boolean yes, String token) throws Exception {
        JSONObject m = new JSONObject().put("t", yes ? "link_ok" : "link_no").put("code", code);
        if (yes) m.put("token", token);
        sendAccount(m);
    }

    public void unlink() throws Exception { sendAccount(new JSONObject().put("t", "unlink")); }

    private void sendAccount(JSONObject m) throws IOException {
        WebSocket w = ws;
        if (w == null || !connected) throw new IOException("Thumbwire isn't connected to the relay right now. Try again in a moment.");
        w.sendText(m.toString());
    }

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
            res.put("s", status).put("h", rh).put("b", Base64.getEncoder().encodeToString(out));
        } catch (Exception e) {
            try {
                String msg = new JSONObject().put("error", "Thumbwire on the phone couldn't answer: " + e.getMessage()).toString();
                res.put("s", 502).put("h", new JSONObject().put("Content-Type", "application/json"))
                        .put("b", Base64.getEncoder().encodeToString(msg.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception ignored) {
            }
        }
        try {
            w.sendText(res.toString());
        } catch (IOException ignored) {
            // the connection dropped; the relay tells Claude to try again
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
