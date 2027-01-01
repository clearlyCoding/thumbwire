package dev.phonebridge.app.bridge;

import android.util.Log;

import org.json.JSONArray;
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
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MCP over Streamable HTTP (JSON responses) on 127.0.0.1. Endpoint: POST /<token>/mcp
 * (or /mcp with "Authorization: Bearer <token>"). Anything else: 404.
 */
public final class McpServer extends Thread {
    static final String[] VERSIONS = {"2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"};
    private final int port;
    private final byte[] token;
    /** The private link's secret (LinkChoice), or null; and whether the older link's still counts. */
    private final byte[] privateToken;
    private volatile boolean oldLinkOk = true;
    /** The request being answered came with the private link's secret. */
    private static final ThreadLocal<Boolean> viaPrivate = new ThreadLocal<>();
    private final Tools tools;
    private volatile ServerSocket ss;
    private volatile boolean running = true;
    /**
     * So many actions at once. Only an action takes a place, and only while it runs: a connection that is
     * just open takes none. Until 2.4 it did, and Android leaves one open at every change between Wi-Fi and
     * mobile data, so after six changes the next request waited until one of them timed out.
     */
    static final int ACTIONS = 6;
    /** How long an action waits for a place before it is refused, undone: later, Claude may have given up on it. */
    static final int BUSY_MS = 20000;
    /** So many connections at once; past that, the one that has waited longest for a request is closed. */
    static final int MAX_OPEN = 40;
    int busyMs = BUSY_MS;
    private final java.util.concurrent.Semaphore places = new java.util.concurrent.Semaphore(ACTIONS, true);
    private final ExecutorService pool = Executors.newCachedThreadPool();
    /** Open client connections, closed on shutdown so a kept-alive one can't go on answering with the old link. */
    private final java.util.Set<Socket> open = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    /** Those with no whole request to answer right now, and since when (System.nanoTime()). */
    private final Map<Socket, Long> waiting = new java.util.concurrent.ConcurrentHashMap<>();
    /** Recent HTTP requests (no bodies, no tool arguments), for diagnosing a client that can't connect. */
    private final java.util.ArrayDeque<JSONObject> requestLog = new java.util.ArrayDeque<>();
    private static final ThreadLocal<Integer> lastStatus = new ThreadLocal<>();
    public volatile long lastRequest;
    public volatile String lastClient = "";
    /** The app's versionName, reported to clients in serverInfo. */
    public static volatile String version = "unknown";
    /** Called when a client lists the tools (Claude and ChatGPT do when Thumbwire is added, and Claude in each chat). */
    public static volatile Runnable onToolsListed;
    /** The same, through the private link. */
    public static volatile Runnable onPrivateToolsListed;

    public McpServer(int port, String token, Tools tools) { this(port, token, null, true, tools); }

    /** privateToken: the private link's secret; oldLinkOk: whether the older link (token) still works too. */
    public McpServer(int port, String token, String privateToken, boolean oldLinkOk, Tools tools) {
        super("mcp-http");
        setDaemon(true);
        this.port = port;
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.privateToken = privateToken == null || privateToken.isEmpty() ? null : privateToken.getBytes(StandardCharsets.UTF_8);
        this.oldLinkOk = oldLinkOk;
        this.tools = tools;
    }

    /** It has the port and answers. */
    boolean up() { return ss != null; }

    /** From now on only the private link's secret is accepted. */
    public void refuseOldLink() { oldLinkOk = false; }

    public void shutdown() {
        running = false;
        try {
            if (ss != null) ss.close();
        } catch (IOException ignored) {
        }
        // A client (the relay's HTTP connection pool, or Claude over a self-hosted link) may hold a
        // kept-alive connection to this server. Left open, it would keep answering with this server's
        // link after a new link starts on the same port, and the new link would get "not found".
        for (Socket c : open.toArray(new Socket[0])) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
        open.clear();
        pool.shutdownNow();
    }

