package dev.phonebridge.app.adb;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.provider.Settings;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Keeps a working adb connection from this app to the phone's own adbd.
 * Ladder: current connection -> stable legacy port (once the user approved it) ->
 * Wireless debugging TLS port (found by mDNS via NsdManager, or a loopback scan),
 * then re-open the stable port with `adb tcpip` so Wi-Fi changes don't break it.
 */
public final class AdbManager {
    public static final String TAG = "Thumbwire";
    public enum State { CONNECTED, CONNECTING, NOT_PAIRED, WIRELESS_OFF, UNAUTHORIZED, ERROR }

    public interface Listener { void onState(State s, String message); }

    public static final String HINT_WIRELESS_OFF = "Wireless debugging is off. Android turns it off after a reboot or when Wi-Fi drops. "
            + "Ask the user to turn it on (Settings > Developer options > Wireless debugging, or its quick tile). Thumbwire reconnects by itself.";
    public static final String HINT_NOT_PAIRED = "This phone is not paired with Thumbwire (or the pairing was removed). "
            + "Ask the user to open the Thumbwire app and tap Pair.";
    public static final String HINT_UNAUTHORIZED = "The phone is showing 'Allow USB debugging?'. Ask the user to tick 'Always allow' and tap Allow.";

    private final Context ctx;
    private final AdbKey key;
    private final SharedPreferences prefs;
    private volatile AdbConnection conn;
    private volatile State state = State.CONNECTING;
    private volatile String message = "not connected yet";
    private volatile long lastOk;
    private volatile Listener listener;
    private volatile boolean prepared;
    private final Object lock = new Object();

    public AdbManager(Context ctx) throws Exception {
        this.ctx = ctx.getApplicationContext();
        this.key = AdbKey.loadOrCreate(this.ctx.getFilesDir(), "thumbwire@" + android.os.Build.MODEL.replace(' ', '_'));
        this.prefs = this.ctx.getSharedPreferences("adb", Context.MODE_PRIVATE);
    }

    public AdbKey key() { return key; }
    public State state() { return state; }
    public String message() { return message; }
    public void setListener(Listener l) { this.listener = l; }

    public static final String HINT_NO_WIFI = "Wireless debugging only runs on Wi-Fi. Power mode reconnects by itself the next time the phone "
            + "is on a Wi-Fi network marked 'Always allow'; everything except Power mode's extras works meanwhile.";

    public String hint() {
        switch (state) {
            case WIRELESS_OFF: return onWifi() ? HINT_WIRELESS_OFF : HINT_NO_WIFI;
            case NOT_PAIRED: return HINT_NOT_PAIRED;
            case UNAUTHORIZED: return HINT_UNAUTHORIZED;
            default: return null;
        }
    }

    private void set(State s, String msg) {
        boolean changed = s != state;
        state = s;
        message = msg;
        if (changed) {
            Log.i(TAG, "adb: " + s + " (" + msg + ")");
            Listener l = listener;
            if (l != null) l.onState(s, msg);
        }
    }

    public boolean isPaired() { return prefs.getBoolean("paired", false); }
    public boolean stableAuthorized() { return prefs.getBoolean("stable_authorized", false); }
    public int stablePort() { return prefs.getInt("stable_port", 5555); }
    public boolean useStable() { return prefs.getBoolean("use_stable", true); }
    public void setUseStable(boolean v) { prefs.edit().putBoolean("use_stable", v).apply(); }

    // ------------------------------------------------------------------ public API

