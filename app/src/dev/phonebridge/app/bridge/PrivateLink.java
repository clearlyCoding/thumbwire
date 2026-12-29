package dev.phonebridge.app.bridge;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;

/**
 * Claude's encrypted connections, ending here on the phone. The relay passes them on as they are,
 * inside this phone's connection to it (relay/private.go), and has no key to read them. One
 * object per connection to the relay. Plain Java, so it runs in tests too.
 */
final class PrivateLink {
    static final int OPEN = 1, DATA = 2, WINDOW = 3, CLOSE = 4;
    static final int WINDOW_BYTES = 512 << 10, CHUNK = 32 << 10, MAX_CONNECTIONS = 16, MAX_BODY = 2 << 20;
    static final int HANDSHAKE_MS = 20_000, IDLE_MS = 120_000, SEND_MS = 60_000;
    /** The only paths there are, beside SignIn's; the relay checks the same for the older kind of link. */
    static final Pattern PATH = Pattern.compile("^(/[A-Za-z0-9_-]{16,128}/mcp|/healthz)$");
    /** Passed on to the sign-in pages (SignIn) only. */
    static final String[] SIGN_IN_HEADERS = {"Authorization", "Cookie"};
    static final String[] REQUEST_HEADERS = {"Content-Type", "Accept", "Mcp-Session-Id", "Mcp-Protocol-Version", "Last-Event-Id",
            "User-Agent", "Origin", "Access-Control-Request-Method", "Access-Control-Request-Headers"};

    /** One HTTP answer. */
    static final class Reply {
        final int status;
        final Map<String, String> headers;
        final byte[] body;

        Reply(int status, Map<String, String> headers, byte[] body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }
    }

    interface Handler {
        /** Answers one request through out, which throws when the answer can't be sent. */
        void handle(String method, String path, String query, Map<String, String> headers, byte[] body, Sender out) throws IOException;
    }

    interface Sender {
        void send(Reply r) throws IOException;
    }

