package dev.phonebridge.app.bridge;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs the bundled cloudflared (built for Android, shipped as libcloudflared.so) to give the
 * local MCP server a public HTTPS address. Quick tunnels need no account; their address changes
 * when cloudflared restarts. A named tunnel (token + fixed URL) keeps one address forever.
 */
public final class Tunnel extends Thread {
    public interface Listener { void onUrl(String url); }

    static final Pattern QUICK = Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");
    private final Context ctx;
    private final int localPort;
    private final String token, fixedUrl;
    private final Listener listener;
    private volatile Process proc;
    private volatile boolean running = true;
    public volatile String url;
    public volatile String lastError;
    private final java.util.ArrayDeque<String> recent = new java.util.ArrayDeque<>();

    /** The last lines cloudflared printed (for "Copy logs"). */
    public List<String> recentOutput() {
        synchronized (recent) {
            return new ArrayList<>(recent);
        }
    }

    public Tunnel(Context ctx, int localPort, String cfToken, String fixedUrl, Listener l) {
        super("tunnel");
        setDaemon(true);
        this.ctx = ctx;
        this.localPort = localPort;
        this.token = cfToken;
        this.fixedUrl = fixedUrl;
        this.listener = l;
    }

    private void setUrl(String u) {
        if (u == null ? url != null : !u.equals(url)) {
            url = u;
            if (listener != null) listener.onUrl(u);
        }
    }

    public void shutdown() {
        running = false;
        Process p = proc;
        if (p != null) p.destroy();
        interrupt();
    }

    @Override
    public void run() {
        String exe = new File(ctx.getApplicationInfo().nativeLibraryDir, "libcloudflared.so").getAbsolutePath();
        File log = new File(ctx.getFilesDir(), "tunnel.log");
        long backoff = 3000;
        while (running) {
            List<String> cmd = new ArrayList<>();
            cmd.add(exe);
            cmd.add("tunnel");
            cmd.add("--no-autoupdate");
            if (token != null && !token.isEmpty()) {
                cmd.add("run");
                cmd.add("--token");
                cmd.add(token);
                setUrl(fixedUrl);
            } else {
                cmd.add("--url");
                cmd.add("http://127.0.0.1:" + localPort);
            }
            long started = System.currentTimeMillis();
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
                pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
                pb.environment().put("TMPDIR", ctx.getCacheDir().getAbsolutePath());
                proc = pb.start();
                Thread health = new Thread(this::healthLoop, "tunnel-health");
                health.setDaemon(true);
                health.start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                     FileWriter w = new FileWriter(log, false)) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        w.write(line + "\n");
                        w.flush();
                        synchronized (recent) {
                            recent.addLast(line.length() > 300 ? line.substring(0, 300) : line);
                            while (recent.size() > 40) recent.removeFirst();
                        }
                        Matcher m = QUICK.matcher(line);
                        if (m.find() && !m.group().contains("api.trycloudflare.com")) setUrl(m.group());
                        if (line.contains("failed to request quick Tunnel") || line.contains("429")) lastError = line;
                    }
                }
                proc.waitFor();
            } catch (Exception e) {
                lastError = "could not start the tunnel: " + e.getMessage();
                Log.w("Thumbwire", lastError);
            }
            if (!running) break;
            if (token == null || token.isEmpty()) setUrl(null);
            backoff = System.currentTimeMillis() - started > 300000 ? 3000 : Math.min(backoff * 2, 120000);
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                if (!running) break;
            }
        }
    }

    private boolean online() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            return nc != null && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) {
            return true;
        }
    }

    private void healthLoop() {
        Process p = proc;
        int failures = 0;
        boolean first = true;
        while (running && p != null && p.isAlive()) {
            try {
                Thread.sleep(first ? 30000 : 300000);
            } catch (InterruptedException e) {
                return;
            }
            first = false;
            String u = url;
            if (u == null || !p.isAlive()) continue;
            // Without working internet the check can't pass; don't count that, because a restart
            // gives a quick tunnel a new address (cloudflared reconnects by itself when the net is back).
            if (!online()) continue;
            boolean ok;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(u + "/healthz").openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(15000);
                ok = c.getResponseCode() == 200;
                c.disconnect();
            } catch (Exception e) {
                ok = false;
            }
            failures = ok ? 0 : failures + 1;
            if (failures >= 3) {
                Log.w("Thumbwire", "tunnel not answering; restarting it");
                p.destroy();
                return;
            }
        }
    }
}