    /** A live connection, reconnecting if needed; throws IOException with a hint when the phone is unreachable. */
    public AdbConnection ensure() throws IOException {
        synchronized (lock) {
            // Standard mode, or Power mode turned off: never connect, even though the phone may still
            // trust this app's key (a background check that started just before "Turn off" lands here).
            if (!isPaired()) {
                if (conn != null) conn.close();
                conn = null;
                if (state != State.NOT_PAIRED) set(State.NOT_PAIRED, "Power mode is off");
                throw new IOException("Power mode is off");
            }
            AdbConnection c = conn;
            if (c != null && c.isAlive()) {
                if (System.currentTimeMillis() - lastOk < 5000) return c;
                try {
                    AdbConnection.ShellResult r = c.shell("echo ok", 8000);
                    if (r.out.trim().equals("ok")) {
                        lastOk = System.currentTimeMillis();
                        if (state != State.CONNECTED) set(State.CONNECTED, "connected via " + c.host + ":" + c.port);
                        return c;
                    }
                } catch (IOException ignored) {
                }
                c.close();
            }
            conn = null;
            c = connectLadder();
            if (c == null) {
                String h = hint();
                throw new IOException(message + (h != null ? "\n" + h : ""));
            }
            conn = c;
            lastOk = System.currentTimeMillis();
            set(State.CONNECTED, "connected via " + c.host + ":" + c.port + (c.tls ? " (wireless debugging)" : " (stable port)"));
            if (!prepared) {
                prepare(c);
                prepared = true;
            }
            return c;
        }
    }

    public AdbConnection.ShellResult sh(String cmd, long timeoutMs) throws IOException {
        for (int attempt = 0; ; attempt++) {
            AdbConnection c = ensure();
            try {
                return c.shell(cmd, timeoutMs);
            } catch (IOException e) {
                if (c.isAlive() || attempt >= 1) throw e;
            }
        }
    }

    public byte[] exec(String cmd, long timeoutMs) throws IOException {
        for (int attempt = 0; ; attempt++) {
            AdbConnection c = ensure();
            try {
                return c.exec(cmd, timeoutMs);
            } catch (IOException e) {
                if (c.isAlive() || attempt >= 1) throw e;
            }
        }
    }

    public String execWithInput(String cmd, byte[] input, long timeoutMs) throws IOException {
        return ensure().execWithInput(cmd, input, timeoutMs);
    }

    /**
     * Power mode off: close the stable port if we can, forget the pairing (so nothing reconnects or
     * switches Wireless debugging back on, at boot included) and drop the connection.
     */
    public void forgetPairing() {
        synchronized (lock) {
            AdbConnection c = conn;
            if (c != null && c.isAlive()) {
                // Undo what only Power mode needs: the permission Thumbwire uses to switch Wireless
                // debugging back on, and "adb authorizations never expire".
                try {
                    c.shell("settings delete global adb_allowed_connection_time >/dev/null 2>&1; pm revoke " + ctx.getPackageName()
                            + " android.permission.WRITE_SECURE_SETTINGS >/dev/null 2>&1", 15000);
                } catch (Exception e) {
                    Log.w(TAG, "undo Power mode grants: " + e);
                }
                // The stable port is open after a stable-port connect, and may be when Wireless debugging was used.
                if (!c.tls || stableAuthorized()) {
                    try {
                        c.usb();
                    } catch (Exception e) {
                        Log.w(TAG, "close stable port: " + e);
                    }
                }
            }
            if (conn != null) conn.close();
            conn = null;
            prefs.edit().putBoolean("paired", false).putBoolean("stable_authorized", false).remove("tls_port").apply();
            set(State.NOT_PAIRED, "Power mode is off");
        }
    }

    public void dropConnection() {
        synchronized (lock) {
            if (conn != null) conn.close();
            conn = null;
        }
    }

    // ------------------------------------------------------------------ connection ladder

