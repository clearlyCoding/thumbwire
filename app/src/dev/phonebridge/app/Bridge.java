package dev.phonebridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.phonebridge.app.bridge.Assistant;
import dev.phonebridge.app.bridge.Audit;
import dev.phonebridge.app.a11y.InAppA11y;
import dev.phonebridge.app.bridge.A11yRouter;
import dev.phonebridge.app.bridge.Companion;
import dev.phonebridge.app.bridge.Device;
import dev.phonebridge.app.bridge.LinkLog;
import dev.phonebridge.app.bridge.LinkChoice;
import dev.phonebridge.app.bridge.McpServer;
import dev.phonebridge.app.bridge.Flavor;
import dev.phonebridge.app.bridge.Notifs;
import dev.phonebridge.app.bridge.RelayClient;
import dev.phonebridge.app.bridge.SignIn;
import dev.phonebridge.app.bridge.Tools;

/**
 * Everything Thumbwire runs, in one place: accessibility, tools, MCP server, and the link Claude
 * reaches it through (the Thumbwire relay). Thumbwire never uses adb.
 */
public final class Bridge {
    public static final String TAG = "Thumbwire";
    private static Bridge instance;

    public final Context ctx;
    public final SharedPreferences prefs;
    /** The 1.0 helper app, if the phone still has it. */
    public final Companion companion;
    /** Accessibility as the tools use it: Thumbwire's own service first, the 1.0 helper second. */
    public final A11yRouter a11y;
    public final Device dev;
    public final Notifs notifs;
    public final Audit audit;
    public final Tools tools;
    /** Thumbwire Lite, the Google Play build: no accessibility, Lite tools only. */
    public final boolean lite;
    private McpServer server;
    private RelayClient relay;
    private android.net.ConnectivityManager.NetworkCallback netCallback;
    private AtomicBoolean stop;
    public volatile String setupStep = "";
    public volatile String setupError = "";
    private Runnable onChange;

    public static synchronized Bridge get(Context c) throws Exception {
        if (instance == null) instance = new Bridge(c.getApplicationContext());
        return instance;
    }

    public static synchronized Bridge peek() { return instance; }

    private Bridge(Context ctx) throws Exception {
        this.ctx = ctx;
        this.prefs = ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        this.lite = Flavor.isLite(ctx);
        this.linkLog = new LinkLog(new java.io.File(ctx.getFilesDir(), "link.log"));
        linkLog.add("Thumbwire started");
        if (!prefs.contains("token")) prefs.edit().putString("token", randomHex(24)).putString("ctoken", randomHex(24)).apply();
        if (!prefs.contains("ptoken")) prefs.edit().putString("ptoken", randomHex(24)).apply();
        forgetWirelessDebugging();
        forgetCloudflare();
        this.companion = new Companion(companionPort(), prefs.getString("ctoken", ""));
        this.a11y = new A11yRouter(new InAppA11y(), companion);
        this.dev = new Device(ctx, a11y);
        this.notifs = new Notifs(dev);
        this.audit = new Audit(ctx.getFilesDir());
        this.signIn = new SignIn(new SignIn.Store() {
            @Override
            public String load() { return prefs.getString("sign_in", ""); }

            @Override
            public void save(String s) { prefs.edit().putString("sign_in", s).apply(); }
        }, () -> prefs.getString("ptoken", ""), ctx.getPackageName());
        this.tools = new Tools(ctx, dev, notifs, audit);
        InAppA11y.setNotificationHook(this::notificationsChanged);
        Assistant.choose(Assistant.byId(prefs.getString("assistant", "")));
        McpServer.onToolsListed = () -> {
            String users = prefs.getString("old_link_users", ""), now = LinkChoice.withUser(users, Assistant.asking());
            if (!now.equals(users)) prefs.edit().putString("old_link_users", now).apply();
            connected();
        };
        McpServer.onPrivateToolsListed = () -> {
            boolean first = !prefs.getBoolean("private_used", false);
            if (first) {
                // Claude (or ChatGPT) has the private link: the older one, which the relay can read, stops working.
                // It is a new connector in Claude, so its tools have to be set to Always allow again.
                Assistant who = Assistant.asking();
                String left = LinkChoice.leftBehind(claudeConnected(), prefs.getString("old_link_users", ""), who);
                boolean moved = claudeConnected() && (who == null || left.isEmpty()
                        || (" " + prefs.getString("old_link_users", "") + " ").contains(" " + who.id + " "));
                if (who != null) choose(who);
                prefs.edit().putBoolean("private_used", true).putBoolean("private_switched", moved).putString("left_behind", left)
                        .remove("old_link_users").putLong("claude_seen", System.currentTimeMillis())
                        .putBoolean("allow_all_pending", true).putBoolean("link_changed", false).apply();
                McpServer sv = server;
                if (sv != null) sv.refuseOldLink();
                changed();
            } else {
                Assistant who = Assistant.asking();
                if (who != null && who == leftBehind()) {
                    prefs.edit().remove("left_behind").apply();
                    changed();
                }
                connected();
            }
        };
    }

