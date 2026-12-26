package dev.phonebridge.app.bridge;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A small WebSocket client (RFC 6455) for the relay: text and binary messages, ping/pong and close, over
 * TLS (wss) or, for testing on this computer, plain TCP (ws). Plain Java, so it runs in tests too.
 */
public final class WebSocket implements Closeable {
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /** The answer to a ping sent with ping(): the bytes it was sent with. */
    public interface PongListener { void onPong(byte[] payload); }

    /** raw is the plain connection under sock (the same one without TLS), for abort(). */
    private final Socket sock, raw;
    private final InputStream in;
    private final OutputStream out;
    private final int maxMessage;
    private final SecureRandom rnd = new SecureRandom();
    private final java.util.concurrent.locks.ReentrantLock writeLock = new java.util.concurrent.locks.ReentrantLock();
    /** System.nanoTime() when the frame going out now was begun, or 0 while none is. */
    private volatile long writingSince;
    private volatile boolean closed;
    public volatile PongListener onPong;
    /** System.nanoTime() when anything last arrived, part of a long message included. */
    public volatile long heardAt = System.nanoTime();
    /** The reason the other side gave when it closed the connection, if any. */
    public volatile String closeReason = "";

    private WebSocket(Socket sock, Socket raw, InputStream in, int maxMessage) throws IOException {
        this.sock = sock;
        this.raw = raw;
        this.in = in;
        this.out = sock.getOutputStream();
        this.maxMessage = maxMessage;
    }

    /** The Host header (and the name the relay signs for): host, plus the port when it isn't the default. */
    public static String hostHeader(URI uri) {
        boolean tls = "wss".equals(uri.getScheme());
        int port = uri.getPort();
        return uri.getHost() + (port > 0 && port != (tls ? 443 : 80) ? ":" + port : "");
    }