    private AdbConnection connectLadder() {
        int stable = stablePort();
        boolean authorized = useStable() && stableAuthorized();
        if (authorized && probe("127.0.0.1", stable).equals("adb")) {
            try {
                return AdbConnection.connect("127.0.0.1", stable, key, false, 0);
            } catch (AdbConnection.AuthRequired e) {
                prefs.edit().putBoolean("stable_authorized", false).apply();
                authorized = false;
            } catch (Exception e) {
                Log.w(TAG, "stable port: " + e);
            }
        }
        // Off Wi-Fi, Wireless debugging can't run: only the stable port (above) could have worked. Don't
        // spend battery on mDNS and port scans, and say what's really missing.
        if (!onWifi()) {
            set(State.WIRELESS_OFF, "the phone isn't on Wi-Fi");
            return null;
        }
        // The Wireless debugging port only changes when it is switched off and on (or at reboot),
        // so the last one found usually still works. Then mDNS; then a loopback scan, which is the
        // dependable path on Android 11-13, where the system's mDNS daemon is stopped whenever no
        // app is browsing and adbd's announcement is lost with it.
        List<Integer> ports = new ArrayList<>();
        int last = prefs.getInt("tls_port", 0);
        if (last > 0 && probe("127.0.0.1", last).equals("adb-tls")) ports.add(last);
        if (ports.isEmpty()) ports = discover("_adb-tls-connect._tcp", 8000);
        if (ports.isEmpty()) {
            set(State.CONNECTING, "looking for Wireless debugging's port (this can take a minute)");
            ports = scanFor("adb-tls");
        }
        String lastErr = null;
        for (int port : ports) {
            for (String host : hosts()) {
                try {
                    AdbConnection c = AdbConnection.connect(host, port, key, false, 0);
                    prefs.edit().putBoolean("paired", true).putInt("tls_port", port).apply();
                    if (authorized && System.currentTimeMillis() - prefs.getLong("last_tcpip", 0) > 600_000) {
                        AdbConnection s = switchToStable(c, stable, false, 0);
                        if (s != null) return s;
                        if (!c.isAlive()) {
                            // adbd restarted: Wireless debugging moved to a new port
                            for (int p2 : discover("_adb-tls-connect._tcp", 8000)) {
                                try {
                                    return AdbConnection.connect(host, p2, key, false, 0);
                                } catch (Exception ignored) {
                                }
                            }
                            continue;
                        }
                    }
                    return c;
                } catch (AdbConnection.AuthRequired e) {
                    lastErr = e.getMessage();
                    set(State.NOT_PAIRED, "Wireless debugging is on, but " + e.getMessage());
                    break;
                } catch (Exception e) {
                    lastErr = e.toString();
                }
            }
        }
        if (state == State.NOT_PAIRED && lastErr != null) return null;
        if (!ports.isEmpty()) {
            set(State.ERROR, "could not connect to Wireless debugging: " + lastErr);
            return null;
        }
        maybeReenableWirelessDebugging();
        if (wirelessDebuggingSetting() == 1)
            set(State.CONNECTING, "Wireless debugging is on, but its port didn't answer yet; trying again");
        else
            set(State.WIRELESS_OFF, "no Wireless debugging port found on this phone");
        return null;
    }

