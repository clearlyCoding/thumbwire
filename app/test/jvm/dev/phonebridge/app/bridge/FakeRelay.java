package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** A small stand-in relay that speaks the real protocol, answers pings, and can fail the ways networks do. */
final class FakeRelay {
    final class Conn {
        final Socket s;
        final OutputStream out;
        final long at = System.nanoTime();
        /** The link is dead: nothing goes in or out any more, and nobody is told. */
        volatile boolean dead;
        /** The link is dead in the way that matters while a big answer goes out: nothing is even taken in. */
        volatile boolean stuck;
        /** Bytes a second it takes in, or 0 for no limit. */
        volatile int slow;
        /** Milliseconds before a ping is answered. */
        volatile int latePong;
        /** Called when the first bytes of a message of over 100 kB (private: 10 kB) are in. */
        volatile Runnable onBig;
        /** Closes instead of taking the next answer. */
        volatile boolean dropBeforeAnswer;
        /** Claude's encrypted connections inside this one, by number. */
        final Map<Integer, Socket> inside = new ConcurrentHashMap<>();

        Conn(Socket s) throws IOException {
            this.s = s;
            out = s.getOutputStream();
            s.setReceiveBufferSize(16384);
        }

        synchronized void frame(int op, byte[] b) throws IOException {
            if (dead) return;
            java.io.ByteArrayOutputStream f = new java.io.ByteArrayOutputStream();
            f.write(0x80 | op);
            if (b.length < 126) f.write(b.length);
            else if (b.length < 65536) { f.write(126); f.write(b.length >> 8); f.write(b.length); }
            else { f.write(127); for (int i = 7; i >= 0; i--) f.write((int) ((long) b.length >> 8 * i)); }
            f.write(b);
            out.write(f.toByteArray());
            out.flush();
        }

        void text(String t) throws IOException { frame(1, t.getBytes(StandardCharsets.UTF_8)); }

        void cut() {
            try { s.close(); } catch (IOException ignored) { }
            over();
        }

        /** The real relay ends Claude's connections with the phone's. */
        void over() { for (Socket i : inside.values()) try { i.close(); } catch (IOException ignored) { } }
    }

    final ServerSocket ss = new ServerSocket(0);
    final List<Conn> conns = new ArrayList<>();
    final Map<Long, CompletableFuture<JSONObject>> waiting = new ConcurrentHashMap<>();
    volatile Conn now;
    volatile int pings;
    private long rid;
    /** This phone's own host name: Claude's requests then go through the private link, or null for the older one. */
    final String host;

    FakeRelay() throws IOException { this(null); }

    FakeRelay(String host) throws IOException {
        this.host = host;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Socket s = ss.accept();
                    Thread c = new Thread(() -> serve(s));
                    c.setDaemon(true);
                    c.start();
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void serve(Socket s) {
        Conn c = null;
        try {
            DataInputStream in = new DataInputStream(s.getInputStream());
            StringBuilder h = new StringBuilder();
            while (h.length() < 4 || !h.substring(h.length() - 4).equals("\r\n\r\n")) h.append((char) in.readUnsignedByte());
            String key = h.toString().split("Sec-WebSocket-Key: ")[1].split("\r\n")[0];
            c = new Conn(s);
            c.out.write(("HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: " + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII))) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            c.text("{\"t\":\"challenge\",\"nonce\":\"n\"}");
            while (true) {
                int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte();
                long n = b1 & 0x7f;
                if (n == 126) n = in.readUnsignedShort();
                else if (n == 127) n = in.readLong();
                byte[] mask = new byte[4], d = new byte[(int) n];
                in.readFully(mask);
                if (n > (host == null ? 100000 : 10000) && c.onBig != null) c.onBig.run(); // the private link sends it in pieces
                for (int off = 0; off < d.length; ) {
                    while (c.stuck) Thread.sleep(20);
                    int k = c.slow > 0 ? Math.min(c.slow / 20, d.length - off) : d.length - off;
                    in.readFully(d, off, k);
                    off += k;
                    if (c.slow > 0) Thread.sleep(50);
                }
                for (int i = 0; i < d.length; i++) d[i] ^= mask[i & 3];
                if (c.dead) continue; // lost on the way
                int op = b0 & 0xf;
                if (op == 9) {
                    pings++;
                    if (c.latePong > 0) Thread.sleep(c.latePong);
                    c.frame(10, d);
                } else if (op == 2) {
                    fromPhone(c, d);
                } else if (op == 1) {
                    JSONObject m = new JSONObject(new String(d, StandardCharsets.UTF_8));
                    if (m.optString("t").equals("hello")) {
                        c.text("{\"t\":\"welcome\",\"base\":\"https://relay.test/p/x\"" + (host == null ? "" : ",\"host\":\"" + host + "\"") + "}");
                        synchronized (conns) { conns.add(c); }
                        now = c;
                    } else if (m.optString("t").equals("res")) {
                        if (c.dropBeforeAnswer) { c.cut(); return; }
                        CompletableFuture<JSONObject> f = waiting.remove(m.getLong("rid"));
                        if (f != null) f.complete(m);
                    }
                } else if (op == 8) throw new EOFException();
            }
        } catch (Exception e) {
            if (now == c) now = null;
            if (c != null) c.over();
        }
    }

