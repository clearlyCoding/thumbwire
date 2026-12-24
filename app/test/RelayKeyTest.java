import dev.phonebridge.app.bridge.RelayClient;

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
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The app's side of Thumbwire 2's phone key check (RelayClient.java), against a scripted stand-in
 * for the hosted relay (the hosted relay itself is private). Plain Java with org.json:
 *   javac -cp json.jar -d out app/src/dev/phonebridge/app/bridge/{WebSocket,RelayClient}.java app/test/RelayKeyTest.java
 *   java -cp out:json.jar RelayKeyTest
 * Checks: the hello carries the key's attestation chain at every connect, the welcome's trust and
 * address are taken in, and messages the app doesn't know change nothing.
 */
public class RelayKeyTest {
    static int failures;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok: " : "FAIL: ") + what);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        FakeRelay relay = new FakeRelay();
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[][] chain = {"leaf".getBytes(StandardCharsets.UTF_8), "root".getBytes(StandardCharsets.UTF_8)};
        RelayClient.Signer signer = new RelayClient.Signer() {
            public byte[] publicKey() { return kp.getPublic().getEncoded(); }

            public byte[] sign(byte[] data) throws Exception {
                Signature s = Signature.getInstance("SHA256withECDSA");
                s.initSign(kp.getPrivate());
                s.update(data);
                return s.sign();
            }

            public byte[][] chain() { return chain; }
        };
        RelayClient rc = new RelayClient("ws://127.0.0.1:" + relay.port(), signer, 1, "2.0.0-test", (c, b, e) -> {});
        rc.start();

        // The hello carries the attestation chain; the welcome's address and trust are taken in.
        checkChain(relay.next(), "hello");
        relay.send(welcome("verified"));
        waitFor(() -> rc.connected);
        check("verified".equals(rc.trust), "trust taken in: " + rc.trust);
        check("http://relay/p/aaaaaaaaaaaaaaaa".equals(rc.base), "address taken in: " + rc.base);

        // Messages the app doesn't know (a newer or older relay's) change nothing and keep the connection.
        for (String t : new String[]{"plan", "link_url", "unlinked", "something_new"})
            relay.send(new JSONObject().put("t", t).put("base", "http://relay/p/bbbbbbbbbbbbbbbb").put("url", "https://example.com/"));
        check(relay.fromPhone.poll(1, TimeUnit.SECONDS) == null && rc.connected
                && "http://relay/p/aaaaaaaaaaaaaaaa".equals(rc.base), "unknown messages ignored");

        // Every connect is checked again, and the relay may judge the phone differently.
        relay.drop();
        checkChain(relay.next(), "the next hello");
        relay.send(welcome("unverified"));
        waitFor(() -> rc.connected && "unverified".equals(rc.trust));
        check(rc.connected && "unverified".equals(rc.trust), "trust taken in again after reconnecting: " + rc.trust);

        rc.stop();
        System.out.println(failures == 0 ? "PASS" : "FAIL (" + failures + ")");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void checkChain(JSONObject hello, String what) {
        JSONArray ch = hello.optJSONArray("chain");
        check(ch != null && ch.length() == 2 && new String(Base64.getDecoder().decode(ch.optString(0)), StandardCharsets.UTF_8).equals("leaf"),
                what + " carries the key's attestation chain, leaf first");
    }

    static JSONObject welcome(String trust) throws Exception {
        return new JSONObject().put("t", "welcome").put("id", "aaaaaaaaaaaaaaaa")
                .put("base", "http://relay/p/aaaaaaaaaaaaaaaa").put("trust", trust);
    }

    static void waitFor(java.util.function.BooleanSupplier done) throws Exception {
        for (int i = 0; i < 200 && !done.getAsBoolean(); i++) Thread.sleep(50);
    }

    /**
     * A WebSocket server just good enough to play the relay: sends the challenge, then lets the test
     * script every message. Frames from the client are masked; frames to it aren't.
     */
    static final class FakeRelay {
        final ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        final BlockingQueue<JSONObject> fromPhone = new LinkedBlockingQueue<>();
        volatile Socket sock;
        volatile OutputStream out;

        FakeRelay() throws IOException {
            Thread t = new Thread(() -> {
                while (true) {
                    try {
                        serve(server.accept());
                    } catch (Exception ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        int port() { return server.getLocalPort(); }

        void serve(Socket s) throws Exception {
            sock = s;
            InputStream in = new BufferedInputStream(s.getInputStream());
            String key = null;
            for (String line; !(line = readLine(in)).isEmpty(); ) {
                if (line.toLowerCase().startsWith("sec-websocket-key:")) key = line.substring(18).trim();
            }
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            out = s.getOutputStream();
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept
                    + "\r\nSec-WebSocket-Protocol: thumbwire-relay.v1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            send(new JSONObject().put("t", "challenge").put("nonce", "n0nce"));
            Thread r = new Thread(() -> {
                try {
                    while (true) {
                        String text = readFrame(in);
                        if (text == null) return;
                        fromPhone.add(new JSONObject(text));
                    }
                } catch (Exception ignored) {
                }
            });
            r.setDaemon(true);
            r.start();
        }

        JSONObject next() throws Exception {
            JSONObject m = fromPhone.poll(10, TimeUnit.SECONDS);
            if (m == null) throw new IllegalStateException("nothing from the phone");
            return m;
        }

        synchronized void send(JSONObject m) throws IOException {
            byte[] p = m.toString().getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream f = new ByteArrayOutputStream();
            f.write(0x81);
            if (p.length < 126) f.write(p.length);
            else {
                f.write(126);
                f.write(p.length >> 8);
                f.write(p.length);
            }
            f.write(p);
            out.write(f.toByteArray());
            out.flush();
        }

        void drop() throws IOException { sock.close(); }

        static String readLine(InputStream in) throws IOException {
            StringBuilder sb = new StringBuilder();
            for (int c; (c = in.read()) != -1 && c != '\n'; ) if (c != '\r') sb.append((char) c);
            return sb.toString();
        }

        /** The next text message, answering pings; null when the connection closes. */
        String readFrame(InputStream in) throws IOException {
            while (true) {
                int b0 = in.read(), b1 = in.read();
                if (b0 < 0 || b1 < 0) return null;
                long len = b1 & 0x7f;
                if (len == 126) len = (in.read() << 8) | in.read();
                else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | in.read();
                }
                byte[] mask = new byte[4];
                if ((b1 & 0x80) != 0) in.readNBytes(mask, 0, 4);
                byte[] p = in.readNBytes((int) len);
                for (int i = 0; i < p.length; i++) p[i] ^= mask[i % 4];
                int op = b0 & 0x0f;
                if (op == 8) return null;
                if (op == 1) return new String(p, StandardCharsets.UTF_8);
            }
        }
    }
}