    /** Android's own switch: 1 on, 0 off, -1 unknown (not readable). */
    public int wirelessDebuggingSetting() {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), "adb_wifi_enabled", 0);
        } catch (Exception e) {
            return -1;
        }
    }

    private AdbConnection switchToStable(AdbConnection tlsConn, int port, boolean allowPrompt, long waitMs) {
        prefs.edit().putLong("last_tcpip", System.currentTimeMillis()).apply();
        try {
            tlsConn.tcpip(port);
        } catch (IOException e) {
            return null;
        }
        for (int i = 0; i < 15; i++) {
            sleep(800);
            if (probe("127.0.0.1", port).equals("adb")) break;
        }
        try {
            if (allowPrompt) set(State.UNAUTHORIZED, "waiting for the user to allow USB debugging");
            AdbConnection c = AdbConnection.connect("127.0.0.1", port, key, allowPrompt, waitMs);
            prefs.edit().putBoolean("stable_authorized", true).apply();
            tlsConn.close();
            return c;
        } catch (AdbConnection.AuthRequired e) {
            prefs.edit().putBoolean("stable_authorized", false).apply();
        } catch (Exception e) {
            Log.w(TAG, "stable port connect: " + e);
        }
        return null;
    }

    /** Setup step: open the stable port, waiting for the user's "Allow" tap. */
    public boolean enableStablePort(long waitMs) {
        synchronized (lock) {
            try {
                AdbConnection c = ensure();
                if (!c.tls) {
                    prefs.edit().putBoolean("stable_authorized", true).apply();
                    return true;
                }
                AdbConnection s = switchToStable(c, stablePort(), true, waitMs);
                if (s != null) {
                    conn = s;
                    lastOk = System.currentTimeMillis();
                    set(State.CONNECTED, "connected via stable port " + stablePort());
                    return true;
                }
            } catch (IOException e) {
                Log.w(TAG, "enableStablePort: " + e);
            }
            conn = null;
            return false;
        }
    }

    // ------------------------------------------------------------------ pairing

    public AdbPairing.Result pair(String code, int portHint) throws Exception {
        Exception last = null;
        if (portHint > 0) {
            try {
                return pairAt(portHint, code);
            } catch (Exception e) {
                if (wrongCode(e)) throw e;
                last = e;
            }
        }
        List<Integer> ports = discover("_adb-tls-pairing._tcp", 8000);
        ports.remove(Integer.valueOf(portHint));
        if (ports.isEmpty()) ports = scanFor("other");
        if (ports.isEmpty() && last == null)
            throw new IOException("Couldn't find the pairing dialog. Open Wireless debugging > 'Pair device with pairing code' and keep it open.");
        for (int port : ports.subList(0, Math.min(ports.size(), 4))) {
            try {
                return pairAt(port, code);
            } catch (Exception e) {
                if (wrongCode(e)) throw e;
                last = e;
            }
        }
        throw last != null ? last : new IOException("pairing failed");
    }

    private static boolean wrongCode(Exception e) {
        return String.valueOf(e.getMessage()).contains("Wrong pairing code");
    }

    private AdbPairing.Result pairAt(int port, String code) throws Exception {
        Exception last = null;
        for (String host : hosts()) {
            try {
                AdbPairing.Result r = AdbPairing.pair(host, port, code, key);
                prefs.edit().putBoolean("paired", true).apply();
                dropConnection();
                return r;
            } catch (java.net.ConnectException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("could not reach the pairing port");
    }

    /** True when the address belongs to this phone (so an mDNS answer is our own adbd). */
    public static boolean isLocal(java.net.InetAddress a) {
        return a == null || a.isLoopbackAddress() || localAddresses().contains(a.getHostAddress());
    }

    // ------------------------------------------------------------------ discovery

    private List<String> hosts() {
        List<String> h = new ArrayList<>();
        h.add("127.0.0.1");
        String w = wifiIp();
        if (w != null) h.add(w);
        return h;
    }

    public static String wifiIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName();
                if (!n.startsWith("wlan") && !n.startsWith("eth")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static Set<String> localAddresses() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(ni.getInetAddresses())) out.add(a.getHostAddress());
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** mDNS lookup of this phone's own adb services through NsdManager. */
    public List<Integer> discover(String type, long waitMs) {
        NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        List<Integer> found = Collections.synchronizedList(new ArrayList<>());
        List<NsdServiceInfo> services = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        NsdManager.DiscoveryListener dl = new NsdManager.DiscoveryListener() {
            public void onStartDiscoveryFailed(String t, int e) { done.countDown(); }
            public void onStopDiscoveryFailed(String t, int e) {}
            public void onDiscoveryStarted(String t) {}
            public void onDiscoveryStopped(String t) {}
            public void onServiceFound(NsdServiceInfo s) { services.add(s); done.countDown(); }
            public void onServiceLost(NsdServiceInfo s) {}
        };
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, dl);
            // Stop waiting at the first answer (plus a moment for others); slow phones get the full ceiling.
            if (done.await(waitMs, TimeUnit.MILLISECONDS)) Thread.sleep(400);
        } catch (Exception e) {
            return found;
        } finally {
            try {
                nsd.stopServiceDiscovery(dl);
            } catch (Exception ignored) {
            }
        }
        Set<String> mine = localAddresses();
        List<NsdServiceInfo> copy;
        synchronized (services) {
            copy = new ArrayList<>(services);
        }
        for (NsdServiceInfo s : copy) {
            CountDownLatch r = new CountDownLatch(1);
            final NsdServiceInfo[] res = new NsdServiceInfo[1];
            try {
                nsd.resolveService(s, new NsdManager.ResolveListener() {
                    public void onResolveFailed(NsdServiceInfo si, int e) { r.countDown(); }
                    public void onServiceResolved(NsdServiceInfo si) { res[0] = si; r.countDown(); }
                });
                r.await(3000, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
            }
            NsdServiceInfo si = res[0];
            if (si == null || si.getPort() <= 0) continue;
            InetAddress h = si.getHost();
            boolean ours = h == null || mine.contains(h.getHostAddress()) || h.isLoopbackAddress();
            if (ours && !found.contains(si.getPort())) found.add(0, si.getPort());
            else if (!found.contains(si.getPort()) && copy.size() == 1) found.add(si.getPort());
        }
        return found;
    }

    /**
     * Fallback when mDNS finds nothing: scan loopback's ephemeral ports and classify each open one
     * as soon as it is found. Looking for "adb-tls" stops at the first match.
     */
    public List<Integer> scanFor(String kind) {
        List<Integer> out = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(false);
        int own = prefsPortsToSkip();
        boolean first = kind.equals("adb-tls");
        int[] range = portRange();
        ExecutorService ex = Executors.newFixedThreadPool(32);
        for (int p = range[0]; p <= range[1]; p++) {
            final int port = p;
            if (port == own || port == 8765 || port == 8766) continue;
            ex.execute(() -> {
                if (stop.get()) return;
                // Closed loopback ports refuse at once, so generous timeouts cost nothing; they only
                // keep a busy, slow phone from misreading the one port that matters.
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress("127.0.0.1", port), 1500);
                } catch (IOException e) {
                    return;
                }
                String got = probe("127.0.0.1", port, 2000, 5000);
                if (got.equals("other") && !stop.get()) got = probe("127.0.0.1", port, 2000, 8000);
                if (got.equals(kind)) {
                    out.add(port);
                    if (first) stop.set(true);
                }
            });
        }
        ex.shutdown();
        try {
            if (!ex.awaitTermination(240, TimeUnit.SECONDS)) ex.shutdownNow();
        } catch (InterruptedException ignored) {
            ex.shutdownNow();
        }
        synchronized (out) {
            return new ArrayList<>(out);
        }
    }

    /** The kernel's ephemeral port range, where adbd's randomly chosen ports live. */
    static int[] portRange() {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/sys/net/ipv4/ip_local_port_range"))) {
            String[] f = r.readLine().trim().split("\\s+");
            int lo = Integer.parseInt(f[0]), hi = Integer.parseInt(f[1]);
            if (lo >= 1024 && hi <= 65535 && lo < hi) return new int[]{lo, hi};
        } catch (Exception ignored) {
        }
        return new int[]{32768, 60999};
    }

    private int prefsPortsToSkip() { return ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).getInt("port", 8765); }

    /** Classify a port by how it answers an ADB CNXN: "adb-tls", "adb" (legacy), "other", "closed". */
    public static String probe(String host, int port) {
        return probe(host, port, 1000, 2500);
    }

    static String probe(String host, int port, int connectMs, int readMs) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), connectMs);
            s.setSoTimeout(readMs);
            OutputStream o = s.getOutputStream();
            byte[] payload = "host::\0".getBytes();
            ByteBuffer b = ByteBuffer.allocate(24 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
            int sum = 0;
            for (byte x : payload) sum += x & 0xff;
            b.putInt(AdbConnection.A_CNXN).putInt(AdbConnection.VERSION).putInt(1024 * 1024).putInt(payload.length)
                    .putInt(sum).putInt(~AdbConnection.A_CNXN).put(payload);
            o.write(b.array());
            o.flush();
            InputStream in = s.getInputStream();
            byte[] h = new byte[24];
            int n = 0;
            while (n < 24) {
                int k = in.read(h, n, 24 - n);
                if (k < 0) break;
                n += k;
            }
            if (n < 24) return "other";
            ByteBuffer r = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            int cmd = r.getInt();
            r.position(20);
            if (r.getInt() != ~cmd) return "other";
            if (cmd == AdbConnection.A_STLS) return "adb-tls";
            if (cmd == AdbConnection.A_AUTH || cmd == AdbConnection.A_CNXN) return "adb";
            return "other";
        } catch (java.net.ConnectException e) {
            return "closed";
        } catch (IOException e) {
            return "other";
        }
    }

    // ------------------------------------------------------------------ helpers

    public boolean canWriteSecureSettings() {
        return ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED;
    }

    /** With WRITE_SECURE_SETTINGS (granted to ourselves during setup) we can switch Wireless debugging back on. */
    public void maybeReenableWirelessDebugging() {
        if (!canWriteSecureSettings() || !onWifi()) return;
        long last = prefs.getLong("last_wd_enable", 0);
        if (System.currentTimeMillis() - last < 60_000) return;
        prefs.edit().putLong("last_wd_enable", System.currentTimeMillis()).apply();
        try {
            ContentResolver cr = ctx.getContentResolver();
            Settings.Global.putInt(cr, "adb_wifi_enabled", 1);
            Log.i(TAG, "re-enabled Wireless debugging");
        } catch (Exception e) {
            Log.w(TAG, "could not enable Wireless debugging: " + e);
        }
    }

    public boolean onWifi() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
        }
        return false;
    }

    private void prepare(AdbConnection c) {
        String me = ctx.getPackageName();
        String[] cmds = {
                "pm grant " + me + " android.permission.WRITE_SECURE_SETTINGS",
                "device_config set_sync_disabled_for_tests persistent",
                "device_config put activity_manager max_phantom_processes 2147483647",
                "settings put global settings_enable_monitor_phantom_procs false",
                "dumpsys deviceidle whitelist +" + me,
                "dumpsys deviceidle whitelist +dev.phonebridge.companion",
                "cmd appops set " + me + " RUN_ANY_IN_BACKGROUND allow",
                "cmd appops set " + me + " RUN_IN_BACKGROUND allow",
                "settings put global adb_allowed_connection_time 0",
                // Keep adbd running when Wi-Fi drops: Android stops adbd when both USB and Wireless
                // debugging are off, which would also close the stable port used off Wi-Fi.
                "settings put global adb_enabled 1",
        };
        StringBuilder sb = new StringBuilder();
        for (String x : cmds) sb.append(x).append(" >/dev/null 2>&1; ");
        try {
            c.shell(sb.toString(), 30000);
        } catch (IOException e) {
            Log.w(TAG, "prepare: " + e);
        }
    }

    /** Background loop: keep connected, retry with backoff while unreachable. */
    public void monitor(java.util.concurrent.atomic.AtomicBoolean stop) {
        int failures = 0;
        while (!stop.get()) {
            if (!isPaired()) {
                // Standard mode: no Power mode to keep connected. Check again later in case the user turns it on.
                for (long t = 0; t < 15000 && !stop.get(); t += 500) sleep(500);
                continue;
            }
            try {
                ensure();
                failures = 0;
            } catch (IOException e) {
                failures++;
            } catch (Exception e) {
                Log.w(TAG, "monitor", e);
                failures++;
            }
            long wait = failures == 0 ? 15000 : Math.min(60000, 6000L << Math.min(failures - 1, 4));
            for (long t = 0; t < wait && !stop.get(); t += 500) sleep(500);
        }
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