    /** An assistant listed the tools: the first time through this link, setup goes on. */
    private void connected() {
        if (prefs.getLong("claude_seen", 0) > 0) return;
        // The one that connects is the one they use, whatever was picked on the screen.
        if (Assistant.asking() != null) choose(Assistant.asking());
        // Newly connected: until its tools are set to Always allow, Claude asks before every action.
        prefs.edit().putLong("claude_seen", System.currentTimeMillis()).putBoolean("allow_all_pending", true)
                .putBoolean("link_changed", false).apply();
        changed();
    }

    /** The assistant whose older link stopped when the other one moved to the private link, or null. */
    public Assistant leftBehind() {
        String id = prefs.getString("left_behind", "");
        return id.isEmpty() ? null : Assistant.byId(id);
    }

    /** They don't want it connected any more. */
    public void leftBehindDone() {
        prefs.edit().remove("left_behind").apply();
        changed();
    }

    /** The assistant the user picked, Claude unless they chose ChatGPT: whose name and steps the app shows. */
    public Assistant assistant() { return Assistant.chosen(); }

    public void choose(Assistant a) {
        prefs.edit().putString("assistant", a.id).apply();
        Assistant.choose(a);
        changed();
    }

    /**
     * Claude (or ChatGPT) has connected through the current link (it listed Thumbwire's tools). A new link
     * means connecting again. A phone updated from a version without this check counts as
     * connected if Claude has used it before.
     */
    public boolean claudeConnected() {
        long seen = prefs.getLong("claude_seen", -1);
        if (seen == -1) {
            seen = audit.tail(1).isEmpty() ? 0 : System.currentTimeMillis();
            prefs.edit().putLong("claude_seen", seen).apply();
        }
        return seen > 0;
    }

    /** What the relay made of this phone's key: verified, unverified, modified, or "" before it connected. */
    public String trust() {
        RelayClient r = relay;
        return r == null || r.trust == null ? "" : r.trust;
    }

    /** Thumbwire 2's new phone key changed this phone's link; cleared once Claude connects with the new one. */
    public boolean linkChanged() { return prefs.getBoolean("link_changed", false); }

    public void markClaudeConnected(boolean yes) {
        android.content.SharedPreferences.Editor e = prefs.edit().putLong("claude_seen", yes ? System.currentTimeMillis() : 0).putBoolean("allow_all_pending", yes);
        if (yes) e.putBoolean("link_changed", false);
        e.apply();
        changed();
    }

    /**
     * Claude connected during setup and the user hasn't yet confirmed setting Thumbwire's tools to Always allow
     * (the last part of setup step 4). Phones that were connected before this step existed never see it.
     */
    public boolean allowAllPending() {
        return prefs.getBoolean("allow_all_pending", false);
    }

    public void allowAllDone() {
        prefs.edit().putBoolean("allow_all_pending", false).putBoolean("private_switched", false).apply();
        changed();
    }

