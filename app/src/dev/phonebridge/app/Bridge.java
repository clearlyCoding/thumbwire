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
import dev.phonebridge.app.bridge.Tools;
import dev.phonebridge.app.bridge.Tunnel;

/** Everything Thumbwire runs, in one place: accessibility, tools, MCP server, tunnel. Thumbwire never uses adb. */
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
    private McpServer server;
    private Tunnel tunnel;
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
        if (!prefs.contains("token")) prefs.edit().putString("token", randomHex(24)).putString("ctoken", randomHex(24)).apply();
        forgetWirelessDebugging();
        this.companion = new Companion(companionPort(), prefs.getString("ctoken", ""));
        this.a11y = new A11yRouter(new InAppA11y(), companion);
        this.dev = new Device(ctx, a11y);
        this.notifs = new Notifs(dev);
        this.audit = new Audit(ctx.getFilesDir());
        this.tools = new Tools(ctx, dev, notifs, audit);
        InAppA11y.setNotificationHook(this::notificationsChanged);
    }

    /**
     * Thumbwire 1.0 (and early 1.1 betas) paired with Wireless debugging. Thumbwire no longer uses
     * it: delete the key that pairing authorized and the pairing state, once. The dashboard then
     * suggests switching Wireless debugging off (see wasPaired).
     */
    private void forgetWirelessDebugging() {
        SharedPreferences old = ctx.getSharedPreferences("adb", Context.MODE_PRIVATE);
        java.io.File key = new java.io.File(ctx.getFilesDir(), "adbkey.pk8");
        boolean had = old.getBoolean("paired", false) || key.exists();
        if (!had && old.getAll().isEmpty()) return;
        if (had) prefs.edit().putBoolean("was_paired", true).apply();
        key.delete();
        new java.io.File(ctx.getFilesDir(), "adbkey.pk8.tmp").delete();
        old.edit().clear().commit();
        ctx.deleteSharedPreferences("adb");
        Log.i(TAG, "forgot 1.0's Wireless debugging pairing");
    }

    /** This phone was paired with Wireless debugging by an older Thumbwire, and the user hasn't dismissed the note about it. */
    public boolean wasPaired() { return prefs.getBoolean("was_paired", false) && !prefs.getBoolean("was_paired_seen", false); }

    public void dismissWasPaired() { prefs.edit().putBoolean("was_paired_seen", true).apply(); }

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
    public int port() { return prefs.getInt("port", 8765); }
    public int companionPort() { return prefs.getInt("cport", 8766); }

    public void rotateToken() {
        prefs.edit().putString("token", randomHex(24)).apply();
        if (isRunning()) {
            stopAll();
            startAll();
        }
    }

    public String connectorUrl() {
        Tunnel t = tunnel;
        String base = t != null ? t.url : null;
        return base == null ? null : base.replaceAll("/+$", "") + "/" + token() + "/mcp";
    }

    public String localUrl() { return "http://127.0.0.1:" + port() + "/" + token() + "/mcp"; }
    public String tunnelError() { return tunnel != null ? tunnel.lastError : null; }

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
        sb.append("Link: ").append(connectorUrl()).append("\n");
        sb.append("Tunnel error: ").append(tunnelError()).append("\n");
        Tunnel t = tunnel;
        sb.append("\n--- Tunnel (cloudflared) output ---\n");
        if (t != null) for (String l : t.recentOutput()) sb.append(l).append('\n');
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
        String cf = prefs.getString("cf_token", null);
        if (cf != null && !cf.isEmpty()) out = out.replace(cf, "<cloudflare token>");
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
        tunnel = new Tunnel(ctx, port(), prefs.getString("cf_token", null), prefs.getString("cf_url", null), u -> {
            if (u != null) {
                String full = connectorUrl();
                String prev = prefs.getString("announced_url", null);
                if (prev != null && !prev.equals(full) && prefs.getString("cf_token", null) == null)
                    Notify.urlChanged(ctx);
                prefs.edit().putString("announced_url", full).apply();
            }
            changed();
        });
        tunnel.start();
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

    public synchronized void stopAll() {
        if (stop != null) stop.set(true);
        if (tunnel != null) tunnel.shutdown();
        if (server != null) server.shutdown();
        tunnel = null;
        server = null;
        changed();
    }

    // ------------------------------------------------------------------ setup

    public boolean setupDone() { return prefs.getBoolean("setup_done", false); }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
