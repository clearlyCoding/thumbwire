package dev.phonebridge.app.adb;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLSocket;

/**
 * A client connection to adbd: Wireless debugging (CNXN -> STLS -> TLS 1.3 with our
 * certificate) or legacy TCP (RSA token auth). Multiplexes many streams over one socket.
 */
public final class AdbConnection implements Closeable {
    static final int A_SYNC = 0x434e5953, A_CNXN = 0x4e584e43, A_AUTH = 0x48545541, A_OPEN = 0x4e45504f,
            A_OKAY = 0x59414b4f, A_CLSE = 0x45534c43, A_WRTE = 0x45545257, A_STLS = 0x534c5453;
    static final int VERSION = 0x01000001, STLS_VERSION = 0x01000000;
    static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;

    public static class AuthRequired extends IOException {
        public AuthRequired(String m) { super(m); }
    }

    public final String host;
    public final int port;
    public final boolean tls;
    public String banner = "";
    public final Set<String> features = new HashSet<>();
    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private int maxData = 256 * 1024;
    private final Map<Integer, Stream> streams = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile boolean closed;
    private Thread reader;

    private AdbConnection(String host, int port, boolean tls, Socket s, InputStream in, OutputStream out) {
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.socket = s;
        this.in = in;
        this.out = out;
    }

