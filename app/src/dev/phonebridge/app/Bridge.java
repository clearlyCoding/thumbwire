package dev.phonebridge.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.phonebridge.app.adb.AdbManager;
import dev.phonebridge.app.bridge.Audit;
import dev.phonebridge.app.a11y.InAppA11y;
import dev.phonebridge.app.bridge.A11yRouter;
import dev.phonebridge.app.bridge.Companion;
import dev.phonebridge.app.bridge.Device;
import dev.phonebridge.app.bridge.McpServer;
import dev.phonebridge.app.bridge.Notifs;
import dev.phonebridge.app.bridge.Sh;
import dev.phonebridge.app.bridge.Tools;
import dev.phonebridge.app.bridge.Tunnel;

/** Everything Thumbwire runs, in one place: adb link, companion, tools, MCP server, tunnel. */
public final class Bridge {
    public static final String TAG = "Thumbwire";
    private static Bridge instance;

    public final Context ctx;
    public final SharedPreferences prefs;
    public final AdbManager adb;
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
        this.adb = new AdbManager(ctx);
        this.companion = new Companion(companionPort(), prefs.getString("ctoken", ""));
        this.a11y = new A11yRouter(new InAppA11y(), companion);
        this.dev = new Device(ctx, adb, a11y);
        this.notifs = new Notifs(dev);
        this.audit = new Audit(ctx.getFilesDir());
        this.tools = new Tools(ctx, dev, notifs, audit);
        adb.setListener((s, m) -> changed());
        InAppA11y.setNotificationHook(this::notificationsChanged);
    }

    private final java.util.concurrent.ScheduledExecutorService bg = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "notif-poll");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean pollQueued = new AtomicBoolean();

    /**
     * A notification was posted or removed: refresh the history a moment later (coalesced), so
     * short-lived notifications are recorded. Power mode keeps 1.0's 30-second polling over adb.
     */
    void notificationsChanged() {
        if (dev.adbReady() || !pollQueued.compareAndSet(false, true)) return;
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
        sb.append("adb: ").append(adb.state()).append(" (").append(adb.message()).append("), wireless setting: ")
                .append(adb.wirelessDebuggingSetting()).append(" (Android 17 may show 0 to apps), paired: ").append(adb.isPaired()).append("\n");
        sb.append("Mode: ").append(prefs.getString("mode", adb.isPaired() ? "power (1.0)" : "?")).append(", accessibility: ")
                .append(a11y.usingInApp() ? "on" : a11y.available() ? "1.0 helper" : "OFF").append(", notification access: ")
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
        Thread mon = new Thread(() -> adb.monitor(s), "adb-monitor");
        mon.setDaemon(true);
        mon.start();
        Thread watch = new Thread(() -> {
            while (!s.get()) {
                try {
                    if (adb.state() == AdbManager.State.CONNECTED) {
                        notifs.poll();
                        ensureCompanion(false);
                    } else if (a11y.notificationsAvailable()) {
                        notifs.poll();
                    }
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

    /** After pairing: connect, install and switch on the companion, open the stable port. */
    public void finishSetup() {
        try {
            setupError = "";
            setupStep = "Connecting to Wireless debugging…";
            changed();
            // Right after pairing the phone can take a few seconds to advertise the connection port.
            for (int attempt = 1; ; attempt++) {
                try {
                    adb.ensure();
                    break;
                } catch (Exception e) {
                    if (attempt >= 3) throw e;
                    Log.w(TAG, "setup connect attempt " + attempt + ": " + e.getMessage());
                    Thread.sleep(3000);
                }
            }
            setupStep = "Turning on Thumbwire's accessibility service and notification access…";
            changed();
            ensureCompanion(true);
            boolean emulator = adb.sh("getprop ro.kernel.qemu", 10000).out.trim().equals("1");
            if (adb.useStable() && !adb.stableAuthorized() && !emulator) {
                setupStep = "If the phone asks 'Allow USB debugging?': tick 'Always allow' and tap Allow.";
                changed();
                adb.enableStablePort(90000);
            }
            prefs.edit().putBoolean("setup_done", true).putString("mode", "power").putBoolean("power_prompt_seen", true).apply();
            setupStep = "";
            changed();
            startAll();
        } catch (Exception e) {
            setupError = e.getMessage() == null ? e.toString() : e.getMessage();
            setupStep = "";
            Log.w(TAG, "finishSetup", e);
            changed();
        }
    }

    private long lastCompanionCheck;

    /**
     * Power mode ("pair once"): switch on Thumbwire's own accessibility service and notification
     * access through adb, after lifting Android's restricted-settings block for this app (a
     * downloaded app is blocked from both on Android 13+). The grants survive reboots, so
     * Wireless debugging can stay off afterwards. 1.0's separate helper app is no longer installed;
     * a phone that still has it keeps using it until Thumbwire's own service is on.
     */
    public synchronized void ensureCompanion(boolean force) throws Exception {
        if (!force && System.currentTimeMillis() - lastCompanionCheck < 300000) return;
        lastCompanionCheck = System.currentTimeMillis();
        if (force || !a11y.usingInApp() || !InAppA11y.listenerConnected()) {
            String me = ctx.getPackageName();
            adb.sh("cmd appops set " + me + " ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1", 15000);
            String cur = adb.sh("settings get secure enabled_accessibility_services", 10000).out.trim();
            if (!cur.contains(InAppA11y.SERVICE)) {
                String v = (cur.isEmpty() || cur.equals("null")) ? InAppA11y.SERVICE : cur + ":" + InAppA11y.SERVICE;
                adb.sh("settings put secure enabled_accessibility_services " + Sh.q(v) + "; settings put secure accessibility_enabled 1", 10000);
            }
            adb.sh("cmd notification allow_listener " + InAppA11y.LISTENER + " >/dev/null 2>&1; dumpsys deviceidle whitelist +" + me
                    + " >/dev/null 2>&1", 15000);
            // Android can take a while to bind a newly enabled service on a busy phone.
            for (int i = 0; i < 60 && !a11y.usingInApp(); i++) sleep(500);
            if (!a11y.usingInApp()) {
                lastCompanionCheck = System.currentTimeMillis() - 240000; // look again in a minute
                throw new IOException("Thumbwire's accessibility service didn't start. Turn it on in Settings > Accessibility.");
            }
        }
        retireOldHelper();
    }

    /**
     * 1.0's separate helper app isn't needed once Thumbwire's own service runs: switch its services
     * off (the dashboard offers to uninstall it).
     */
    private void retireOldHelper() throws IOException {
        if (!a11y.usingInApp()) return;
        String now = adb.sh("settings get secure enabled_accessibility_services", 10000).out.trim();
        if (!now.contains("dev.phonebridge.companion/")) return;
        StringBuilder keep = new StringBuilder();
        for (String part : now.split(":")) {
            if (part.isEmpty() || part.startsWith("dev.phonebridge.companion/")) continue;
            if (keep.length() > 0) keep.append(':');
            keep.append(part);
        }
        adb.sh("settings put secure enabled_accessibility_services " + Sh.q(keep.toString()), 10000);
        adb.sh("cmd notification disallow_listener dev.phonebridge.companion/dev.phonebridge.companion.NotifListener >/dev/null 2>&1", 10000);
        Log.i(TAG, "switched off 1.0's helper app");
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

    /**
     * Power mode off: Thumbwire stops using Wireless debugging. It closes the stable port, forgets
     * the pairing (so nothing reconnects, and the boot receiver leaves Wireless debugging alone)
     * and carries on in Standard mode. Thumbwire's own services stay on: their grants survive.
     */
    public void turnOffPowerMode() {
        new Thread(() -> {
            adb.forgetPairing();
            prefs.edit().putString("mode", "standard").putBoolean("power_prompt_seen", true).apply();
            Log.i(TAG, "Power mode turned off");
            changed();
        }, "power-off").start();
    }

    /** Android's own switch. Some Android 17 builds always report it to apps as off; see renderSetup. */
    public boolean developerOptionsOn() {
        return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