    @Override
    public void run() {
        int again = 50;
        while (running) {
            try (ServerSocket s = new ServerSocket(port, 32, InetAddress.getByName("127.0.0.1"))) {
                ss = s;
                if (!running) return; // shut down while it was opening
                again = 50;
                while (running) {
                    Socket c = s.accept();
                    if (!running) {
                        c.close();
                        break;
                    }
                    open.add(c);
                    waiting.put(c, System.nanoTime());
                    if (open.size() > MAX_OPEN) closeOldest();
                    pool.execute(() -> handle(c));
                }
            } catch (IOException e) {
                if (!running) return;
                Log.w("Thumbwire", "mcp server: " + e);
                try {
                    Thread.sleep(again); // after New link, the old server may need a moment to let go of the port
                    again = Math.min(again * 2, 2000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    /** Closes the connection that has waited longest for a request; never one that is being answered. */
    private void closeOldest() {
        long now = System.nanoTime(), longest = -1;
        Socket s = null;
        for (Map.Entry<Socket, Long> e : waiting.entrySet())
            if (now - e.getValue() > longest) {
                longest = now - e.getValue();
                s = e.getKey();
            }
        if (s == null || waiting.remove(s) == null) return;
        open.remove(s);
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }

    /** How many connections are open. */
    int openNow() { return open.size(); }

    private boolean tokenOk(String path, Map<String, String> h) {
        String p = path.split("\\?")[0];
        String[] parts = p.replaceAll("^/+|/+$", "").split("/");
        if (parts.length == 2 && parts[1].equals("mcp"))
            return secretOk(parts[0]);
        String auth = h.get("authorization");
        if (p.equals("/mcp") && auth != null && auth.startsWith("Bearer "))
            return secretOk(auth.substring(7).trim());
        return false;
    }

    private boolean secretOk(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        boolean priv = privateToken != null && MessageDigest.isEqual(b, privateToken);
        viaPrivate.set(priv);
        return priv || oldLinkOk && MessageDigest.isEqual(b, token);
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            if (!running) return;
            s.setSoTimeout(120000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            while (true) { // keep-alive loop
                String line = readLine(in);
                if (line == null || line.isEmpty()) return;
                String[] rl = line.split(" ");
                if (rl.length < 2) return;
                String method = rl[0], path = rl[1];
                Map<String, String> h = new HashMap<>();
                String hl;
                while ((hl = readLine(in)) != null && !hl.isEmpty()) {
                    int i = hl.indexOf(':');
                    if (i > 0) h.put(hl.substring(0, i).trim().toLowerCase(Locale.ROOT), hl.substring(i + 1).trim());
                }
                byte[] body;
                String te = h.get("transfer-encoding");
                if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
                    // Proxies (Cloudflare, cloudflared) may forward a body without a length.
                    body = readChunked(in, 8 * 1024 * 1024);
                    if (body == null) { respond(out, 413, "text/plain", "too large".getBytes(), null); return; }
                } else {
                    int len = h.containsKey("content-length") ? Integer.parseInt(h.get("content-length").trim()) : 0;
                    if (len < 0 || len > 8 * 1024 * 1024) { respond(out, 413, "text/plain", "too large".getBytes(), null); return; }
                    body = new byte[len];
                    int off = 0;
                    while (off < len) {
                        int k = in.read(body, off, len - off);
                        if (k < 0) return;
                        off += k;
                    }
                }
                if (!running) return; // shut down while this request was arriving: never answer for an old link
                if (waiting.remove(sock) == null) return; // closed to make room
                String p = path.split("\\?")[0];
                lastStatus.set(0);
                try {
                    route(out, method, path, p, h, body);
                } finally {
                    log(method, p, h, body);
                }
                if ("close".equalsIgnoreCase(h.get("connection"))) return;
                waiting.put(sock, System.nanoTime());
            }
        } catch (Exception e) {
            // client went away
        } finally {
            waiting.remove(sock);
            open.remove(sock);
        }
    }

    private void route(OutputStream out, String method, String path, String p, Map<String, String> h, byte[] body) throws Exception {
        {
            {
                String[] parts = p.replaceAll("^/+|/+$", "").split("/");
                if (method.equals("GET") && parts.length == 2 && parts[1].equals("debug")
                        && secretOk(parts[0])) {
                    JSONArray a;
                    synchronized (requestLog) {
                        a = new JSONArray(requestLog);
                    }
                    respond(out, 200, "application/json", a.toString(1).getBytes(StandardCharsets.UTF_8), null);
                } else if (method.equals("OPTIONS")) {
                    // CORS preflight, in case a client connects from a browser page.
                    Map<String, String> x = new HashMap<>();
                    x.put("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
                    x.put("Access-Control-Allow-Headers", "content-type, accept, authorization, mcp-protocol-version, mcp-session-id, last-event-id");
                    x.put("Access-Control-Max-Age", "86400");
                    respond(out, 204, "text/plain", new byte[0], x);
                } else if (method.equals("GET") && (p.equals("/") || p.equals("/healthz"))) {
                    respond(out, 200, "text/plain", "ok".getBytes(), null);
                } else if (!tokenOk(path, h)) {
                    respond(out, 404, "text/plain", "not found".getBytes(), null);
                } else if (method.equals("GET")) {
                    Map<String, String> x = new HashMap<>();
                    x.put("Allow", "POST, DELETE");
                    respond(out, 405, "text/plain", new byte[0], x);
                } else if (method.equals("DELETE")) {
                    respond(out, 200, "text/plain", new byte[0], null);
                } else if (method.equals("POST")) {
                    lastRequest = System.currentTimeMillis();
                    // Who is asking: the session says it, or else the name the client's requests carry.
                    Assistant a = Assistant.ofSession(h.get("mcp-session-id"));
                    Assistant.answering(a != null ? a : Assistant.fromClient(h.get("user-agent")));
                    try {
                        handlePost(out, body, h);
                    } finally {
                        Assistant.answering(null); // this thread serves other clients next
                    }
                } else {
                    respond(out, 405, "text/plain", new byte[0], null);
                }
            }
        }
    }

    private void log(String method, String p, Map<String, String> h, byte[] body) {
        try {
            String tok = new String(token, StandardCharsets.UTF_8);
            JSONObject e = new JSONObject()
                    .put("t", System.currentTimeMillis())
                    .put("method", method)
                    .put("path", (privateToken == null ? p : p.replace(new String(privateToken, StandardCharsets.UTF_8), "<private>")).replace(tok, "<token>"))
                    .put("status", lastStatus.get() == null ? 0 : lastStatus.get());
            for (String k : new String[]{"user-agent", "content-type", "accept", "content-length", "transfer-encoding",
                    "mcp-protocol-version", "mcp-session-id", "origin", "authorization"}) {
                String v = h.get(k);
                if (v == null) continue;
                if (k.equals("authorization")) v = v.split(" ")[0] + " (hidden)";
                if (k.equals("mcp-session-id")) v = "present";
                e.put(k, v.length() > 160 ? v.substring(0, 160) : v);
            }
            if (body.length > 0) {
                try {
                    String t = new String(body, StandardCharsets.UTF_8).trim();
                    JSONArray msgs = t.startsWith("[") ? new JSONArray(t) : new JSONArray().put(new JSONObject(t));
                    JSONArray names = new JSONArray();
                    for (int i = 0; i < msgs.length(); i++) {
                        JSONObject m = msgs.optJSONObject(i);
                        if (m == null) continue;
                        String n = m.optString("method", m.has("result") ? "(response)" : "?");
                        JSONObject prm = m.optJSONObject("params");
                        if (n.equals("tools/call") && prm != null) n += " " + prm.optString("name");
                        if (n.equals("initialize") && prm != null) n += " " + prm.optString("protocolVersion")
                                + " " + (prm.optJSONObject("clientInfo") == null ? "" : prm.optJSONObject("clientInfo").optString("name"));
                        names.put(n);
                    }
                    e.put("rpc", names);
                } catch (Exception ex) {
                    e.put("rpc", "unparsable body (" + body.length + " bytes)");
                }
            }
            synchronized (requestLog) {
                requestLog.addLast(e);
                while (requestLog.size() > 80) requestLog.removeFirst();
            }
        } catch (Exception ignored) {
        }
    }

    /** The recent requests, one line each (for "Copy logs"). */
    public String requestLogText() {
        StringBuilder sb = new StringBuilder();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US);
        synchronized (requestLog) {
            for (JSONObject e : requestLog) {
                sb.append(f.format(new java.util.Date(e.optLong("t")))).append(' ').append(e.optString("method")).append(' ')
                        .append(e.optString("path")).append(" -> ").append(e.optInt("status"));
                if (e.has("rpc")) sb.append("  ").append(e.opt("rpc"));
                if (e.has("user-agent")) sb.append("  ua=").append(e.optString("user-agent"));
                if (e.has("transfer-encoding")) sb.append("  te=").append(e.optString("transfer-encoding"));
                if (e.has("mcp-protocol-version")) sb.append("  mpv=").append(e.optString("mcp-protocol-version"));
                if (e.has("authorization")) sb.append("  auth=").append(e.optString("authorization"));
                sb.append('\n');
            }
        }
        return sb.length() == 0 ? "(none yet)\n" : sb.toString();
    }

    /** HTTP/1.1 chunked transfer coding; null when larger than max. */
    private static byte[] readChunked(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            String line = readLine(in);
            if (line == null) throw new IOException("eof in chunked body");
            int semi = line.indexOf(';');
            int size = Integer.parseInt((semi >= 0 ? line.substring(0, semi) : line).trim(), 16);
            if (size == 0) {
                String trailer;
                while ((trailer = readLine(in)) != null && !trailer.isEmpty()) { /* skip trailers */ }
                return b.toByteArray();
            }
            if (b.size() + size > max) return null;
            byte[] chunk = new byte[size];
            int off = 0;
            while (off < size) {
                int k = in.read(chunk, off, size - off);
                if (k < 0) throw new IOException("eof in chunk");
                off += k;
            }
            b.write(chunk);
            readLine(in); // CRLF after the chunk
        }
    }

    private void handlePost(OutputStream out, byte[] body, Map<String, String> h) throws IOException {
        Object msg;
        try {
            String t = new String(body, StandardCharsets.UTF_8).trim();
            msg = t.startsWith("[") ? new JSONArray(t) : new JSONObject(t);
        } catch (Exception e) {
            respond(out, 400, "application/json", err(null, -32700, "Parse error").toString().getBytes(StandardCharsets.UTF_8), null);
            return;
        }
        Map<String, String> extra = new HashMap<>();
        String call = h.get(RelayClient.CALL_HEADER.toLowerCase(Locale.ROOT)), chat = h.get("mcp-session-id");
        if (msg instanceof JSONArray) {
            JSONArray in = (JSONArray) msg, replies = new JSONArray();
            for (int i = 0; i < in.length(); i++) {
                JSONObject r = rpc(in.optJSONObject(i), extra, call, chat);
                if (r != null) replies.put(r);
            }
            if (replies.length() == 0) respond(out, 202, "application/json", new byte[0], extra);
            else respond(out, 200, "application/json", replies.toString().getBytes(StandardCharsets.UTF_8), extra);
            return;
        }
        JSONObject r = rpc((JSONObject) msg, extra, call, chat);
        if (r == null) respond(out, 202, "application/json", new byte[0], extra);
        else respond(out, 200, "application/json", r.toString().getBytes(StandardCharsets.UTF_8), extra);
    }

    /** call: the relay connection's name for this request (RelayClient.CALL_HEADER), or null for a direct one. chat: the Mcp-Session-Id it came with, if any. */
    private JSONObject rpc(JSONObject m, Map<String, String> extra, String call, String chat) {
        try {
            if (m == null || !"2.0".equals(m.optString("jsonrpc"))) return err(null, -32600, "Invalid Request");
            String method = m.optString("method", null);
            if (method == null || !m.has("id")) return null; // notification or response
            Object id = m.get("id");
            JSONObject params = m.optJSONObject("params");
            if (params == null) params = new JSONObject();
            switch (method) {
                case "initialize": {
                    String v = params.optString("protocolVersion", "");
                    String ver = VERSIONS[0];
                    for (String x : VERSIONS) if (x.equals(v)) ver = v;
                    JSONObject ci = params.optJSONObject("clientInfo");
                    lastClient = ci != null ? ci.optString("name", "") : "";
                    Assistant named = Assistant.fromClient(lastClient);
                    if (named != null) Assistant.answering(named);
                    byte[] sid = new byte[16];
                    new SecureRandom().nextBytes(sid);
                    StringBuilder hex = new StringBuilder();
                    for (byte b : sid) hex.append(String.format("%02x", b));
                    extra.put("Mcp-Session-Id", Assistant.sessionId(Assistant.asking(), hex.toString()));
                    return ok(id, new JSONObject().put("protocolVersion", ver)
                            .put("capabilities", new JSONObject().put("tools", new JSONObject().put("listChanged", false)))
                            .put("serverInfo", new JSONObject().put("name", "thumbwire").put("title", "Thumbwire").put("version", version))
                            .put("instructions", tools.instructions()));
                }
                case "ping": case "logging/setLevel": return ok(id, new JSONObject());
                case "tools/list": {
                    Runnable r = Boolean.TRUE.equals(viaPrivate.get()) && onPrivateToolsListed != null ? onPrivateToolsListed : onToolsListed;
                    if (r != null) r.run();
                    // Thumbwire Lite lists only its own tools (Tiers): the assistant isn't offered what would be refused.
                    return ok(id, new JSONObject().put("tools", tools.listing()));
                }
                case "tools/call": {
                    String name = params.optString("name");
                    if (!tools.has(name)) return err(id, -32602, "Unknown tool: " + name);
                    JSONObject args = params.optJSONObject("arguments");
                    if (args == null) args = new JSONObject();
                    if (Journal.urgent(name)) return ok(id, tools.call(name, args, call, chat)); // an emergency call waits for nothing
                    if (!places.tryAcquire(busyMs, java.util.concurrent.TimeUnit.MILLISECONDS))
                        return ok(id, Tools.fail("NOT DONE: Thumbwire is still busy with " + ACTIONS + " earlier actions, so this one wasn't started. Wait a few seconds, then try again."));
                    try {
                        return ok(id, tools.call(name, args, call, chat));
                    } finally {
                        places.release();
                    }
                }
                case "resources/list": return ok(id, new JSONObject().put("resources", new JSONArray()));
                case "resources/templates/list": return ok(id, new JSONObject().put("resourceTemplates", new JSONArray()));
                case "prompts/list": return ok(id, new JSONObject().put("prompts", new JSONArray()));
                default: return err(id, -32601, "Method not found: " + method);
            }
        } catch (Exception e) {
            return err(m == null ? null : m.opt("id"), -32603, "Internal error: " + e);
        }
    }

    private static JSONObject ok(Object id, JSONObject result) throws Exception {
        return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result);
    }

    private static JSONObject err(Object id, int code, String message) {
        try {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id == null ? JSONObject.NULL : id)
                    .put("error", new JSONObject().put("code", code).put("message", message));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void respond(OutputStream out, int code, String type, byte[] body, Map<String, String> extra) throws IOException {
        StringBuilder sb = new StringBuilder();
        String reason = code == 200 ? "OK" : code == 202 ? "Accepted" : code == 204 ? "No Content" : code == 404 ? "Not Found" : code == 405 ? "Method Not Allowed" : "Error";
        lastStatus.set(code);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        // The secret is the URL itself, so a page that could send this request already has full access.
        sb.append("Access-Control-Allow-Origin: *\r\nAccess-Control-Expose-Headers: Mcp-Session-Id\r\n");
        if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("header too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }
}