    public static WebSocket connect(URI uri, String subprotocol, String userAgent, int timeoutMs, int maxMessage) throws IOException {
        String scheme = uri.getScheme();
        boolean tls = "wss".equals(scheme);
        if (!tls && !"ws".equals(scheme)) throw new IOException("unsupported address " + uri);
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : (tls ? 443 : 80);
        Socket s = new Socket(), plain = s;
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            s.setSoTimeout(timeoutMs);
            if (tls) {
                SSLSocket ss = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(s, host, port, true);
                SSLParameters p = ss.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                ss.setSSLParameters(p);
                ss.startHandshake();
                // Android's verifier, checked explicitly: the certificate must be for this host.
                if (System.getProperty("java.vm.name", "").toLowerCase(Locale.ROOT).contains("dalvik")
                        && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ss.getSession())) {
                    ss.close();
                    throw new SSLPeerUnverifiedException("the relay's certificate isn't for " + host);
                }
                s = ss;
            }
            InputStream in = new BufferedInputStream(s.getInputStream(), 65536);
            byte[] keyBytes = new byte[16];
            new SecureRandom().nextBytes(keyBytes);
            String key = Base64.getEncoder().encodeToString(keyBytes);
            String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            String req = "GET " + path + " HTTP/1.1\r\nHost: " + hostHeader(uri) + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + key + "\r\nSec-WebSocket-Version: 13\r\n"
                    + (subprotocol != null ? "Sec-WebSocket-Protocol: " + subprotocol + "\r\n" : "")
                    + "User-Agent: " + userAgent + "\r\n\r\n";
            OutputStream o = s.getOutputStream();
            o.write(req.getBytes(StandardCharsets.UTF_8));
            o.flush();
            String status = readLine(in);
            String accept = null;
            for (String line; !(line = readLine(in)).isEmpty(); ) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase("Sec-WebSocket-Accept")) accept = line.substring(c + 1).trim();
            }
            if (!status.matches("HTTP/1\\.1 101\\b.*")) throw new IOException("the relay refused the connection: " + status);
            String want = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + GUID).getBytes(StandardCharsets.US_ASCII)));
            if (!want.equals(accept)) throw new IOException("the relay's answer wasn't a WebSocket");
            return new WebSocket(s, plain, in, maxMessage);
        } catch (IOException e) {
            s.close();
            throw e;
        } catch (Exception e) {
            s.close();
            throw new IOException(e.toString(), e);
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int n = 0; n < 8192; n++) {
            int c = in.read();
            if (c < 0) throw new EOFException("the relay closed the connection");
            if (c == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') sb.setLength(len - 1);
                return sb.toString();
            }
            sb.append((char) c);
        }
        throw new IOException("header line too long");
    }

    /** How long a read may wait before it fails (the relay pings every 25 seconds). */
    public void setReadTimeout(int ms) throws IOException { sock.setSoTimeout(ms); }

    /** The next text message, or null once the connection is closed. Answers pings by itself. */
    public String readText() throws IOException {
        Object m;
        do m = readMessage(); while (m instanceof byte[]);
        return (String) m;
    }

    /** The next message, a String (text) or a byte[] (binary), or null once the connection is closed. */
    public Object readMessage() throws IOException {
        ByteArrayOutputStream msg = null;
        int msgOp = 0;
        while (true) {
            int b0 = in.read(), b1 = in.read();
            if (b0 < 0 || b1 < 0) throw new EOFException("the relay closed the connection");
            heardAt = System.nanoTime();
            boolean fin = (b0 & 0x80) != 0;
            int op = b0 & 0x0f;
            long len = b1 & 0x7f;
            if (len == 126) len = ((long) readByte() << 8) | readByte();
            else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | readByte();
            }
            if (len < 0 || len > maxMessage) throw new IOException("message too large");
            byte[] mask = (b1 & 0x80) != 0 ? readN(4) : null;
            byte[] payload = readN((int) len);
            if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
            if (op >= 8) {
                if (op == 9) send(0xA, payload); // ping → pong
                else if (op == 0xA) {
                    PongListener l = onPong;
                    if (l != null) l.onPong(payload);
                }
                else if (op == 8) {
                    if (payload.length > 2) closeReason = new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
                    try {
                        send(0x8, payload.length >= 2 ? new byte[]{payload[0], payload[1]} : new byte[0]);
                    } catch (IOException ignored) {
                    }
                    close();
                    return null;
                }
                continue;
            }
            if (op != 0) {
                msgOp = op;
                msg = new ByteArrayOutputStream();
            }
            if (msg == null) throw new IOException("bad frame sequence");
            msg.write(payload);
            if (msg.size() > maxMessage) throw new IOException("message too large");
            if (fin) {
                if (msgOp == 1) return new String(msg.toByteArray(), StandardCharsets.UTF_8);
                if (msgOp == 2) return msg.toByteArray();
                msg = null;
            }
        }
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("the relay closed the connection");
        return b;
    }

    private byte[] readN(int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new EOFException("the relay closed the connection");
            off += r;
            heardAt = System.nanoTime();
        }
        return b;
    }

    public void sendText(String s) throws IOException { send(0x1, s.getBytes(StandardCharsets.UTF_8)); }

    /**
     * Asks the other side for a sign of life; it answers with the same bytes (at most 125), after
     * everything sent before the ping. So the answer also proves that all of that arrived.
     */
    public void ping(byte[] payload) throws IOException { send(0x9, payload); }

    /**
     * The same, but never waits: false, with nothing sent, while another frame is going out. On a
     * dead link that frame can hold everything behind it up for many minutes.
     */
    public boolean pingIfFree(byte[] payload) throws IOException {
        if (!writeLock.tryLock()) return false;
        try {
            send(0x9, payload);
            return true;
        } finally {
            writeLock.unlock();
        }
    }

    public long writingSince() { return writingSince; }

    public void sendBinary(byte[] b) throws IOException { send(0x2, b); }

    /** One frame; a client masks everything it sends. Safe to call from several threads. */
    private void send(int op, byte[] data) throws IOException {
        if (closed && op != 0x8) throw new IOException("connection closed");
        ByteArrayOutputStream f = new ByteArrayOutputStream(data.length + 14);
        f.write(0x80 | op);
        int n = data.length;
        if (n < 126) f.write(0x80 | n);
        else if (n < 65536) {
            f.write(0x80 | 126);
            f.write(n >>> 8);
            f.write(n);
        } else {
            f.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) f.write((int) ((long) n >>> (8 * i)));
        }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        f.write(mask, 0, 4);
        byte[] masked = new byte[n];
        for (int i = 0; i < n; i++) masked[i] = (byte) (data[i] ^ mask[i & 3]);
        f.write(masked, 0, n);
        writeLock.lock();
        try {
            writingSince = Math.max(1, System.nanoTime());
            out.write(f.toByteArray());
            out.flush();
        } finally {
            writingSince = 0;
            writeLock.unlock();
        }
    }

    public boolean isClosed() { return closed; }

    /**
     * Drops the connection without saying goodbye: for a dead link, where a TLS goodbye could wait
     * behind an answer that will never get out. Reads and writes in progress fail at once.
     */
    public void abort() {
        closed = true;
        try {
            raw.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            sock.close();
        } catch (IOException ignored) {
        }
    }
}
