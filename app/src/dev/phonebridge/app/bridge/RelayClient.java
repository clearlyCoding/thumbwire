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

    /**
     * While Claude is using the phone (a call now or in the last IN_USE_MS), the phone asks the
     * relay for a sign of life every PING_MS and gives it DEAD_MS to answer: a dead link is noticed
     * in about 4 seconds instead of 35. Not all day long, because that would keep the mobile radio
     * awake and drain the battery.
     */
    static final int PING_MS = 1000, DEAD_MS = 3000, DEAD_MAX_MS = 10000, IN_USE_MS = 120000;
    /**
     * A silent link is only dropped while the relay can be reached anew: when the phone has no signal for
     * a few seconds, a new connection can't come up either, and the old one often just goes on, with
     * the action's answer still on its way. Without that sign it is dropped after this long.
     */
    static final int GIVE_UP_MS = 20000, PROBE_MS = 2500;
    int giveUpMs = GIVE_UP_MS;

    /** Whether the relay can be reached at all right now. */
    interface Reach { boolean now(); }

    Reach reach = this::reachable;

    private boolean reachable() {
        URI u = uri;
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : "ws".equals(u.getScheme()) ? 80 : 443), PROBE_MS);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** One look at whether the relay can be reached, on its own thread: finding its address can take long. */
    private final class Probe {
        final long began = System.nanoTime();
        volatile boolean done, ok;

        Probe() {
            Thread t = new Thread(() -> {
                ok = reach.now();
                done = true;
            }, "relay-probe");
            t.setDaemon(true);
            t.start();
        }
    }
    /** A big answer (a screenshot) on a slow link delays the sign of life behind it: allow for 25 bytes a millisecond (200 kbit/s). */
    static final int SLOW_BYTES_PER_MS = 25, SLOW_MAX_MS = 60000;
    /** So many connections in a row that lasted under 15 seconds still get quick tries. */
    static final int QUICK_BRIEF = 10;
    int pingMs = PING_MS, deadMs = DEAD_MS, slowMaxMs = SLOW_MAX_MS;
    /** Waits between tries: quick at first, and quick for a while after losing a link that was in use. */
    static final int FIRST_WAIT_MS = 250, QUICK_MAX_MS = 5000, MIDDLE_MAX_MS = 15000, MAX_WAIT_MS = 60000,
            QUICK_FOR_MS = 120000, MIDDLE_FOR_MS = 900000;

    /** On each request to Thumbwire's own server: which call of which connection it is (see Calls). */
    public static final String CALL_HEADER = "X-Thumbwire-Call";

    /** Told what became of each answer, so an action whose answer was lost isn't done twice (Journal). */
    public interface Calls {
        /** The relay has the answer to this call. */
        void answered(String call);

        /** The connection ended before the relay had it (the action may still be running), or the phone gave up on it. */
        void lost(String call);
    }

    public volatile Calls calls;

    /** Connecting Claude with a tap on Allow instead of a secret link, or null for only the link. Private link only. */
    public volatile SignIn signIn;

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
    /** System.nanoTime() of Claude's last request, or 0. */
    private volatile long usedAt;
    private volatile Thread thread;
    private volatile long retryNow;
    public volatile String lastError;
    public volatile String base;
    public volatile boolean connected;
    /** What the relay made of this phone's key at the last connect: verified, unverified or modified. */
    public volatile String trust;

    /** For a private link: the phone's own TLS key, or null for none (then everything works as before 2.1). */
    private final PhoneCert.Keys tlsKeys;
    /** This phone's own host name on the relay, or null when the relay has no private links. */
    public volatile String privateHost;
    /** Why there is no certificate for it yet, or null. */
    public volatile String privateError;
    private volatile javax.net.ssl.SSLContext tls;
    private volatile java.security.cert.X509Certificate leaf;
    private volatile long certAskedAt;
    /** Asked, not answered yet: if the connection drops first, ask again on the next one. */
    private volatile boolean certPending;
    static long certRetryMs = 6 * 3_600_000L;

    /** https://<this phone's own name>, once the phone can answer for it; else null. */
    public String privateBase() {
        String h = privateHost;
        return h == null || tls == null ? null : "https://" + h;
    }

    public RelayClient(String relay, Signer signer, int localPort, String appVersion, Listener listener) {
        this(relay, signer, null, localPort, appVersion, listener);
    }

    public RelayClient(String relay, Signer signer, PhoneCert.Keys tlsKeys, int localPort, String appVersion, Listener listener) {
        this.tlsKeys = tlsKeys;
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

    /**
     * How long to wait before try number n (0 = the first), when the link was lost goneMs ago. At
     * most 5 seconds for the first two minutes, because someone may be waiting; a minute when the
     * phone has been without the relay for a quarter of an hour.
     */
    static long waitMs(int n, long goneMs) {
        long w = (long) FIRST_WAIT_MS << Math.min(n, 10);
        return Math.min(w, goneMs < QUICK_FOR_MS ? QUICK_MAX_MS : goneMs < MIDDLE_FOR_MS ? MIDDLE_MAX_MS : MAX_WAIT_MS);
    }

    /** Since when the link counts as lost: now, unless it only ever comes back for seconds. brief: how many times in a row. */
    static long lostSince(long before, long now, int brief) { return brief <= QUICK_BRIEF ? now : before; }

    private void loop() {
        int tries = 0, brief = 0;
        long lostAt = System.nanoTime();
        while (!stopped) {
            long began = System.currentTimeMillis(), beganNano = System.nanoTime();
            String error;
            boolean refused = false;
            connected = false;
            try {
                session(ms(beganNano - lostAt) < QUICK_FOR_MS ? 8000 : 20000);
                error = "the relay closed the connection" + (ws != null && !ws.closeReason.isEmpty() ? " (" + ws.closeReason + ")" : "");
            } catch (Refused e) {
                error = e.getMessage();
                refused = true; // blocked or full: don't hammer the relay
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            boolean was = connected;
            WebSocket w = ws;
            ws = null;
            if (w != null) w.close();
            if (stopped) break;
            connected = false;
            lastError = error;
            notifyState();
            long now = System.nanoTime();
            if (was) {
                boolean lasted = ms(now - beganNano) > 15000;
                // A link that comes and goes within seconds (two phones with one key, a relay that
                // takes the connection and drops it) isn't tried ever faster, nor every 5 seconds for ever.
                if (lasted) tries = 0;
                brief = lasted ? 0 : brief + 1;
                lostAt = lostSince(lostAt, now, brief);
            }
            long wait = refused ? MAX_WAIT_MS : waitMs(tries, ms(now - lostAt));
            if (error.contains(" 429")) wait = Math.max(wait, 20000); // too many tries from this network
            tries++;
            wait += (long) (Math.random() * Math.min(500, wait / 2));
            long until = System.currentTimeMillis() + wait;
            while (!stopped && System.currentTimeMillis() < until && retryNow < began) {
                try {
                    Thread.sleep(Math.min(500, Math.max(1, until - System.currentTimeMillis())));
                } catch (InterruptedException ignored) {
                }
            }
            if (retryNow >= began) tries = 0; // another network: start again
        }
    }

    static long ms(long nanos) { return nanos / 1000000; }

    static final class Refused extends IOException {
        Refused(String m) { super(m); }
    }

    private interface Sending { void send() throws IOException; }

    /** One connection: which calls came over it, and whether the relay has their answers. */
    private final class Link implements WebSocket.PongListener {
        final WebSocket w;
        final String id = Long.toHexString(new java.security.SecureRandom().nextLong());
        /** Calls without a confirmed answer: the number of the ping sent after the answer, or 0 while there is none. */
        private final java.util.LinkedHashMap<String, Long> open = new java.util.LinkedHashMap<>();
        /** Pings not answered yet: number and when it went out. */
        private final java.util.ArrayDeque<long[]> asked = new java.util.ArrayDeque<>();
        private long seq;
        private boolean ended;
        /** The relay answers pings at all, and how long it takes (smoothed). */
        private boolean answers;
        private long roundTrip;
        /** Until when a big answer may still be on its way out. */
        private long slackUntil;
        volatile String dead;

        Link(WebSocket w) { this.w = w; }

        String call(long rid) { return id + "." + rid; }

        /** claude: the call is surely Claude's, so the phone counts as in use. False once the connection is over. */
        boolean begin(String call, boolean claude) {
            if (claude) usedAt = System.nanoTime();
            synchronized (this) {
                if (!ended) open.put(call, 0L);
                notifyAll(); // watch() rests while nobody uses the phone
                return !ended;
            }
        }

        /** Sends an answer (out, of about so many bytes), then a ping: its pong says that the relay has the answer. */
        void send(String call, Sending out, long bytes, boolean failed, boolean claude) throws IOException {
            try {
                long[] n;
                synchronized (this) {
                    long now = System.nanoTime();
                    slackUntil = Math.min(Math.max(slackUntil, now) + bytes / SLOW_BYTES_PER_MS * 1000000L, now + slowMaxMs * 1000000L);
                }
                out.send();
                synchronized (this) {
                    if (claude) usedAt = System.nanoTime();
                    if (failed) {
                        // The phone gave up waiting for its own server, so what the action did is still unknown.
                        boolean mine = open.remove(call) != null;
                        if (mine) tell(call, false);
                        return;
                    }
                    if (!open.containsKey(call)) return;
                    n = next();
                    open.put(call, n[0]);
                }
                ping(n);
            } catch (IOException e) {
                // The connection dropped, or only Claude's own one inside it: either way Claude has no answer.
                boolean mine;
                synchronized (this) { mine = open.remove(call) != null; }
                if (mine) tell(call, false);
                throw e;
            }
        }

        /** The next ping: its number and when it was sent. */
        private synchronized long[] next() {
            long[] n = {++seq, System.nanoTime()};
            asked.addLast(n);
            return n;
        }

        private void ping(long[] n) throws IOException {
            w.ping(Long.toString(n[0]).getBytes(StandardCharsets.US_ASCII));
            synchronized (this) {
                n[1] = System.nanoTime(); // it may have waited behind a big answer
            }
        }

        @Override
        public void onPong(byte[] payload) {
            long n;
            try {
                n = Long.parseLong(new String(payload, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                return;
            }
            java.util.List<String> has = new java.util.ArrayList<>();
            synchronized (this) {
                long now = System.nanoTime();
                answers = true;
                for (long[] a; (a = asked.peekFirst()) != null && a[0] <= n; asked.removeFirst())
                    if (a[0] == n) {
                        // The answers after a few seconds without signal say nothing about how slow the link is.
                        long took = Math.min(now - a[1], 1500 * 1000000L);
                        roundTrip = roundTrip == 0 ? took : (roundTrip * 3 + took) / 4;
                    }
                for (Iterator<java.util.Map.Entry<String, Long>> it = open.entrySet().iterator(); it.hasNext(); ) {
                    java.util.Map.Entry<String, Long> e = it.next();
                    if (e.getValue() == 0 || e.getValue() > n) continue;
                    has.add(e.getKey());
                    it.remove();
                }
            }
            for (String c : has) tell(c, true);
        }

        /** Runs beside the connection: pings while Claude uses the phone, and drops a link that doesn't answer. */
        void watch() {
            long last = System.nanoTime(), stuckFrom = 0;
            try {
                ping(next()); // once per connection: shows that this relay answers, before the first call needs it
            } catch (IOException e) {
                return;
            }
            while (!stopped && !ended()) {
                boolean rested = false;
                try {
                    synchronized (this) {
                        while (!ended && asked.isEmpty() && !inUse()) {
                            rested = true;
                            wait(); // until the next request: no timer runs while nobody uses the phone
                        }
                    }
                    if (rested) last = System.nanoTime();
                    Thread.sleep(Math.max(50, pingMs / 4));
                } catch (InterruptedException e) {
                    return;
                }
                long now = System.nanoTime();
                boolean stalled = ms(now - last) > Math.max(1000, pingMs);
                last = now;
                long[] n = null;
                synchronized (this) {
                    // Android held the app up, not the link: give the answers that are waiting their time.
                    if (stalled) for (long[] a : asked) a[1] = now;
                    long[] first = asked.peekFirst(), newest = asked.peekLast();
                    // An answer still going out: nothing can be asked behind it, so it counts itself.
                    long writing = w.writingSince();
                    if (writing != 0 && stalled) stuckFrom = now;
                    long began = first != null ? first[1] : writing != 0 ? Math.max(writing, stuckFrom) : 0;
                    if (began != 0 && answers) {
                        long limit = Math.min(Math.max(deadMs, 4 * ms(roundTrip)), Math.max(deadMs, DEAD_MAX_MS));
                        long since = Math.max(Math.max(began, w.heardAt), Math.min(slackUntil, now));
                        long silent = ms(now - since);
                        if (silent >= limit && (silent >= giveUpMs || elsewhere(now, since))) {
                            dead = "the relay didn't answer for " + Math.max(1, silent / 1000) + " seconds while Claude was using the phone, so the connection was dead";
                            break;
                        }
                    }
                    if (writing == 0 && inUse() && asked.size() < 50 && (newest == null || ms(now - newest[1]) >= pingMs)) n = next();
                }
                if (n != null) {
                    try {
                        // Never waits behind an answer: this thread is the one that notices a dead link.
                        if (!w.pingIfFree(Long.toString(n[0]).getBytes(StandardCharsets.US_ASCII))) {
                            synchronized (this) { asked.remove(n); }
                        }
                    } catch (IOException e) {
                        return;
                    }
                }
            }
            if (dead != null) w.abort();
        }

        private Probe probe;

        /** Whether the relay answers a new connection while this one stays silent. Asks at most once a second. */
        private boolean elsewhere(long now, long since) {
            Probe p = probe;
            if (p != null && p.began - since > 0) {
                if (!p.done) return false;
                if (p.ok) return true;
                if (ms(now - p.began) < 1000) return false;
            }
            probe = new Probe();
            return false;
        }

        /** Claude used the phone lately, or an action is still running. */
        private boolean inUse() { return usedAt != 0 && ms(System.nanoTime() - usedAt) < IN_USE_MS || open.containsValue(0L); }

        synchronized boolean ended() { return ended; }

        /** The connection is over: whatever the relay hasn't confirmed counts as lost. */
        void end() {
            java.util.List<String> gone;
            synchronized (this) {
                ended = true;
                notifyAll();
                gone = new java.util.ArrayList<>(open.keySet());
                open.clear();
            }
            for (String c : gone) tell(c, false);
        }

        private void tell(String call, boolean answered) {
            Calls c = calls;
            if (c == null) return;
            try {
                if (answered) c.answered(call);
                else c.lost(call);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void session(int timeoutMs) throws Exception {
        WebSocket w = WebSocket.connect(uri, SUBPROTOCOL, "Thumbwire/" + appVersion, timeoutMs, MAX_MESSAGE);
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
        if (tlsKeys != null) hello.put("tun", 1);
        w.sendText(hello.toString());
        JSONObject welcome = new JSONObject(need(w.readText()));
        if ("error".equals(welcome.optString("t"))) throw new Refused(welcome.optString("msg", "the relay refused this phone"));
        if (!"welcome".equals(welcome.optString("t"))) throw new IOException("unexpected answer from the relay");
        base = welcome.getString("base");
        trust = welcome.optString("trust", "");
        usePrivateHost(welcome.optString("host", ""));
        connected = true;
        lastError = null;
        notifyState();
        w.setReadTimeout(quietMs);
        Link link = new Link(w);
        w.onPong = link;
        Thread watch = new Thread(link::watch, "relay-watch");
        watch.setDaemon(true);
        watch.start();
        java.util.concurrent.atomic.AtomicLong calls = new java.util.concurrent.atomic.AtomicLong();
        PrivateLink priv = new PrivateLink(w, () -> tls, (method, path, query, headers, body, out) -> {
            // Named by this phone: the relay can't see these calls. It is noted before anything runs, and
            // nothing runs once the connection is over: Claude's next try could overtake it.
            String call = link.id + ".p" + calls.incrementAndGet();
            if (!link.begin(call, false)) throw new IOException("the connection to the relay is over");
            PrivateLink.Reply[] r = {null};
            SignIn si = signIn;
            SignIn.Request q = SignIn.mine(path) ? new SignIn.Request(method, path, query, headers, body) : null;
            String to = q == null ? path : si == null ? null : si.admit(q);
            if (to == null) {
                r[0] = si == null ? new PrivateLink.Reply(404, java.util.Collections.emptyMap(), new byte[0]) : si.handle(q, privateHost);
                link.send(call, () -> out.send(r[0]), r[0].body.length, false, false);
                return;
            }
            for (String k : PrivateLink.SIGN_IN_HEADERS) headers.remove(k); // the key stays here
            boolean failed = local(call, method, to, headers, body, r);
            // Host names are public, so strangers knock: only an accepted secret link counts as Claude using the phone.
            boolean claude = r[0].status != 404 && !path.equals("/healthz");
            link.send(call, () -> out.send(r[0]), r[0].body.length, failed, claude);
        });
        if (privateHost != null) {
            Thread t = new Thread(() -> keepCertificate(w), "relay-cert");
            t.setDaemon(true);
            t.start();
        }
        try {
            read(w, link, priv);
        } catch (IOException e) {
            if (link.dead != null) throw new IOException(link.dead);
            throw e;
        } finally {
            priv.shutdown();
            link.end(); // before the next connection, so nothing that comes over it can overtake this
        }
    }

    private void read(WebSocket w, Link link, PrivateLink priv) throws Exception {
        while (!stopped) {
            Object text;
            try {
                text = w.readMessage();
            } catch (SocketTimeoutException e) {
                throw new IOException("nothing heard from the relay for " + quietMs / 1000 + " seconds, so the connection was dead");
            }
            if (text == null) return;
            if (text instanceof byte[]) {
                priv.frame((byte[]) text);
                continue;
            }
            JSONObject m = new JSONObject((String) text);
            String t = m.optString("t");
            if (t.equals("req")) {
                String call = link.call(m.optLong("rid"));
                link.begin(call, true);
                pool.execute(() -> answer(link, call, m));
            }
            else if (t.equals("cert")) certificate(m);
            else if (t.equals("error")) throw new Refused(m.optString("msg", "the relay dropped this phone"));
        }
    }

    // ------------------------------------------------------------------ the private link's certificate

    private static final java.util.regex.Pattern HOST = java.util.regex.Pattern.compile("[a-z2-7]{16}(\\.[a-z0-9-]{1,63}){2,6}");

    private void usePrivateHost(String host) {
        if (tlsKeys == null || !HOST.matcher(host).matches()) {
            privateHost = null;
            return;
        }
        if (!host.equals(privateHost)) tls = null;
        privateHost = host;
        if (certPending) certAskedAt = 0;
        if (tls != null) return;
        try {
            byte[][] saved = tlsKeys.savedChain();
            if (saved != null) useChain(saved);
        } catch (Exception e) {
            privateError = "the saved certificate can't be used: " + e.getMessage();
        }
    }

    private void useChain(byte[][] chain) throws Exception {
        java.security.cert.X509Certificate[] c = PhoneCert.check(chain, privateHost, tlsKeys);
        tls = PhoneCert.context(c, tlsKeys.privateKey());
        leaf = c[0];
        privateError = null;
    }

    /** Asks for a certificate when there is none or it is getting old, for as long as this connection lasts. */
    private void keepCertificate(WebSocket w) {
        while (!stopped && ws == w && !w.isClosed()) {
            long now = System.currentTimeMillis();
            java.security.cert.X509Certificate c = leaf;
            if (c != null && now > c.getNotAfter().getTime()) tls = null;
            if ((tls == null || PhoneCert.due(c, now)) && now - certAskedAt > certRetryMs) {
                certAskedAt = now;
                certPending = true;
                try {
                    w.sendText(new JSONObject().put("t", "csr").put("b",
                            Base64.getEncoder().encodeToString(PhoneCert.request(privateHost, tlsKeys))).toString());
                } catch (Exception e) {
                    privateError = "couldn't ask for a certificate: " + e.getMessage();
                    certAskedAt = 0;
                    notifyState();
                }
            }
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void certificate(JSONObject m) {
        certPending = false;
        try {
            org.json.JSONArray a = m.optJSONArray("chain");
            if (a == null || a.length() == 0) throw new IOException(m.optString("msg", "no certificate"));
            byte[][] chain = new byte[a.length()][];
            for (int i = 0; i < chain.length; i++) chain[i] = Base64.getDecoder().decode(a.getString(i));
            useChain(chain);
            tlsKeys.saveChain(chain);
        } catch (Exception e) {
            privateError = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        notifyState();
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

    /** One request through the older kind of link, which the relay can read. */
    private void answer(Link link, String call, JSONObject m) {
        java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
        JSONObject h = m.optJSONObject("h");
        if (h != null) for (Iterator<String> it = h.keys(); it.hasNext(); ) {
            String k = it.next();
            headers.put(k, h.optString(k));
        }
        PrivateLink.Reply[] r = {null};
        boolean failed;
        byte[] body = null;
        try {
            body = Base64.getDecoder().decode(m.optString("b", ""));
        } catch (IllegalArgumentException ignored) {
        }
        failed = local(call, m.optString("m", "POST"), m.optString("p", "/"), headers, body, r);
        try {
            String text = new JSONObject().put("t", "res").put("rid", m.optLong("rid")).put("s", r[0].status).put("h", new JSONObject(r[0].headers))
                    .put("b", Base64.getEncoder().encodeToString(r[0].body)).toString();
            link.send(call, () -> link.w.sendText(text), text.length(), failed, true);
        } catch (IOException | org.json.JSONException ignored) {
            // The connection dropped: the relay tells Claude to look first.
        }
    }

    /**
     * One request from Claude: to Thumbwire's MCP server on this phone. Puts its answer in out. True when
     * the phone gave up on its own server, so that nobody knows what the action did.
     */
    private boolean local(String call, String method, String path, java.util.Map<String, String> headers, byte[] body, PrivateLink.Reply[] out) {
        HttpURLConnection c = null;
        try {
            if (body == null || !path.startsWith("/") || path.contains("..")) throw new IOException("bad request");
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + localPort + path).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(5000);
            c.setReadTimeout(140000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            for (java.util.Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            c.setRequestProperty(CALL_HEADER, call); // after the others, so nobody else can set it
            // One connection per request. Android keeps them for later, but starts afresh at every change of
            // network, and each time one stayed behind, open and unused, until the server gave up on it.
            c.setRequestProperty("Connection", "close");
            if (body.length > 0) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body);
                }
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] got = readAll(in);
            java.util.Map<String, String> rh = new java.util.LinkedHashMap<>();
            for (String k : ANSWER_HEADERS) {
                String v = c.getHeaderField(k);
                if (v != null) rh.put(k, v);
            }
            out[0] = new PrivateLink.Reply(status, rh, got);
            return false;
        } catch (Exception e) {
            String msg = "{\"error\":" + JSONObject.quote("Thumbwire on the phone couldn't answer: " + e.getMessage()) + "}";
            out[0] = new PrivateLink.Reply(502, java.util.Collections.singletonMap("Content-Type", "application/json"), msg.getBytes(StandardCharsets.UTF_8));
            return true;
        } finally {
            if (c != null) c.disconnect();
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
