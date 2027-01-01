package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Connections that are open and unused. On a phone one stays behind at each change between Wi-Fi and mobile
 * data; six of them used to hold up the next request for as long as a minute and a half.
 */
public final class OpenLinksTest {
    static void check(String name, boolean ok) { DropTest.check(name, ok); }

    static final String TOKEN = DropTest.TOKEN;

    static Socket open(int port) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        s.setSoTimeout(15000);
        return s;
    }

    /** One request on a connection that is kept; the answer's body, or null when the connection is gone. */
    static String post(Socket s, JSONObject m) {
        try {
            byte[] b = m.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream out = s.getOutputStream();
            out.write(("POST /" + TOKEN + "/mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: " + b.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(b);
            out.flush();
            InputStream in = s.getInputStream();
            StringBuilder head = new StringBuilder();
            for (int c; !head.toString().endsWith("\r\n\r\n"); head.append((char) c)) if ((c = in.read()) == -1) return null;
            int len = 0;
            for (String l : head.toString().split("\r\n")) if (l.toLowerCase().startsWith("content-length:")) len = Integer.parseInt(l.substring(15).trim());
            byte[] a = in.readNBytes(len);
            return a.length < len ? null : new String(a, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    static JSONObject ping() throws Exception { return new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "ping"); }

    static JSONObject tool(String name, String args) throws Exception {
        return new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call").put("params", new JSONObject().put("name", name).put("arguments", new JSONObject(args)));
    }

    static String said(String answer) throws Exception { return answer == null ? "" : FakePhone.text(new JSONObject(answer).getJSONObject("result")); }

    static McpServer server(FakePhone p, int port) throws Exception {
        McpServer m = new McpServer(port, TOKEN, p.tools);
        m.start();
        DropTest.waitFor(m::up, 5000);
        return m;
    }

    static FakePhone phone(FakePhone.Button b) throws Exception {
        FakePhone p = new FakePhone();
        FakePhone.Window w = p.add(new FakePhone.Window("Chat", "org.chat", 1, 0, 0, 1080, 2400).with(b));
        w.focused = true;
        b.tapped = () -> w.buttons.add(new FakePhone.Button("Sent " + b.taps, "android.widget.TextView", 40, 300, 400, 350));
        return p;
    }

    static FakePhone.Button send() { return new FakePhone.Button("Send", "android.widget.Button", 900, 2150, 1040, 2290); }

    /** What the phone looked like after many changes of network. */
    static void leftOpen() throws Exception {
        int port = DropTest.freePort();
        McpServer m = server(phone(send()), port);
        List<Socket> idle = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Socket s = open(port);
            if (post(s, ping()) != null) idle.add(s);
        }
        long t = System.nanoTime();
        String a;
        try (Socket s = open(port)) { a = post(s, tool("screen", "{}")); }
        long took = RelayClient.ms(System.nanoTime() - t);
        check("12 unused connections left open: the next request is answered at once (" + took + " ms)", idle.size() == 12 && said(a).contains("Send") && took < 5000);
        // Someone else's app on the phone may open as many as it likes.
        for (int i = 0; i < 100; i++) idle.add(open(port));
        check("a hundred more: only so many stay open (" + m.openNow() + ")", DropTest.waitFor(() -> m.openNow() <= McpServer.MAX_OPEN, 5000));
        try (Socket s = open(port)) { a = post(s, tool("screen", "{}")); }
        check("and a new request is still answered", said(a).contains("Send"));
        check("the one unused for longest went first", post(idle.get(0), ping()) == null && post(idle.get(idle.size() - 1), ping()) != null);
        for (Socket s : idle) s.close();
        check("closed ones are let go of", DropTest.waitFor(() -> m.openNow() == 0, 5000));
        m.shutdown();
    }

    /** Making room never cuts off an answer that is still being worked on. */
    static void underWay() throws Exception {
        int port = DropTest.freePort();
        FakePhone.Button b = send();
        McpServer m = server(phone(b), port);
        Socket busy = open(port);
        CompletableFuture<String> slow = CompletableFuture.supplyAsync(() -> { try { return post(busy, tool("wait", "{\"seconds\":3}")); } catch (Exception e) { return null; } });
        Thread.sleep(500);
        List<Socket> idle = new ArrayList<>();
        for (int i = 0; i < 100; i++) idle.add(open(port));
        check("an action under way keeps its connection when room is made", said(slow.get()).startsWith("Waited 3.0s"));
        for (Socket s : idle) s.close();
        busy.close();
        m.shutdown();
    }

    /** No more actions at once than before, and one that finds no place is not done, and says so. */
    static void places() throws Exception {
        int port = DropTest.freePort();
        FakePhone.Button b = send();
        McpServer m = server(phone(b), port);
        m.busyMs = 700;
        List<CompletableFuture<String>> waits = new ArrayList<>();
        for (int i = 0; i < McpServer.ACTIONS; i++)
            waits.add(CompletableFuture.supplyAsync(() -> { try (Socket s = open(port)) { return post(s, tool("wait", "{\"seconds\":5}")); } catch (Exception e) { return null; } }, r -> new Thread(r).start()));
        Thread.sleep(1000);
        try (Socket s = open(port)) {
            long t = System.nanoTime();
            check("six actions running: the connection itself still answers", post(s, ping()) != null && RelayClient.ms(System.nanoTime() - t) < 1000);
            t = System.nanoTime();
            String call = post(s, tool("call", "{\"action\":\"status\"}"));
            check("and calls don't wait for a place", call != null && !call.contains("NOT DONE") && RelayClient.ms(System.nanoTime() - t) < 700);
            String a = said(post(s, tool("tap", "{\"text\":\"Send\"}")));
            check("a seventh action is refused, undone: " + a, a.startsWith("NOT DONE: Thumbwire is still busy") && b.taps == 0);
            for (CompletableFuture<String> w : waits) w.get();
            a = said(post(s, tool("tap", "{\"text\":\"Send\"}")));
            check("once they are finished, it is done, once: " + a.split("\n")[0], a.startsWith("Tapped [") && b.taps == 1);
            m.busyMs = 10000;
            JSONArray one = new JSONArray();
            for (int i = 0; i < 8; i++) one.put(tool("screen", "{}"));
            check("places are given back every time", new JSONArray(post2(s, one)).length() == 8);
        }
        m.shutdown();
    }

    /** Several requests in one, as older clients send them. */
    static String post2(Socket s, JSONArray many) throws Exception {
        byte[] b = many.toString().getBytes(StandardCharsets.UTF_8);
        OutputStream out = s.getOutputStream();
        out.write(("POST /" + TOKEN + "/mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + b.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
        InputStream in = s.getInputStream();
        StringBuilder head = new StringBuilder();
        for (int c; !head.toString().endsWith("\r\n\r\n"); head.append((char) c)) if ((c = in.read()) == -1) return "[]";
        for (String l : head.toString().split("\r\n")) if (l.toLowerCase().startsWith("content-length:")) return new String(in.readNBytes(Integer.parseInt(l.substring(15).trim())), StandardCharsets.UTF_8);
        return "[]";
    }

    /** Through the relay, with the link dropping again and again: nothing stays behind inside the phone. */
    static void drops(String over) throws Exception {
        DropTest.Rig r = new DropTest.Rig();
        long worst = 0;
        boolean all = true;
        int most = 0;
        for (int i = 0; i < 10; i++) {
            int before = r.relay.count();
            long t = System.nanoTime();
            String a = FakeRelay.said(r.relay.tool("press_key", "{\"key\":\"back\"}"), 30000);
            worst = Math.max(worst, RelayClient.ms(System.nanoTime() - t));
            all &= a != null && !a.startsWith("NOT DONE");
            Thread.sleep(150);
            most = Math.max(most, r.server.openNow());
            r.relay.now.cut();
            all &= r.backAfter(before);
        }
        check(over + ", 10 drops: every action answered, the slowest after " + worst + " ms", all && worst < 6000);
        check(over + ": no connection stays open inside the phone (" + most + ")", most == 0);
        r.rc.stop();
        r.server.shutdown();
    }

    public static void main(String[] args) throws Exception {
        leftOpen();
        underWay();
        places();
        drops("ordinary link");
        DropTest.priv = true;
        DropTest.tlsKeys = DropTest.keys();
        drops("private link");
        System.out.println(DropTest.pass + " passed, " + DropTest.fail + " failed");
        System.exit(DropTest.fail == 0 ? 0 : 1);
    }
}
