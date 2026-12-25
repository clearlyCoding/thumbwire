package dev.phonebridge.app.bridge;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A relay connection that goes silent (mobile data that stops passing anything, with no error) is
 * noticed after RelayClient.quietMs and made again; one with the relay's regular pings is kept.
 * A small stand-in relay plays both. Run from app/ (see run.sh).
 */
public class QuietLinkTest {
    static int failures;
    static final AtomicInteger connects = new AtomicInteger();
    static volatile boolean silent;
    static volatile long silentAt;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static void frame(OutputStream o, int op, byte[] b) throws Exception {
        byte[] f = new byte[b.length + 2]; // all under 126 bytes
        f[0] = (byte) (0x80 | op);
        f[1] = (byte) b.length;
        System.arraycopy(b, 0, f, 2, b.length);
        o.write(f);
        o.flush();
    }

    static void text(OutputStream o, String s) throws Exception { frame(o, 1, s.getBytes(StandardCharsets.UTF_8)); }

    /** One phone: handshake, challenge, welcome, then a ping every 100 ms until it goes silent. */
    static void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            OutputStream o = s.getOutputStream();
            StringBuilder h = new StringBuilder();
            while (!h.toString().endsWith("\r\n\r\n")) h.append((char) in.read());
            String key = h.toString().split("Sec-WebSocket-Key: ")[1].split("\r\n")[0];
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            o.write(("HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            text(o, "{\"t\":\"challenge\",\"nonce\":\"n\"}");
            in.read(); // the phone's hello has begun
            text(o, "{\"t\":\"welcome\",\"base\":\"https://relay.test/p/x\"}");
            int me = connects.incrementAndGet();
            while (!(silent && me == 1)) {
                frame(o, 9, new byte[0]);
                Thread.sleep(100);
            }
            silentAt = System.nanoTime();
            Thread.sleep(60000); // open, but nothing more: what a dead mobile link looks like
        } catch (Exception ignored) {
        }
    }

    static boolean waitFor(java.util.function.BooleanSupplier c, long ms) throws Exception {
        for (long end = System.currentTimeMillis() + ms; System.currentTimeMillis() < end; Thread.sleep(10)) if (c.getAsBoolean()) return true;
        return c.getAsBoolean();
    }

    public static void main(String[] args) throws Exception {
        // The relay pings every 25 s (relay/relay.go pingEvery): longer than that, or every connection would be cut.
        check("35 seconds in the app, 10 more than the relay's pings", RelayClient.QUIET_MS == 35000
                && new RelayClient("ws://127.0.0.1:1", null, 1, "t", null).quietMs == RelayClient.QUIET_MS);
        ServerSocket ss = new ServerSocket(0);
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Socket s = ss.accept();
                    Thread c = new Thread(() -> serve(s));
                    c.setDaemon(true);
                    c.start();
                }
            } catch (Exception ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        AtomicInteger downs = new AtomicInteger();
        String[] why = new String[1];
        long[] downAt = new long[1];
        RelayClient.Signer key = new RelayClient.Signer() {
            public byte[] publicKey() { return new byte[]{1}; }
            public byte[] sign(byte[] d) { return new byte[]{2}; }
        };
        RelayClient rc = new RelayClient("ws://127.0.0.1:" + ss.getLocalPort(), key, 1, "test", (up, base, error) -> {
            if (!up) {
                downAt[0] = System.nanoTime();
                why[0] = error;
                downs.incrementAndGet();
            }
        });
        rc.quietMs = 1000;
        rc.start();
        check("connects", waitFor(() -> rc.connected, 5000));
        Thread.sleep(3000);
        check("kept while pings arrive, three times longer than the limit", rc.connected && downs.get() == 0 && connects.get() == 1);
        silent = true;
        check("a silent connection is noticed", waitFor(() -> downs.get() == 1, 5000));
        long took = (downAt[0] - silentAt) / 1000000;
        check("at the limit, not later (" + took + " ms)", took > 700 && took < 2000);
        check("and it says so: " + why[0], why[0] != null && why[0].equals("nothing heard from the relay for 1 seconds, so the connection was dead"));
        check("then it connects again by itself", waitFor(() -> connects.get() == 2 && rc.connected, 8000));
        rc.stop();
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
