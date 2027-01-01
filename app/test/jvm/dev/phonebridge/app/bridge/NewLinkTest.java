package dev.phonebridge.app.bridge;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * "New link (the old one stops working)": the old link really stops at once, the new one works at
 * once, and stopping the relay connection never closes it on the calling (main) thread, which on
 * Android crashed the app. Run from app/ (see run.sh).
 */
public class NewLinkTest {
    static int failures;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static int freePort() throws Exception { return DropTest.freePort(); }

    /** One HTTP/1.1 keep-alive GET on an open socket; returns the status code, or -1 if the connection is gone. */
    static int get(Socket s, String path) {
        try {
            OutputStream out = s.getOutputStream();
            out.write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            StringBuilder head = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                head.append((char) c);
                if (head.toString().endsWith("\r\n\r\n")) break;
            }
            if (head.length() == 0 || !head.toString().startsWith("HTTP/1.1 ")) return -1;
            int len = 0;
            for (String line : head.toString().split("\r\n"))
                if (line.toLowerCase().startsWith("content-length:")) len = Integer.parseInt(line.substring(15).trim());
            for (int i = 0; i < len; i++) if (in.read() == -1) return -1;
            return Integer.parseInt(head.substring(9, 12));
        } catch (Exception e) {
            return -1;
        }
    }

    static Socket open(int port) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        s.setSoTimeout(5000);
        return s;
    }

    static McpServer start(int port, String token) throws Exception {
        McpServer m = new McpServer(port, token, null);
        m.start();
        for (int i = 0; i < 200; i++) {
            if (!m.up()) { Thread.sleep(20); continue; } // the server before it may still be letting go of the port
            try (Socket s = new Socket("127.0.0.1", port)) {
                return m;
            } catch (Exception e) {
                Thread.sleep(20);
            }
        }
        throw new IllegalStateException("server didn't start");
    }

    public static void main(String[] args) throws Exception {
        // 1. The old link stops at once, even on a connection that was kept open.
        // A GET on /<link>/mcp answers 405 when the link is right and 404 when it isn't.
        int port = freePort();
        String oldLink = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String newLink = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        McpServer first = start(port, oldLink);
        Socket kept = open(port);
        check("old link works before the change", get(kept, "/" + oldLink + "/mcp") == 405);
        check("same connection kept open for a second request", get(kept, "/" + oldLink + "/mcp") == 405);
        first.shutdown();
        McpServer second = start(port, newLink);
        check("kept-open connection no longer answers with the old link", get(kept, "/" + oldLink + "/mcp") == -1);
        kept.close();
        try (Socket s = open(port)) {
            check("old link refused on a new connection", get(s, "/" + oldLink + "/mcp") == 404);
        }
        try (Socket s = open(port)) {
            check("new link works at once", get(s, "/" + newLink + "/mcp") == 405);
        }
        // A connection opened to the new server stays usable (shutdown of the old one didn't touch it).
        try (Socket s = open(port)) {
            check("new link, first request", get(s, "/" + newLink + "/mcp") == 405);
            check("new link, same connection again", get(s, "/" + newLink + "/mcp") == 405);
        }
        second.shutdown();
        try (Socket s = open(port)) {
            check("nothing answers after the last shutdown", get(s, "/" + newLink + "/mcp") == -1);
        } catch (Exception e) {
            check("nothing answers after the last shutdown", true);
        }

        // 2. stop() hands the close of the relay connection to another thread, never doing it inline.
        try (ServerSocket ss = new ServerSocket(0)) {
            Socket client = new Socket("127.0.0.1", ss.getLocalPort());
            Socket peer = ss.accept();
            Constructor<WebSocket> ctor = WebSocket.class.getDeclaredConstructor(Socket.class, Socket.class, InputStream.class, int.class);
            ctor.setAccessible(true);
            WebSocket ws = ctor.newInstance(client, client, client.getInputStream(), 1 << 20);
            RelayClient rc = new RelayClient("ws://127.0.0.1:1", null, 1, "test", null);
            Field f = RelayClient.class.getDeclaredField("ws");
            f.setAccessible(true);
            f.set(rc, ws);
            List<Runnable> handed = new ArrayList<>();
            java.util.function.Consumer<Runnable> real = RelayClient.closer;
            RelayClient.closer = handed::add;
            Thread caller = Thread.currentThread();
            rc.stop();
            check("stop() returned without closing the connection on its own thread", !client.isClosed());
            check("stop() handed the close off", handed.size() == 1);
            f.set(rc, ws);
            rc.reconnectNow();
            check("reconnectNow() hands its close off too", handed.size() == 2 && !client.isClosed());
            RelayClient.closer = real;
            // The real closer runs on another thread and does close the connection.
            final Thread[] ranOn = new Thread[1];
            RelayClient.closer = r -> real.accept(() -> {
                ranOn[0] = Thread.currentThread();
                r.run();
            });
            WebSocket ws2 = ctor.newInstance(client, client, client.getInputStream(), 1 << 20);
            f.set(rc, ws2);
            rc.stop();
            for (int i = 0; i < 100 && !client.isClosed(); i++) Thread.sleep(10);
            check("the handed-off close really closes the connection", client.isClosed());
            check("and it ran on another thread", ranOn[0] != null && ranOn[0] != caller);
            RelayClient.closer = real;
            peer.close();
        }

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