    /**
     * Connect and authenticate. allowPrompt: on a legacy port with an unknown key, send our
     * public key so the phone shows "Allow USB debugging?" and wait up to promptWaitMs for the tap;
     * otherwise give up with AuthRequired (never showing the dialog).
     */
    public static AdbConnection connect(String host, int port, AdbKey key, boolean allowPrompt, long promptWaitMs)
            throws Exception {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 8000);
        s.setTcpNoDelay(true);
        s.setSoTimeout(15000);
        InputStream in = s.getInputStream();
        OutputStream out = s.getOutputStream();
        writePacket(out, A_CNXN, VERSION, 1024 * 1024,
                "host::features=shell_v2,cmd,stat_v2,ls_v2,fixed_push_mkdir,apex\0".getBytes(StandardCharsets.US_ASCII));
        Packet p = readPacket(in);
        boolean tls = false;
        Socket active = s;
        if (p.cmd == A_STLS) {
            writePacket(out, A_STLS, STLS_VERSION, 0, new byte[0]);
            SSLSocket t = (SSLSocket) key.sslContext().getSocketFactory().createSocket(s, host, port, true);
            t.setUseClientMode(true);
            t.setEnabledProtocols(new String[]{"TLSv1.3"});
            t.setSoTimeout(15000);
            try {
                t.startHandshake();
            } catch (IOException e) {
                s.close();
                throw new AuthRequired("this phone has not paired with Thumbwire (" + e.getMessage() + ")");
            }
            in = t.getInputStream();
            out = t.getOutputStream();
            active = t;
            tls = true;
            try {
                p = readPacket(in);
            } catch (IOException e) {
                active.close();
                throw new AuthRequired("the phone rejected our key (not paired, or the pairing was removed)");
            }
        }
        boolean signed = false;
        long deadline = 0;
        while (p.cmd == A_AUTH) {
            if (p.arg0 != AUTH_TOKEN) throw new IOException("unexpected AUTH type " + p.arg0);
            if (!signed) {
                writePacket(out, A_AUTH, AUTH_SIGNATURE, 0, key.signToken(p.data));
                signed = true;
            } else {
                if (!allowPrompt) {
                    active.close();
                    throw new AuthRequired("the phone does not know this key yet (needs 'Allow USB debugging?')");
                }
                writePacket(out, A_AUTH, AUTH_RSAPUBLICKEY, 0, (key.publicKeyString() + "\0").getBytes(StandardCharsets.US_ASCII));
                deadline = System.currentTimeMillis() + promptWaitMs;
                active.setSoTimeout((int) Math.max(1000, promptWaitMs));
            }
            try {
                p = readPacket(in);
            } catch (IOException e) {
                active.close();
                if (deadline > 0) throw new AuthRequired("'Allow USB debugging?' was not accepted in time");
                throw e;
            }
        }
        if (p.cmd != A_CNXN) {
            active.close();
            throw new IOException(String.format("unexpected reply 0x%08x", p.cmd));
        }
        active.setSoTimeout(0);
        AdbConnection c = new AdbConnection(host, port, tls, active, in, out);
        c.maxData = Math.max(4096, Math.min(p.arg1, 1024 * 1024));
        c.banner = new String(p.data, StandardCharsets.UTF_8).replace("\0", "");
        int f = c.banner.indexOf("features=");
        if (f >= 0) {
            String rest = c.banner.substring(f + 9);
            int semi = rest.indexOf(';');
            c.features.addAll(Arrays.asList((semi >= 0 ? rest.substring(0, semi) : rest).split(",")));
        }
        c.startReader();
        return c;
    }

    public boolean isAlive() {
        return !closed && reader != null && reader.isAlive();
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        for (Stream s : streams.values()) s.onClose();
        streams.clear();
    }

    // ------------------------------------------------------------------ packets

    static final class Packet {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private static void writePacket(OutputStream out, int cmd, int a0, int a1, byte[] data) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (byte x : data) sum += x & 0xff;
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(~cmd);
        b.put(data);
        synchronized (out) {
            out.write(b.array());
            out.flush();
        }
    }

    private static Packet readPacket(InputStream in) throws IOException {
        byte[] h = new byte[24];
        new DataInputStream(in).readFully(h);
        ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Packet p = new Packet();
        p.cmd = b.getInt();
        p.arg0 = b.getInt();
        p.arg1 = b.getInt();
        int len = b.getInt();
        b.getInt();
        int magic = b.getInt();
        if (magic != ~p.cmd) throw new IOException("bad adb packet");
        if (len < 0 || len > 16 * 1024 * 1024) throw new IOException("bad adb packet length");
        p.data = new byte[len];
        new DataInputStream(in).readFully(p.data);
        return p;
    }

    private void send(int cmd, int a0, int a1, byte[] data) throws IOException {
        if (closed) throw new IOException("adb connection closed");
        try {
            writePacket(out, cmd, a0, a1, data);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    private void startReader() {
        reader = new Thread(() -> {
            try {
                while (!closed) {
                    Packet p = readPacket(in);
                    Stream s = streams.get(p.arg1);
                    switch (p.cmd) {
                        case A_OKAY:
                            if (s != null) s.onOkay(p.arg0);
                            break;
                        case A_WRTE:
                            if (s != null) {
                                s.onData(p.data);
                                send(A_OKAY, s.localId, p.arg0, new byte[0]);
                            }
                            break;
                        case A_CLSE:
                            if (s != null) {
                                streams.remove(s.localId);
                                s.onClose();
                            }
                            break;
                        default:
                            break;
                    }
                }
            } catch (IOException e) {
                // connection dropped
            } finally {
                close();
            }
        }, "adb-reader-" + port);
        reader.setDaemon(true);
        reader.start();
    }

    // ------------------------------------------------------------------ streams

    private static final byte[] EOF = new byte[0];

    public final class Stream implements Closeable {
        final int localId;
        volatile int remoteId;
        final LinkedBlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
        final Semaphore canWrite = new Semaphore(0);
        final Semaphore opened = new Semaphore(0);
        volatile boolean remoteClosed;

        Stream(int id) { this.localId = id; }

        void onOkay(int remote) {
            if (remoteId == 0) {
                remoteId = remote;
                opened.release();
            }
            canWrite.release();
        }

        void onData(byte[] d) { incoming.add(d); }

        void onClose() {
            remoteClosed = true;
            incoming.add(EOF);
            opened.release();
            canWrite.release(1000);
        }

        public void write(byte[] data) throws IOException {
            int off = 0;
            while (off < data.length) {
                int n = Math.min(maxData, data.length - off);
                try {
                    if (!canWrite.tryAcquire(60, TimeUnit.SECONDS)) throw new IOException("adb write timed out");
                } catch (InterruptedException e) {
                    throw new IOException("interrupted");
                }
                if (remoteClosed) throw new EOFException("stream closed");
                send(A_WRTE, localId, remoteId, Arrays.copyOfRange(data, off, off + n));
                off += n;
            }
        }

        /** Next chunk, or null at end of stream; throws on timeout. */
        public byte[] read(long timeoutMs) throws IOException {
            try {
                byte[] d = incoming.poll(timeoutMs, TimeUnit.MILLISECONDS);
                if (d == null) throw new IOException("timed out waiting for the phone");
                if (d == EOF) {
                    incoming.add(EOF);
                    return null;
                }
                return d;
            } catch (InterruptedException e) {
                throw new IOException("interrupted");
            }
        }

        public byte[] readAll(long timeoutMs) throws IOException {
            long end = System.currentTimeMillis() + timeoutMs;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] d;
            while ((d = read(Math.max(1, end - System.currentTimeMillis()))) != null) o.write(d, 0, d.length);
            return o.toByteArray();
        }

        @Override
        public void close() {
            if (!remoteClosed && remoteId != 0) {
                try {
                    send(A_CLSE, localId, remoteId, new byte[0]);
                } catch (IOException ignored) {
                }
            }
            streams.remove(localId);
        }
    }

    public Stream open(String service, long timeoutMs) throws IOException {
        int id = nextId.getAndIncrement();
        Stream s = new Stream(id);
        streams.put(id, s);
        send(A_OPEN, id, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
        try {
            if (!s.opened.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) {
                streams.remove(id);
                throw new IOException("the phone did not open " + service.split(":")[0]);
            }
        } catch (InterruptedException e) {
            throw new IOException("interrupted");
        }
        if (s.remoteClosed && s.remoteId == 0) throw new IOException("the phone refused " + service.split(":")[0]);
        return s;
    }

    // ------------------------------------------------------------------ services

    public static final class ShellResult {
        public final String out, err;
        public final int code;
        ShellResult(String out, String err, int code) { this.out = out; this.err = err; this.code = code; }
        public String text() {
            String e = err == null ? "" : err.trim();
            return e.isEmpty() ? out : (out.endsWith("\n") || out.isEmpty() ? out : out + "\n") + e;
        }
    }

    /** Run a shell command; uses the v2 protocol (separate stderr, exit code) when available. */
    public ShellResult shell(String cmd, long timeoutMs) throws IOException {
        if (!features.contains("shell_v2")) {
            byte[] raw = exec(cmd + " 2>&1", timeoutMs);
            return new ShellResult(new String(raw, StandardCharsets.UTF_8), "", 0);
        }
        try (Stream s = open("shell,v2,raw:" + cmd, Math.min(timeoutMs, 20000))) {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream(), stderr = new ByteArrayOutputStream();
            int code = -1;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            long end = System.currentTimeMillis() + timeoutMs;
            byte[] d;
            while ((d = s.read(Math.max(1, end - System.currentTimeMillis()))) != null) {
                buf.write(d, 0, d.length);
                byte[] all = buf.toByteArray();
                int pos = 0;
                while (all.length - pos >= 5) {
                    int id = all[pos] & 0xff;
                    int len = ByteBuffer.wrap(all, pos + 1, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    if (all.length - pos - 5 < len) break;
                    if (id == 1) stdout.write(all, pos + 5, len);
                    else if (id == 2) stderr.write(all, pos + 5, len);
                    else if (id == 3 && len >= 1) code = all[pos + 5] & 0xff;
                    pos += 5 + len;
                }
                buf.reset();
                buf.write(all, pos, all.length - pos);
                if (code >= 0) break;
            }
            return new ShellResult(stdout.toString("UTF-8"), stderr.toString("UTF-8"), code < 0 ? 0 : code);
        }
    }

    /** Raw, binary-safe output of a command (e.g. screencap -p). */
    public byte[] exec(String cmd, long timeoutMs) throws IOException {
        try (Stream s = open("exec:" + cmd, Math.min(timeoutMs, 20000))) {
            return s.readAll(timeoutMs);
        }
    }

    /** Stream bytes into a command's stdin and return its output (e.g. pm install, cat > file). */
    public String execWithInput(String cmd, byte[] input, long timeoutMs) throws IOException {
        try (Stream s = open("exec:" + cmd, 20000)) {
            s.write(input);
            return new String(s.readAll(timeoutMs), StandardCharsets.UTF_8);
        }
    }

    /** `adb usb`: adbd restarts without its legacy TCP port (closes the stable port). */
    public String usb() throws IOException {
        try (Stream s = open("usb:", 15000)) {
            return new String(s.readAll(15000), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "restart requested (" + e.getMessage() + ")";
        }
    }

    /** `adb tcpip PORT`: adbd restarts listening on a legacy TCP port. */
    public String tcpip(int p) throws IOException {
        try (Stream s = open("tcpip:" + p, 15000)) {
            return new String(s.readAll(15000), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "restart requested (" + e.getMessage() + ")";
        }
    }
}