    /**
     * Thumbwire 1.0 (and early 1.1 betas) paired with Wireless debugging. Thumbwire no longer uses
     * it: delete the key that pairing authorized and the pairing state, once.
     */
    private void forgetWirelessDebugging() {
        SharedPreferences old = ctx.getSharedPreferences("adb", Context.MODE_PRIVATE);
        java.io.File key = new java.io.File(ctx.getFilesDir(), "adbkey.pk8");
        boolean had = old.getBoolean("paired", false) || key.exists();
        if (!had && old.getAll().isEmpty()) return;
        key.delete();
        new java.io.File(ctx.getFilesDir(), "adbkey.pk8.tmp").delete();
        old.edit().clear().commit();
        ctx.deleteSharedPreferences("adb");
        Log.i(TAG, "forgot 1.0's Wireless debugging pairing");
    }

    /**
     * Earlier versions could reach Claude through a Cloudflare tunnel. Thumbwire now always uses
     * the relay: forget the tunnel's settings once. The phone's link changes, so Thumbwire shows the
     * Connect Claude step with the new link.
     */
    private void forgetCloudflare() {
        String link = prefs.getString("link", null);
        boolean wasTunnel = prefs.contains("cf_token") || "cloudflare".equals(link) || (link == null && prefs.contains("announced_url"));
        if (!wasTunnel && link == null && !prefs.contains("cf_url")) return;
        SharedPreferences.Editor e = prefs.edit().remove("cf_token").remove("cf_url").remove("link").remove("announced_url");
        if (wasTunnel) e.putLong("claude_seen", 0); // the link is now the relay's: Claude has to be given it
        e.apply();
        new java.io.File(ctx.getFilesDir(), "tunnel.log").delete();
        Log.i(TAG, "moved from the Cloudflare tunnel to the relay");
    }

