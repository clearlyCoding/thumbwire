package dev.phonebridge.companion;

import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiny HTTP/1.1 server on 127.0.0.1. Every request must carry "Authorization: Bearer TOKEN". */
class LocalServer extends Thread {
    private final int port;
    private final byte[] token;
    private final Api api;
    private volatile ServerSocket socket;
    private volatile boolean running = true;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    static class Request {
        String method, path, query;
        Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];

        String param(String name, String dflt) {
            if (query == null) return dflt;
            for (String kv : query.split("&")) {
                int i = kv.indexOf('=');
                if (i > 0 && kv.substring(0, i).equals(name)) return kv.substring(i + 1);
            }
            return dflt;
        }
    }

    static class Response {
        int code = 200;
        String type = "application/json";
        byte[] body = new byte[0];
        Map<String, String> headers = new HashMap<>();

        static Response json(int code, JSONObject o) {
            Response r = new Response();
            r.code = code;
            r.body = o.toString().getBytes(StandardCharsets.UTF_8);
            return r;
        }
    }

    LocalServer(int port, String token, Api api) {
        super("pb-http");
        setDaemon(true);
        this.port = port;
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.api = api;
    }

    @Override
    public void run() {
        int backoff = 500;
        while (running) {
            try (ServerSocket ss = new ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))) {
                socket = ss;
                Log.i(CompanionService.TAG, "listening on 127.0.0.1:" + port);
                backoff = 500;
                while (running) {
                    Socket s = ss.accept();
                    pool.execute(() -> handle(s));
                }
            } catch (IOException e) {
                if (!running) break;
                Log.w(CompanionService.TAG, "server error, retrying", e);
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    break;
                }
                backoff = Math.min(backoff * 2, 10000);
            }
        }
    }

    void shutdown() {
        running = false;
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            Request req = parse(in);
            Response resp;
            if (req == null) {
                resp = Response.json(400, new JSONObject().put("error", "bad request"));
            } else if (!authorized(req)) {
                resp = Response.json(401, new JSONObject().put("error", "unauthorized"));
            } else {
                try {
                    resp = api.dispatch(req);
                } catch (Throwable t) {
                    Log.w(CompanionService.TAG, "api error", t);
                    resp = Response.json(500, new JSONObject().put("error", String.valueOf(t.getMessage())));
                }
            }
            write(sock.getOutputStream(), resp);
        } catch (Throwable t) {
            Log.w(CompanionService.TAG, "connection error", t);
        }
    }

    private boolean authorized(Request r) {
        String h = r.headers.get("authorization");
        if (h == null || !h.startsWith("Bearer ")) return false;
        byte[] given = h.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(given, token);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("line too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    private static Request parse(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null) return null;
        String[] parts = line.split(" ");
        if (parts.length < 2) return null;
        Request r = new Request();
        r.method = parts[0];
        String target = parts[1];
        int q = target.indexOf('?');
        r.path = q >= 0 ? target.substring(0, q) : target;
        r.query = q >= 0 ? target.substring(q + 1) : null;
        String h;
        int n = 0;
        while ((h = readLine(in)) != null && !h.isEmpty()) {
            int i = h.indexOf(':');
            if (i > 0) r.headers.put(h.substring(0, i).trim().toLowerCase(Locale.ROOT), h.substring(i + 1).trim());
            if (++n > 100) return null;
        }
        String cl = r.headers.get("content-length");
        if (cl != null) {
            int len = Integer.parseInt(cl);
            if (len < 0 || len > 4 * 1024 * 1024) return null;
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int k = in.read(body, off, len - off);
                if (k < 0) break;
                off += k;
            }
            r.body = body;
        }
        return r;
    }

    private static void write(OutputStream out, Response r) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(r.code).append(r.code == 200 ? " OK" : " Error").append("\r\n");
        sb.append("Content-Type: ").append(r.type).append("\r\n");
        sb.append("Content-Length: ").append(r.body.length).append("\r\n");
        sb.append("Connection: close\r\n");
        for (Map.Entry<String, String> e : r.headers.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.write(r.body);
        out.flush();
    }
}