    private final WebSocket ws;
    private final java.util.function.Supplier<SSLContext> tls;
    private final Handler handler;
    private final Map<Integer, Conn> conns = new ConcurrentHashMap<>();
    private final ExecutorService pool = new ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
        Thread t = new Thread(r, "private-link");
        t.setDaemon(true);
        return t;
    });

    PrivateLink(WebSocket ws, java.util.function.Supplier<SSLContext> tls, Handler handler) {
        this.ws = ws;
        this.tls = tls;
        this.handler = handler;
    }

    /** The connection to the relay is gone, and everything it carried with it. */
    void shutdown() {
        for (Conn c : conns.values()) c.kill();
        pool.shutdownNow();
    }

    /** A binary message from the relay. Never waits: the same thread reads everything the relay sends. */
    void frame(byte[] f) {
        if (f.length < 5) return;
        int id = (f[1] & 0xff) << 24 | (f[2] & 0xff) << 16 | (f[3] & 0xff) << 8 | f[4] & 0xff;
        if (f[0] == OPEN) {
            Conn c = new Conn(id);
            conns.put(id, c);
            try {
                pool.execute(() -> serve(c));
            } catch (RejectedExecutionException e) { // more than the relay may open
                conns.remove(id);
                closeLater(id);
            }
            return;
        }
        Conn c = conns.get(id);
        if (c != null) c.arrived(f);
    }

    private void closeLater(int id) {
        Thread t = new Thread(() -> {
            try {
                send(CLOSE, id, new byte[0], 0, 0);
            } catch (IOException ignored) {
            }
        }, "private-link-close");
        t.setDaemon(true);
        t.start();
    }

    private void send(int kind, int id, byte[] data, int off, int len) throws IOException {
        byte[] f = new byte[5 + len];
        f[0] = (byte) kind;
        f[1] = (byte) (id >>> 24);
        f[2] = (byte) (id >>> 16);
        f[3] = (byte) (id >>> 8);
        f[4] = (byte) id;
        System.arraycopy(data, off, f, 5, len);
        ws.sendBinary(f);
    }

    private void serve(Conn c) {
        try {
            SSLContext ctx = tls.get();
            if (ctx == null) return; // no certificate yet
            Tls t = new Tls(ctx, c);
            t.handshake();
            http(new BufferedInputStream(t.in, 16384), t.out);
            t.close();
        } catch (Exception e) {
            // Claude went away, or it wasn't Claude: nothing to tell anyone
        } finally {
            c.kill();
            conns.remove(c.id);
            try {
                send(CLOSE, c.id, new byte[0], 0, 0);
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ one connection's bytes (still encrypted)

    private final class Conn {
        final int id;
        private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
        private int queued, credit = WINDOW_BYTES, headOff;
        private boolean ended, dead;
        volatile int readMs = HANDSHAKE_MS;

        Conn(int id) { this.id = id; }

        synchronized void arrived(byte[] f) {
            int n = f.length - 5;
            if (f[0] == DATA) {
                if (queued + n > WINDOW_BYTES) dead = true; // the relay ignored the window
                else if (n > 0) {
                    queue.add(Arrays.copyOfRange(f, 5, f.length));
                    queued += n;
                }
            } else if (f[0] == WINDOW && n == 4) {
                long more = (f[5] & 0xffL) << 24 | (f[6] & 0xff) << 16 | (f[7] & 0xff) << 8 | f[8] & 0xff;
                if (credit + more <= WINDOW_BYTES) credit += (int) more;
            } else if (f[0] == CLOSE) {
                ended = true;
            }
            notifyAll();
        }

        synchronized void kill() {
            dead = true;
            notifyAll();
        }

        int read(byte[] b, int off, int len) throws IOException {
            int n, freed = 0;
            synchronized (this) {
                long until = System.nanoTime() + readMs * 1_000_000L;
                while (queue.isEmpty() && !ended && !dead) await(until, "nothing from Claude");
                if (dead) throw new IOException("closed");
                if (queue.isEmpty()) return -1;
                byte[] h = queue.peek();
                n = Math.min(len, h.length - headOff);
                System.arraycopy(h, headOff, b, off, n);
                headOff += n;
                if (headOff == h.length) {
                    queue.remove();
                    headOff = 0;
                    freed = h.length;
                    queued -= freed;
                }
            }
            if (freed > 0) send(WINDOW, id, new byte[]{(byte) (freed >>> 24), (byte) (freed >>> 16), (byte) (freed >>> 8), (byte) freed}, 0, 4);
            return n;
        }

        void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int n;
                synchronized (this) {
                    long until = System.nanoTime() + SEND_MS * 1_000_000L;
                    while (credit == 0 && !ended && !dead) await(until, "Claude stopped reading");
                    if (dead || ended) throw new IOException("closed");
                    n = Math.min(Math.min(len, credit), CHUNK);
                    credit -= n;
                }
                send(DATA, id, b, off, n);
                off += n;
                len -= n;
            }
        }

        private void await(long until, String why) throws IOException {
            long ms = (until - System.nanoTime()) / 1_000_000;
            if (ms <= 0) throw new IOException(why);
            try {
                wait(ms);
            } catch (InterruptedException e) {
                throw new IOException("stopped");
            }
        }
    }

    // ------------------------------------------------------------------ TLS, the phone's end

    private static final class Tls {
        private final SSLEngine e;
        private final Conn c;
        /** Encrypted bytes read and not yet used; decrypted bytes not yet read. Both ready to be read from. */
        private ByteBuffer net, app;
        private ByteBuffer netOut;
        private static final ByteBuffer NONE = ByteBuffer.allocate(0);

        Tls(SSLContext ctx, Conn c) {
            this.c = c;
            e = ctx.createSSLEngine();
            e.setUseClientMode(false);
            SSLParameters p = e.getSSLParameters();
            p.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
            p.setApplicationProtocols(new String[]{"http/1.1"});
            e.setSSLParameters(p);
            int packet = e.getSession().getPacketBufferSize(), plain = e.getSession().getApplicationBufferSize();
            net = ByteBuffer.allocate(Math.max(packet, CHUNK) * 2);
            net.flip();
            app = ByteBuffer.allocate(plain + 1024);
            app.flip();
            netOut = ByteBuffer.allocate(packet + 1024);
        }

        void handshake() throws IOException {
            e.beginHandshake();
            while (step(e.getHandshakeStatus())) { /* until done */ }
            c.readMs = IDLE_MS;
        }

        /** One step of the handshake (or of what TLS 1.3 sends after it); false once there is none to do. */
        private boolean step(SSLEngineResult.HandshakeStatus s) throws IOException {
            switch (s) {
                case NEED_TASK:
                    for (Runnable r; (r = e.getDelegatedTask()) != null; ) r.run();
                    return true;
                case NEED_WRAP:
                    if (wrap(NONE) == SSLEngineResult.Status.CLOSED) throw new SSLException("closed");
                    return true;
                case FINISHED:
                case NOT_HANDSHAKING:
                    return false;
                default: // NEED_UNWRAP, and NEED_UNWRAP_AGAIN where there is one
                    if (!unwrap()) throw new EOFException("closed during the handshake");
                    return true;
            }
        }

        private SSLEngineResult.Status wrap(ByteBuffer src) throws IOException {
            while (true) {
                netOut.clear();
                SSLEngineResult r = e.wrap(src, netOut);
                if (r.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                    netOut = ByteBuffer.allocate(netOut.capacity() * 2);
                    continue;
                }
                if (netOut.position() > 0) c.write(netOut.array(), 0, netOut.position());
                return r.getStatus();
            }
        }

        /** Decrypts one record into app (if it has data); false at the end of the connection. */
        private boolean unwrap() throws IOException {
            while (true) {
                app.compact();
                SSLEngineResult r;
                try {
                    r = e.unwrap(net, app);
                } finally {
                    app.flip();
                }
                switch (r.getStatus()) {
                    case OK:
                        return true;
                    case CLOSED:
                        return false;
                    case BUFFER_OVERFLOW: {
                        ByteBuffer b = ByteBuffer.allocate(app.capacity() * 2);
                        b.put(app);
                        b.flip();
                        app = b;
                        break;
                    }
                    default: { // BUFFER_UNDERFLOW: read more
                        net.compact();
                        if (!net.hasRemaining()) {
                            net.flip();
                            ByteBuffer b = ByteBuffer.allocate(net.capacity() * 2);
                            b.put(net);
                            net = b;
                        }
                        int n = c.read(net.array(), net.position(), net.remaining());
                        if (n > 0) net.position(net.position() + n);
                        net.flip();
                        if (n < 0) return false;
                    }
                }
            }
        }

        void close() {
            try {
                e.closeOutbound();
                wrap(NONE);
            } catch (IOException ignored) {
            }
        }

        final InputStream in = new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] b = new byte[1];
                return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                while (!app.hasRemaining()) {
                    if (!unwrap()) return -1;
                    SSLEngineResult.HandshakeStatus s = e.getHandshakeStatus();
                    if (s == SSLEngineResult.HandshakeStatus.NEED_TASK || s == SSLEngineResult.HandshakeStatus.NEED_WRAP) step(s);
                }
                int n = Math.min(len, app.remaining());
                app.get(b, off, n);
                return n;
            }

            /** So a buffered reader over this never waits for more than what is already here. */
            @Override
            public int available() { return app.remaining(); }
        };

        final OutputStream out = new OutputStream() {
            @Override
            public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                ByteBuffer src = ByteBuffer.wrap(b, off, len);
                while (src.hasRemaining()) if (wrap(src) == SSLEngineResult.Status.CLOSED) throw new IOException("closed");
            }
        };
    }

    // ------------------------------------------------------------------ HTTP/1.1

    private static Reply error(int status, String msg) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json");
        return new Reply(status, h, ("{\"error\":\"" + msg + "\"}\n").getBytes(StandardCharsets.UTF_8));
    }

    private void http(InputStream in, OutputStream out) throws IOException {
        while (true) {
            String line = readLine(in);
            if (line == null) return;
            if (line.isEmpty()) continue;
            String[] rl = line.split(" ");
            if (rl.length != 3 || !rl[2].startsWith("HTTP/1.")) return;
            Map<String, String> h = new java.util.HashMap<>();
            int count = 0;
            for (String l; (l = readLine(in)) != null && !l.isEmpty(); ) {
                int i = l.indexOf(':');
                if (i > 0) h.put(l.substring(0, i).trim().toLowerCase(Locale.ROOT), l.substring(i + 1).trim());
                if (++count > 100) return;
            }
            boolean keep = rl[2].equals("HTTP/1.1") && !"close".equalsIgnoreCase(h.get("connection"));
            int qm = rl[1].indexOf('?');
            String path = qm < 0 ? rl[1] : rl[1].substring(0, qm), query = qm < 0 ? null : rl[1].substring(qm + 1);
            boolean signIn = SignIn.mine(path);
            // Host names are public, so strangers will knock: say as little as possible, before reading a body.
            if (!signIn && !PATH.matcher(path).matches() || !rl[0].matches("POST|GET|DELETE|OPTIONS")) {
                write(out, error(404, "not found"), false);
                return;
            }
            if ("100-continue".equalsIgnoreCase(h.get("expect"))) out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            byte[] body = body(in, h);
            if (body == null) {
                write(out, error(413, "too large"), false);
                return;
            }
            Map<String, String> pass = new LinkedHashMap<>();
            for (String k : REQUEST_HEADERS) {
                String v = h.get(k.toLowerCase(Locale.ROOT));
                if (v != null && v.length() <= 1024) pass.put(k, v);
            }
            if (signIn) for (String k : SIGN_IN_HEADERS) {
                String v = h.get(k.toLowerCase(Locale.ROOT));
                if (v != null && v.length() <= 4096) pass.put(k, v);
            }
            boolean[] ok = {false};
            handler.handle(rl[0], path, query, pass, body, r -> {
                write(out, r, keep && r.status != 404);
                ok[0] = r.status != 404;
            });
            if (!keep || !ok[0]) return;
        }
    }

    private static void write(OutputStream out, Reply r, boolean keep) throws IOException {
        StringBuilder sb = new StringBuilder("HTTP/1.1 ").append(r.status).append(r.status < 400 ? " OK\r\n" : " Error\r\n");
        for (Map.Entry<String, String> e : r.headers.entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        sb.append("Content-Length: ").append(r.body.length).append("\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n")
                .append(r.headers.containsKey("Content-Security-Policy") ? "" : "Content-Security-Policy: sandbox; default-src 'none'\r\n")
                .append("Referrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\n")
                .append(keep ? "" : "Connection: close\r\n").append("\r\n");
        byte[] head = sb.toString().getBytes(StandardCharsets.UTF_8), all = Arrays.copyOf(head, head.length + r.body.length);
        System.arraycopy(r.body, 0, all, head.length, r.body.length);
        out.write(all, 0, all.length);
    }

    /** The request's body, or null when it is too large. */
    private static byte[] body(InputStream in, Map<String, String> h) throws IOException {
        String te = h.get("transfer-encoding");
        try {
            if (te == null) {
                String l = h.get("content-length");
                int n = l == null ? 0 : Integer.parseInt(l);
                if (n < 0) throw new IOException("bad length");
                return n > MAX_BODY ? null : readN(in, n);
            }
            if (h.containsKey("content-length") || !te.equalsIgnoreCase("chunked")) throw new IOException("bad body");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            while (true) {
                String line = need(readLine(in));
                int n = Integer.parseInt(line.split(";")[0].trim(), 16);
                if (n < 0) throw new IOException("bad chunk");
                if (n == 0) {
                    while (!need(readLine(in)).isEmpty()) { /* trailers */ }
                    return b.toByteArray();
                }
                if (b.size() + (long) n > MAX_BODY) return null;
                b.write(readN(in, n), 0, n);
                if (!need(readLine(in)).isEmpty()) throw new IOException("bad chunk");
            }
        } catch (NumberFormatException e) {
            throw new IOException("bad length");
        }
    }

    private static String need(String s) throws IOException {
        if (s == null) throw new EOFException();
        return s;
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        for (int off = 0, k; off < n; off += k) if ((k = in.read(b, off, n - off)) < 0) throw new EOFException();
        return b;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("header too long");
        }
        return c == -1 ? null : new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