    private final java.util.concurrent.ScheduledExecutorService bg = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "notif-poll");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean pollQueued = new AtomicBoolean();

    /**
     * A notification was posted or removed: refresh the history a moment later (coalesced), so
     * short-lived notifications are recorded.
     */
    void notificationsChanged() {
        if (!pollQueued.compareAndSet(false, true)) return;
        bg.schedule(() -> {
            pollQueued.set(false);
            try {
                notifs.poll();
            } catch (Exception e) {
                Log.d(TAG, "notification poll: " + e);
            }
        }, 2000, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    public void setOnChange(Runnable r) { onChange = r; }

    void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    public String token() { return prefs.getString("token", ""); }
    /** Lite has ports of its own, so Lite and the full app can run on one phone without taking each other's. */
    public int port() { return prefs.getInt("port", lite ? 8775 : 8765); }
    public int companionPort() { return prefs.getInt("cport", lite ? 8776 : 8766); }

    public void rotateToken() {
        signIn.forget();
        SharedPreferences.Editor e = prefs.edit().putString("token", randomHex(24)).putString("ptoken", randomHex(24)).putLong("claude_seen", 0)
                .remove("old_link_users").remove("left_behind");
        // The way out when the private link can't work any more (another relay, no certificate): only
        // by this button, never by itself, because the relay can read the older link.
        RelayClient r = relay;
        if (r != null && r.connected && r.privateBase() == null) e.putBoolean("private_used", false);
        e.apply();
        if (isRunning()) {
            stopAll();
            startAll();
        }
    }

    /** The link with nothing secret in it, for "Add to Claude" with a tap on Allow; null while the private link isn't ready. */
    public String signInUrl() {
        RelayClient r = relay;
        return r == null || !r.connected ? null : SignIn.link(r.privateBase());
    }

    /** Claude used the phone in the last few seconds, so a tap on Allow could be Claude's own. */
    public boolean claudeIsActive() {
        McpServer m = server;
        return m != null && System.currentTimeMillis() - m.lastRequest < 10_000;
    }

    /** The person's answer on the Allow screen: the address to open in the browser, or null when the question is gone. */
    public String answerSignIn(String id, boolean allow) {
        RelayClient r = relay;
        return r == null ? null : signIn.answer(id, allow, r.privateHost);
    }

    public String connectorUrl() {
        RelayClient r = relay;
        if (r == null) return null;
        String base = r.base != null ? r.base : prefs.getString("relay_base", null);
        String priv = r.privateBase();
        // While reconnecting, the link known from last time.
        if (priv == null && !r.connected) priv = prefs.getString("private_base", null);
        return LinkChoice.link(priv, prefs.getString("ptoken", ""), r.privateHost != null && r.privateError == null,
                privateUsed(), base, token(), prefs.getLong("claude_seen", 0) > 0, System.currentTimeMillis() - upSince);
    }

    /** Claude uses the private link, which the relay can't read; the older one is refused. */
    public boolean privateUsed() { return prefs.getBoolean("private_used", false); }

    /** Claude came to the private link from the older one, so its list still has the connector that no longer works. */
    public boolean privateSwitched() { return prefs.getBoolean("private_switched", false); }

    /** The private link is ready, but Claude still uses the older one. */
    public boolean privateOffer() {
        RelayClient r = relay;
        return r != null && r.privateBase() != null && !privateUsed() && claudeConnected();
    }

    /** When the phone last connected to the relay. */
    private volatile long upSince = System.currentTimeMillis();

    /** Claude can reach the phone right now: the relay accepted it. */
    public boolean linkUp() {
        RelayClient r = relay;
        return r != null && r.connected && !privateMissing(r);
    }

    /** Claude has only the private link, and the phone can't answer it now. */
    private boolean privateMissing(RelayClient r) { return privateUsed() && r.privateBase() == null; }

    // ------------------------------------------------------------------ how Claude reaches the phone

    /** The relay this phone uses: the app's own (assets/relay.json), unless a test set another (TestControlReceiver). */
    public String relayHost() {
        String h = prefs.getString("relay_host", null);
        return h != null ? h : defaultRelay();
    }

    String defaultRelay() {
        try {
            return new JSONObject(new String(asset("relay.json"), java.nio.charset.StandardCharsets.UTF_8)).optString("default_host", "").trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** This copy of Thumbwire has a relay to connect through (builds without one in relay.json have none). */
    public boolean usingRelay() { return !relayHost().isEmpty(); }

    /** Test hook (TestControlReceiver): use another relay; null or empty goes back to the app's own. */
    public void setRelay(String host) {
        String h = host == null || host.trim().isEmpty() ? null : host.trim();
        boolean same = h == null ? !prefs.contains("relay_host") : h.equals(prefs.getString("relay_host", null));
        SharedPreferences.Editor e = prefs.edit();
        if (h == null) e.remove("relay_host");
        else e.putString("relay_host", h);
        if (!same) e.putLong("claude_seen", 0).remove("relay_base").remove("private_base").remove("private_used").remove("old_link_users").remove("left_behind"); // the link changes: Claude has to be given the new one
        e.apply();
        // Only the link restarts: Thumbwire's own server keeps answering requests in progress.
        if (isRunning()) new Thread(() -> {
            synchronized (Bridge.this) {
                if (server == null) return;
                stopLink();
                startLink();
            }
            changed();
        }, "relink").start();
    }

    byte[] asset(String name) throws IOException {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    public String localUrl() { return "http://127.0.0.1:" + port() + "/" + token() + "/mcp"; }
    /** Why Claude can't reach the phone right now, or null. */
    public String linkError() {
        RelayClient r = relay;
        if (r != null && r.connected && privateMissing(r))
            return "Your private link isn't ready" + (r.privateError == null ? " yet." : ": " + r.privateError);
        if (r != null) return r.connected ? null : r.lastError;
        return isRunning() ? linkStartError : null;
    }

    /** A support report for "Copy logs": state, link (secret removed), requests, recent actions, app log. */
    public String diagnostics() {
        StringBuilder sb = new StringBuilder();
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            sb.append("Thumbwire ").append(pi.versionName).append(" (").append(pi.getLongVersionCode()).append(")\n");
        } catch (Exception e) {
            sb.append("Thumbwire\n");
        }
        sb.append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append(", Android ")
                .append(android.os.Build.VERSION.RELEASE).append(" (SDK ").append(android.os.Build.VERSION.SDK_INT).append(")\n");
        sb.append("Time: ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(new java.util.Date())).append("\n");
        sb.append("Setup done: ").append(setupDone()).append(", running: ").append(isRunning())
                .append(", step: '").append(setupStep).append("', error: '").append(setupError).append("'\n");
        sb.append("Accessibility: ").append(a11y.usingInApp() ? "on" : a11y.available() ? "1.0 helper" : "OFF").append(", notification access: ")
                .append(InAppA11y.listenerConnected() ? "on" : "off").append("\n");
        sb.append("Link: ").append(connectorUrl()).append(" (").append(usingRelay() ? "relay " + relayHost() : "no relay in this build")
                .append(linkUp() ? ", up" : ", down").append(")\n");
        sb.append("Link error: ").append(linkError()).append("\n");
        RelayClient rc = relay;
        if (rc != null) sb.append("Private link: ").append(rc.privateHost == null ? "not offered by this relay" : rc.privateBase() != null ? "ready" : "not ready")
                .append(privateUsed() ? ", in use" : ", not in use yet").append(rc.privateError == null ? "" : ", " + rc.privateError).append("\n");
        McpServer sv = server;
        sb.append("\n--- Connection to the relay (newest last) ---\n").append(linkLog.text());
        sb.append("\n--- Requests to this phone (newest last) ---\n").append(sv != null ? sv.requestLogText() : "(server not running)\n");
        sb.append("\n--- Recent actions ---\n");
        for (String l : audit.tail(15)) sb.append(l).append('\n');
        sb.append("\n--- App log ---\n");
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-t", "400", "--pid", String.valueOf(android.os.Process.myPid())});
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            java.util.ArrayDeque<String> keep = new java.util.ArrayDeque<>();
            String l;
            while ((l = r.readLine()) != null) {
                if (l.contains("TrafficStats")) continue;
                keep.addLast(l);
                while (keep.size() > 150) keep.removeFirst();
            }
            p.destroy();
            for (String x : keep) sb.append(x).append('\n');
        } catch (Exception e) {
            sb.append("(could not read: ").append(e).append(")\n");
        }
        String out = sb.toString();
        String tok = token();
        if (!tok.isEmpty()) out = out.replace(tok, "<secret>");
        String ptok = prefs.getString("ptoken", "");
        if (!ptok.isEmpty()) out = out.replace(ptok, "<secret>");
        return out;
    }

    public synchronized boolean isRunning() { return server != null; }
    public McpServer server() { return server; }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void startAll() {
        if (server != null) return;
        tools.stopWork(false);
        stop = new AtomicBoolean(false);
        try {
            McpServer.version = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        server = new McpServer(port(), token(), prefs.getString("ptoken", ""), !privateUsed(), tools);
        server.start();
        startLink();
        AtomicBoolean s = stop;
        Thread watch = new Thread(() -> {
            while (!s.get()) {
                try {
                    if (a11y.notificationsAvailable()) notifs.poll();
                } catch (Exception e) {
                    Log.d(TAG, "watch: " + e);
                }
                for (int i = 0; i < 60 && !s.get(); i++) sleep(500);
            }
        }, "notif-watch");
        watch.setDaemon(true);
        watch.start();
        changed();
    }

    /** The link Claude reaches the phone through: the relay. */
    private void startLink() {
        linkStartError = null;
        if (usingRelay()) startRelay();
        else linkStartError = "This copy of Thumbwire was built without a relay (app/assets/relay.json), so " + assistant().title + " can't reach it.";
    }

    private void stopLink() {
        if (relay != null) {
            relay.stop();
            linkLog.stopped();
        }
        if (netCallback != null) {
            try {
                ctx.getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(netCallback);
            } catch (Exception ignored) {
            }
            netCallback = null;
        }
        relay = null;
    }

    public void stopAll() {
        tools.stopWork(true); // what Claude has going ends here too, not only its link; first, and never waiting for the lock
        stopServing();
    }

    private synchronized void stopServing() {
        if (stop != null) stop.set(true);
        tools.stopWork(true); // again, in case it was just being turned on
        stopLink();
        if (server != null) server.shutdown();
        server = null;
        changed();
    }

    private void startRelay() {
        String version = McpServer.version == null ? "1.1" : McpServer.version;
        // The key lives in Android's keystore; creating it the first time can take a moment, so it
        // happens on the relay's own thread, not here.
        RelayClient.Signer signer = new RelayClient.Signer() {
            private RelayKeys keys;

            private synchronized RelayKeys keys() throws Exception {
                if (keys == null) keys = new RelayKeys();
                return keys;
            }

            @Override
            public byte[] publicKey() throws Exception { return keys().publicKey(); }

            @Override
            public byte[] sign(byte[] data) throws Exception { return keys().sign(data); }

            @Override
            public byte[][] chain() throws Exception { return keys().chain(); }
        };
        try {
            relay = new RelayClient(relayHost(), signer, new TlsKeys(ctx), port(), version, (connected, base, error) -> {
                RelayClient rc = relay;
                if (connected && !wasUp) upSince = System.currentTimeMillis();
                wasUp = connected;
                String pb = rc == null ? null : rc.privateBase();
                if (pb != null && !pb.equals(prefs.getString("private_base", null))) prefs.edit().putString("private_base", pb).apply();
                String before = prefs.getString("relay_base", null);
                if (connected && base != null && !base.equals(before)) {
                    android.content.SharedPreferences.Editor e = prefs.edit().putString("relay_base", base);
                    // The address changed (Thumbwire 2's new phone key): the old link no longer reaches
                    // this phone, so Claude has to be given the new one, once.
                    if (before != null) e.putLong("claude_seen", 0).putBoolean("link_changed", true).remove("private_base");
                    e.apply();
                }
                linkLog.state(connected, error);
                tools.linkState(connected);
                Log.i(TAG, "relay: " + (connected ? "connected " : "down ") + (error != null ? error : ""));
                changed();
            });
        } catch (Exception e) {
            Log.w(TAG, "relay", e);
            linkStartError = "Couldn't use the relay: " + e.getMessage();
            return;
        }
        relay.calls = tools.journal; // an action whose answer is lost with the connection isn't done twice
        relay.signIn = signIn;
        relay.start();
        // A new network (Wi-Fi to mobile data, and back) silently breaks the old connection: reconnect at once.
        netCallback = new android.net.ConnectivityManager.NetworkCallback() {
            private android.net.Network current;

            @Override
            public void onAvailable(android.net.Network n) {
                if (current != null && !current.equals(n)) {
                    linkLog.add("the phone switched to another network: reconnecting");
                    reconnectRelay();
                }
                current = n;
            }

            @Override
            public void onLost(android.net.Network n) {
                if (n.equals(current)) {
                    linkLog.add("the phone lost its network");
                    reconnectRelay();
                }
            }
        };
        try {
            ctx.getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(netCallback);
        } catch (Exception e) {
            netCallback = null;
        }
    }

    private volatile boolean wasUp;

    /** The connection's ups and downs, for "Copy logs". */
    private final LinkLog linkLog;

    /** Connecting Claude with a tap on Allow. */
    public final SignIn signIn;

    private void reconnectRelay() {
        RelayClient r = relay;
        if (r != null) r.reconnectNow();
    }

    /** Set when the relay couldn't even start (no usable key, a bad address). */
    volatile String linkStartError;

    // ------------------------------------------------------------------ setup

    public boolean setupDone() { return prefs.getBoolean("setup_done", false); }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