    int count() { synchronized (conns) { return conns.size(); } }

    /** Sends one request to the phone, as Claude's. */
    CompletableFuture<JSONObject> request(String path, String body) throws Exception { return request(path, body, null); }

    CompletableFuture<JSONObject> request(String path, String body, String chat) throws Exception {
        long id;
        synchronized (this) { id = ++rid; }
        CompletableFuture<JSONObject> f = new CompletableFuture<>();
        if (host != null) {
            Thread t = new Thread(() -> {
                try { f.complete(privately(now, (int) id, path, body, chat)); } catch (Exception e) { /* Claude gets no answer */ }
            });
            t.setDaemon(true);
            t.start();
            return f;
        }
        waiting.put(id, f);
        now.text(new JSONObject().put("t", "req").put("rid", id).put("m", "POST").put("p", path)
                .put("h", new JSONObject().put("Content-Type", "application/json").putOpt("Mcp-Session-Id", chat))
                .put("b", Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8))).toString());
        return f;
    }

    // ------------------------------------------------------------------ the private link

    private static byte[] frame(int kind, int id, byte[] b, int n) {
        return java.nio.ByteBuffer.allocate(5 + n).put((byte) kind).putInt(id).put(b, 0, n).array();
    }

    /** What the phone sends for one of Claude's connections: passed on as it is. */
    private void fromPhone(Conn c, byte[] d) throws IOException {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(d);
        int kind = b.get(), id = b.getInt();
        Socket to = c.inside.get(id);
        if (to == null) return;
        if (kind == PrivateLink.CLOSE) {
            try { to.shutdownOutput(); } catch (IOException e) { /* Claude hung up first: that is no reason to drop the phone */ }
        }
        if (kind != PrivateLink.DATA) return;
        if (c.dropBeforeAnswer && asked.contains(id)) { c.cut(); throw new EOFException(); }
        try {
            to.getOutputStream().write(d, 5, d.length - 5);
        } catch (IOException e) {
            return; // Claude hung up
        }
        c.frame(2, frame(PrivateLink.WINDOW, id, java.nio.ByteBuffer.allocate(4).putInt(d.length - 5).array(), 4));
    }

    /** Connections over which Claude's request is out, so what comes now is the answer. */
    private final java.util.Set<Integer> asked = ConcurrentHashMap.newKeySet();
    /** What passed through the relay, to check that it can't be read. */
    final java.io.ByteArrayOutputStream seen = new java.io.ByteArrayOutputStream();
    /** Claude's end of the connections, to hang up on the phone. */
    final Map<Integer, Socket> claude = new ConcurrentHashMap<>();

    /** One request the way Claude makes it: HTTPS to the phone's own name, of which the relay only carries the bytes. */
    private JSONObject privately(Conn c, int id, String path, String body, String chat) throws Exception {
        return exchange(c, id, "POST " + path + " HTTP/1.1\r\nHost: " + host + "\r\nContent-Type: application/json\r\n"
                + RelayClient.CALL_HEADER + ": made-up\r\n" + (chat == null ? "" : "mcp-session-id: " + chat + "\r\n")
                + "Connection: close\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body);
    }

    /** Any request over the private link, from Claude, a browser or a stranger. The answer's head is in "h". */
    JSONObject anyone(String method, String path, Map<String, String> headers, String body) throws Exception {
        int id;
        synchronized (this) { id = (int) ++rid; }
        StringBuilder r = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n");
        for (Map.Entry<String, String> e : headers.entrySet()) r.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        return exchange(now, id, r + "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body);
    }

    private JSONObject exchange(Conn c, int id, String request) throws Exception {
        try (ServerSocket door = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            Socket out = new Socket(door.getInetAddress(), door.getLocalPort()), in = door.accept();
            c.inside.put(id, in);
            claude.put(id, out);
            c.frame(2, frame(PrivateLink.OPEN, id, new byte[0], 0));
            Thread t = new Thread(() -> {
                byte[] b = new byte[8192];
                try {
                    for (int n; (n = in.getInputStream().read(b)) > 0; ) {
                        synchronized (seen) { seen.write(b, 0, n); }
                        c.frame(2, frame(PrivateLink.DATA, id, b, n));
                    }
                    c.frame(2, frame(PrivateLink.CLOSE, id, b, 0));
                } catch (IOException ignored) {
                }
            });
            t.setDaemon(true);
            t.start();
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
            ctx.init(null, new javax.net.ssl.TrustManager[]{new javax.net.ssl.X509TrustManager() {
                public void checkClientTrusted(java.security.cert.X509Certificate[] a, String b) {}
                public void checkServerTrusted(java.security.cert.X509Certificate[] a, String b) {}
                public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
            }}, null);
            try (javax.net.ssl.SSLSocket s = (javax.net.ssl.SSLSocket) ctx.getSocketFactory().createSocket(out, host, 443, true)) {
                s.setEnabledProtocols(new String[]{"TLSv1.2"}); // after its handshake the phone sends nothing but answers
                s.startHandshake();
                asked.add(id);
                s.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
                DataInputStream r = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream()));
                StringBuilder h = new StringBuilder();
                while (h.length() < 4 || !h.substring(h.length() - 4).equals("\r\n\r\n")) h.append((char) r.readUnsignedByte());
                byte[] a = new byte[Integer.parseInt(h.toString().split("Content-Length: ")[1].split("\r\n")[0])];
                r.readFully(a);
                return new JSONObject().put("s", Integer.parseInt(h.substring(9, 12))).put("b", Base64.getEncoder().encodeToString(a)).put("h", h.toString());
            }
        }
    }

    /** Claude calls a tool. */
    CompletableFuture<JSONObject> tool(String name, String args) throws Exception { return tool(name, args, null); }

    /** One of several of Claude's chats calls a tool. */
    CompletableFuture<JSONObject> tool(String name, String args, String chat) throws Exception {
        return request("/" + DropTest.TOKEN + "/mcp", new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", new JSONObject().put("name", name).put("arguments", new JSONObject(args))).toString(), chat);
    }

    static String body(JSONObject res) throws Exception {
        return new String(Base64.getDecoder().decode(res.getString("b")), StandardCharsets.UTF_8);
    }

    static JSONObject said0(CompletableFuture<JSONObject> f, long ms) throws Exception {
        try { return f.get(ms, TimeUnit.MILLISECONDS); } catch (TimeoutException e) { return null; }
    }

    /** The text Claude gets, or null when no answer came in time. */
    static String said(CompletableFuture<JSONObject> f, long ms) throws Exception {
        try {
            return FakePhone.text(new JSONObject(body(f.get(ms, TimeUnit.MILLISECONDS))).getJSONObject("result"));
        } catch (TimeoutException e) {
            return null;
        }
    }
}
