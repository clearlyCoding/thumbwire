package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Client for the companion app (accessibility + notification listener) on 127.0.0.1. */
public final class Companion {
    public static final String PACKAGE = "dev.phonebridge.companion";
    public static final String A11Y = PACKAGE + "/" + PACKAGE + ".CompanionService";
    public static final String LISTENER = PACKAGE + "/" + PACKAGE + ".NotifListener";
    public static final String RECEIVER = PACKAGE + "/" + PACKAGE + ".ConfigReceiver";

    final int port;
    final String token;
    private volatile long okUntil, downUntil;
    public volatile JSONObject info = new JSONObject();

    public Companion(int port, String token) {
        this.port = port;
        this.token = token;
    }

    public static final class Raw {
        public byte[] body;
        public Map<String, java.util.List<String>> headers;
        public String header(String k) {
            java.util.List<String> v = headers.get(k);
            return v == null || v.isEmpty() ? null : v.get(0);
        }
    }

    Raw raw(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        URL u = new URL("http://127.0.0.1:" + port + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection(Proxy.NO_PROXY);
        c.setRequestMethod(method);
        c.setConnectTimeout(3000);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("Authorization", "Bearer " + token);
        if (body != null) {
            byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(b.length);
            try (OutputStream o = c.getOutputStream()) {
                o.write(b);
            }
        }
        int code;
        try {
            code = c.getResponseCode();
        } catch (IOException e) {
            okUntil = 0;
            downUntil = System.currentTimeMillis() + 20000;
            throw new IOException("companion not reachable: " + e.getMessage());
        }
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (in != null) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            in.close();
        }
        Raw r = new Raw();
        r.body = o.toByteArray();
        r.headers = c.getHeaderFields();
        if (code >= 400) {
            String msg = new String(r.body, StandardCharsets.UTF_8);
            try {
                msg = new JSONObject(msg).optString("error", msg);
            } catch (Exception ignored) {
            }
            throw new IOException(msg);
        }
        return r;
    }

    public JSONObject req(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        Raw r = raw(method, path, body, timeoutMs);
        try {
            return new JSONObject(new String(r.body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("bad companion reply");
        }
    }

    public boolean available() {
        long now = System.currentTimeMillis();
        if (now < okUntil) return true;
        if (now < downUntil) return false;
        boolean ok;
        try {
            info = req("GET", "/ping", null, 2000);
            ok = info.optBoolean("ok") && info.optBoolean("accessibility");
        } catch (IOException e) {
            ok = false;
        }
        if (ok) okUntil = now + 30000;
        else downUntil = now + 20000;
        return ok;
    }

    public void forget() {
        okUntil = 0;
        downUntil = 0;
    }
}
