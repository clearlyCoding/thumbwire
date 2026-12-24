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

import dev.phonebridge.app.bridge.Audit;
import dev.phonebridge.app.a11y.InAppA11y;
import dev.phonebridge.app.bridge.A11yRouter;
import dev.phonebridge.app.bridge.Companion;
import dev.phonebridge.app.bridge.Device;
import dev.phonebridge.app.bridge.McpServer;
import dev.phonebridge.app.bridge.Notifs;
import dev.phonebridge.app.bridge.RelayClient;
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
        this.lite = Plan.liteBuild(ctx);
        if (!prefs.contains("token")) prefs.edit().putString("token", randomHex(24)).putString("ctoken", randomHex(24)).apply();
        forgetWirelessDebugging();
        forgetCloudflare();
        this.companion = new Companion(companionPort(), prefs.getString("ctoken", ""));
        this.a11y = new A11yRouter(new InAppA11y(), companion);
        this.dev = new Device(ctx, a11y);
        this.notifs = new Notifs(dev);
        this.audit = new Audit(ctx.getFilesDir());
        this.tools = new Tools(ctx, dev, notifs, audit);
        InAppA11y.setNotificationHook(this::notificationsChanged);
        McpServer.onToolsListed = () -> {
            if (prefs.getLong("claude_seen", 0) <= 0) {
                // Newly connected: until its tools are set to Always allow, Claude asks before every action.
                prefs.edit().putLong("claude_seen", System.currentTimeMillis()).putBoolean("allow_all_pending", true)
                        .putBoolean("link_changed", false).apply();
                changed();
            }
        };
    }

    /**
     * Claude has connected through the current link (it listed Thumbwire's tools). A new link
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

    // ------------------------------------------------------------------ account (Sign in with Google)

    /** The sign-in page to open in the browser (the screen opens it once and clears it). */
    public volatile String linkUrlToOpen;
    /** The web page was confirmed: the person must now confirm on the phone. */
    public volatile String confirmCode, confirmAccount;
    /** The last word on the account to show: linked, unlinked, or what went wrong. */
    public volatile String accountMessage;

    private final RelayClient.AccountListener accountListener = new RelayClient.AccountListener() {
        @Override
        public void onLinkUrl(String url) {
            linkUrlToOpen = url;
            changed();
        }

        @Override
        public void onLinkConfirm(String code, String account) {
            confirmCode = code;
            confirmAccount = account;
            // The person is in the browser: bring them back to answer on the phone.
            Notify.alert(ctx, "Confirm in Thumbwire", "Link this phone to " + account + "? Open Thumbwire to answer.");
            changed();
        }

        @Override
        public void onAccount(String account, String base, String token, boolean moved, String message) {
            confirmCode = null;
            if (account != null) {
                boolean moving = useAccountLink(base, token);
                accountMessage = "Linked to " + account + "." + (moving ? " Claude now reaches this phone through your account's "
                        + "connector: nothing to change in Claude." : "");
            } else if (moved) {
                // The account moved to a newer phone, which now answers this phone's old address. Give this
                // phone a fresh secret, so nothing reaches it with the account's.
                prefs.edit().putString("token", randomHex(24)).putLong("claude_seen", 0).apply();
                restartLater();
                accountMessage = message != null && !message.isEmpty() ? message : "This phone was signed out.";
            } else {
                // Back to the phone's own address: if that's not the link Claude has, it has to be given it.
                if (base != null && !base.equals(prefs.getString("relay_base", null)))
                    prefs.edit().putString("relay_base", base).putLong("claude_seen", 0).putBoolean("link_changed", true).apply();
                accountMessage = message != null && !message.isEmpty() ? message : "This phone isn't linked to an account any more.";
            }
            changed();
        }

        @Override
        public void onWelcome(String account, String base, String token, boolean moved) {
            if (!account.isEmpty() && !token.isEmpty()) useAccountLink(base, token);
        }

        @Override
        public void onLinkError(String message) {
            accountMessage = message;
            changed();
        }
    };

    /**
     * Takes over the account's connector link (base and secret), for one phone per account: the link
     * stays the same when the account moves to a newer phone, so the connector in Claude, already set
     * to Always allow, keeps working. Returns true if this phone's link changed.
     */
    private boolean useAccountLink(String base, String token) {
        boolean changedBase = base != null && !base.equals(prefs.getString("relay_base", null));
        boolean changedToken = token != null && !token.isEmpty() && !token.equals(token());
        if (!changedBase && !changedToken) return false;
        android.content.SharedPreferences.Editor e = prefs.edit();
        if (changedBase) e.putString("relay_base", base);
        if (changedToken) e.putString("token", token);
        // Claude already has this link: no setup to redo.
        e.putLong("claude_seen", System.currentTimeMillis()).putBoolean("allow_all_pending", false).putBoolean("link_changed", false);
        e.apply();
        if (changedToken) restartLater();
        return true;
    }

    /** Restarts the MCP server (and the relay connection) with the new secret, off the relay's own thread. */
    private void restartLater() {
        new Thread(() -> {
            if (isRunning()) {
                stopAll();
                startAll();
            }
        }, "restart").start();
    }

    /** This phone's address now belongs to its account's newer phone: it was signed out and has no link of its own. */
    public boolean linkMoved() {
        RelayClient r = relay;
        return r != null && r.moved;
    }

    /** The account this phone is linked to (masked email), or "" if none or not known yet. */
    public String account() {
        RelayClient r = relay;
        return r == null ? "" : r.account;
    }

    /** What the relay made of this phone's key: verified, unverified, modified, or "" before it connected. */
    public String trust() {
        RelayClient r = relay;
        return r == null || r.trust == null ? "" : r.trust;
    }

    /** Starts Sign in with Google: the relay answers with the page to open. Off the main thread. */
    public void startAccountLink() { accountCall(() -> relay.startLink()); }

    public void answerLink(boolean yes) {
        String code = confirmCode;
        confirmCode = null;
        Notify.clearAlert(ctx);
        if (code != null) accountCall(() -> relay.answerLink(code, yes, token()));
        changed();
    }

    public void unlink() { accountCall(() -> relay.unlink()); }

    private interface IoCall { void run() throws Exception; }

    private void accountCall(IoCall c) {
        new Thread(() -> {
            try {
                if (relay == null) throw new java.io.IOException("Thumbwire isn't running.");
                c.run();
            } catch (Exception e) {
                accountMessage = e.getMessage();
                changed();
            }
        }, "account").start();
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
        prefs.edit().putBoolean("allow_all_pending", false).apply();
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
        prefs.edit().putString("token", randomHex(24)).putLong("claude_seen", 0).apply();
        if (isRunning()) {
            stopAll();
            startAll();
        }
    }

    public String connectorUrl() {
        RelayClient r = relay;
        if (r == null) return null;
        String base = r.base != null ? r.base : prefs.getString("relay_base", null);
        return base == null ? null : base.replaceAll("/+$", "") + "/" + token() + "/mcp";
    }

    /** Claude can reach the phone right now: the relay accepted it. */
    public boolean linkUp() {
        RelayClient r = relay;
        return r != null && r.connected;
    }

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
        if (!same) e.putLong("claude_seen", 0).remove("relay_base"); // the link changes: Claude has to be given the new one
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
        McpServer sv = server;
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
        return out;
    }

    public synchronized boolean isRunning() { return server != null; }
    public McpServer server() { return server; }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void startAll() {
        if (server != null) return;
        stop = new AtomicBoolean(false);
        try {
            McpServer.version = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        server = new McpServer(port(), token(), tools);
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
        else linkStartError = "This copy of Thumbwire was built without a relay (app/assets/relay.json), so Claude can't reach it.";
    }

    private void stopLink() {
        if (relay != null) relay.stop();
        if (netCallback != null) {
            try {
                ctx.getSystemService(android.net.ConnectivityManager.class).unregisterNetworkCallback(netCallback);
            } catch (Exception ignored) {
            }
            netCallback = null;
        }
        relay = null;
    }

    public synchronized void stopAll() {
        if (stop != null) stop.set(true);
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
            relay = new RelayClient(relayHost(), signer, port(), version, (connected, base, error) -> {
                String before = prefs.getString("relay_base", null);
                if (connected && base != null && !base.equals(before)) {
                    android.content.SharedPreferences.Editor e = prefs.edit().putString("relay_base", base);
                    // The address changed (Thumbwire 2's new phone key): the old link no longer reaches
                    // this phone, so Claude has to be given the new one, once.
                    if (before != null) e.putLong("claude_seen", 0).putBoolean("link_changed", true);
                    e.apply();
                }
                Log.i(TAG, "relay: " + (connected ? "connected " : "down ") + (error != null ? error : ""));
                changed();
            });
        } catch (Exception e) {
            Log.w(TAG, "relay", e);
            linkStartError = "Couldn't use the relay: " + e.getMessage();
            return;
        }
        relay.accountListener = accountListener;
        relay.planListener = plan -> {
            // The relay is the one that knows the account's plan (and enforces it): follow it.
            tools.plan.setFromRelay(plan);
            changed();
        };
        relay.start();
        // A new network (Wi-Fi to mobile data, and back) silently breaks the old connection: reconnect at once.
        netCallback = new android.net.ConnectivityManager.NetworkCallback() {
            private android.net.Network current;

            @Override
            public void onAvailable(android.net.Network n) {
                if (current != null && !current.equals(n)) reconnectRelay();
                current = n;
            }

            @Override
            public void onLost(android.net.Network n) {
                if (n.equals(current)) reconnectRelay();
            }
        };
        try {
            ctx.getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(netCallback);
        } catch (Exception e) {
            netCallback = null;
        }
    }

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
