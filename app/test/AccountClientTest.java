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
 * The app's side of Thumbwire 2's sign-in (RelayClient.java), against a scripted stand-in for the
 * hosted relay's account protocol (the hosted relay itself is private). Plain Java with org.json:
 *   javac -cp json.jar -d out app/src/dev/phonebridge/app/bridge/{WebSocket,RelayClient}.java app/test/AccountClientTest.java
 *   java -cp out:json.jar AccountClientTest
 * Checks: the hello carries the key's attestation chain; the welcome's trust, account and link are
 * taken in; Sign in with Google (link_url, link_confirm, linked) and the phone's answer carrying its
 * own link secret; a newer phone signing in to the same account signs this one out ("moved"); and
 * a phone that's linked learns its account's link at every connect.
 */
public class AccountClientTest {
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
        BlockingQueue<String> events = new LinkedBlockingQueue<>();
        RelayClient rc = new RelayClient("ws://127.0.0.1:" + relay.port(), signer, 1, "2.0.0-test", (c, b, e) -> {});
        rc.accountListener = new RelayClient.AccountListener() {
            public void onLinkUrl(String url) { events.add("url " + url); }

            public void onLinkConfirm(String code, String account) { events.add("confirm " + code + " " + account); }

            public void onAccount(String account, String base, String token, boolean moved, String message) {
                events.add(account != null ? "linked " + account + " " + base + " " + token : "unlinked " + moved + " " + base + " " + message);
            }

            public void onWelcome(String account, String base, String token, boolean moved) {
                events.add("welcome " + account + " " + base + " " + token + " " + moved);
            }

            public void onLinkError(String message) { events.add("error " + message); }
        };
        rc.planListener = plan -> events.add("plan " + plan);
        rc.start();

        // The hello carries the attestation chain; the welcome's trust and (empty) account are taken in.
        JSONObject hello = relay.next();
        JSONArray ch = hello.optJSONArray("chain");
        check(ch != null && ch.length() == 2 && new String(Base64.getDecoder().decode(ch.getString(0)), StandardCharsets.UTF_8).equals("leaf"),
                "hello carries the key's attestation chain, leaf first");
        relay.send(new JSONObject().put("t", "welcome").put("id", "aaaaaaaaaaaaaaaa").put("base", "http://relay/p/aaaaaaaaaaaaaaaa")
                .put("trust", "verified"));
        check(take(events).startsWith("welcome  http://relay/p/aaaaaaaaaaaaaaaa  false"), "welcome passed on");
        waitConnected(rc);
        check("verified".equals(rc.trust) && rc.account.isEmpty(), "trust taken in: " + rc.trust);

        // Sign in with Google: the relay sends the page, then asks the phone to confirm.
        rc.startLink();
        check(relay.next().getString("t").equals("link_start"), "Sign in with Google asks the relay for a page");
        relay.send(new JSONObject().put("t", "link_url").put("url", "https://thumbwire.com/link?c=abc"));
        check(take(events).equals("url https://thumbwire.com/link?c=abc"), "sign-in page passed on");
        relay.send(new JSONObject().put("t", "link_confirm").put("code", "abc").put("account", "a•••@example.com"));
        check(take(events).equals("confirm abc a•••@example.com"), "confirmation asked on the phone");

        // The phone says yes, with its own link secret (it becomes the account's if the account has none).
        rc.answerLink("abc", true, "own-secret-0123456789");
        JSONObject ok = relay.next();
        check(ok.getString("t").equals("link_ok") && ok.getString("code").equals("abc") && ok.getString("token").equals("own-secret-0123456789"),
                "link_ok carries the code and the phone's link secret");
        relay.send(new JSONObject().put("t", "linked").put("account", "a•••@example.com")
                .put("base", "http://relay/p/bbbbbbbbbbbbbbbb").put("token", "account-secret-0123456789"));
        check(take(events).equals("linked a•••@example.com http://relay/p/bbbbbbbbbbbbbbbb account-secret-0123456789"),
                "linked: the account's link is passed on, to be taken over");
        check(rc.account.equals("a•••@example.com") && rc.base.equals("http://relay/p/bbbbbbbbbbbbbbbb"), "client now uses the account's link");

        // Saying no sends no secret.
        rc.answerLink("def", false, "own-secret-0123456789");
        JSONObject no = relay.next();
        check(no.getString("t").equals("link_no") && !no.has("token"), "link_no sends no secret");

        // A newer phone signed in to the account: this one is signed out.
        relay.send(new JSONObject().put("t", "unlinked").put("base", "http://relay/p/aaaaaaaaaaaaaaaa").put("moved", true)
                .put("msg", "Your Thumbwire account moved to a newer phone, so this phone was signed out."));
        String out = take(events);
        check(out.startsWith("unlinked true http://relay/p/aaaaaaaaaaaaaaaa") && out.contains("newer phone"), "signed out: " + out);
        check(rc.account.isEmpty() && rc.moved && rc.base.equals("http://relay/p/aaaaaaaaaaaaaaaa"), "client knows it was signed out");

        // Unlink from the phone.
        rc.unlink();
        check(relay.next().getString("t").equals("unlink"), "Unlink this phone tells the relay");

        // The relay tells the phone its plan whenever it changes; a plan this app doesn't know is ignored.
        relay.send(new JSONObject().put("t", "plan").put("plan", "plus"));
        check(take(events).equals("plan plus") && rc.plan.equals("plus"), "plan message: Plus passed on");
        relay.send(new JSONObject().put("t", "plan").put("plan", "gold"));
        relay.send(new JSONObject().put("t", "plan").put("plan", "ended"));
        check(take(events).equals("plan ended"), "unknown plan ignored, then Plus ended passed on");

        // Reconnecting while linked: the welcome brings the account's link.
        relay.drop();
        relay.next(); // the new hello
        relay.send(new JSONObject().put("t", "welcome").put("id", "aaaaaaaaaaaaaaaa").put("base", "http://relay/p/bbbbbbbbbbbbbbbb")
                .put("trust", "verified").put("account", "a•••@example.com").put("token", "account-secret-0123456789"));
        String w = take(events);
        check(w.equals("welcome a•••@example.com http://relay/p/bbbbbbbbbbbbbbbb account-secret-0123456789 false"), "welcome brings the account's link: " + w);

        // The welcome carries the plan too.
        relay.drop();
        relay.next();
        relay.send(new JSONObject().put("t", "welcome").put("id", "aaaaaaaaaaaaaaaa").put("base", "http://relay/p/bbbbbbbbbbbbbbbb")
                .put("trust", "verified").put("account", "a•••@example.com").put("token", "account-secret-0123456789").put("plan", "free"));
        take(events); // the welcome
        check(take(events).equals("plan free") && rc.plan.equals("free"), "welcome's plan passed on");

        rc.stop();
        System.out.println(failures == 0 ? "PASS" : "FAIL (" + failures + ")");
        System.exit(failures == 0 ? 0 : 1);
    }

    static String take(BlockingQueue<String> q) throws Exception {
        String s = q.poll(10, TimeUnit.SECONDS);
        if (s == null) throw new IllegalStateException("no event from the client");
        return s;
    }

    static void waitConnected(RelayClient rc) throws Exception {
        for (int i = 0; i < 100 && !rc.connected; i++) Thread.sleep(50);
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
