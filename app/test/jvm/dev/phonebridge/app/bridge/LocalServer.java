package dev.phonebridge.app.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Stands in for Thumbwire's own server on 127.0.0.1. Not Java's built-in HttpServer: with one connection
 * per request, as the app makes them, that one resets about one in 200 by itself (measured with no app code).
 */
public final class LocalServer {
    public interface Handler { Answer answer(String path, Map<String, String> headers, byte[] body) throws Exception; }

    public static final class Answer {
        final int status;
        final byte[] body;
        final Map<String, String> headers = new HashMap<>();
        public Answer(int status, byte[] body) { this.status = status; this.body = body; }
        public Answer with(String k, String v) { headers.put(k, v); return this; }
    }

    private final ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));

    public LocalServer(Handler h) throws IOException {
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Socket s = ss.accept();
                    Thread one = new Thread(() -> serve(s, h));
                    one.setDaemon(true);
                    one.start();
                }
            } catch (IOException stopped) {
            }
        });
        t.setDaemon(true);
        t.start();
    }

    public int port() { return ss.getLocalPort(); }

    public void stop() throws IOException { ss.close(); }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1 && c != '\n'; ) if (c != '\r') b.write(c);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void serve(Socket sock, Handler h) {
        try (Socket s = sock) {
            InputStream in = new java.io.BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            for (String first; !(first = line(in)).isEmpty(); ) {
                Map<String, String> hs = new HashMap<>();
                for (String l; !(l = line(in)).isEmpty(); ) hs.put(l.substring(0, l.indexOf(':')).trim().toLowerCase(), l.substring(l.indexOf(':') + 1).trim());
                byte[] body = in.readNBytes(Integer.parseInt(hs.getOrDefault("content-length", "0")));
                Answer a = h.answer(first.split(" ")[1], hs, body);
                StringBuilder sb = new StringBuilder("HTTP/1.1 " + a.status + " x\r\nContent-Length: " + a.body.length + "\r\n");
                a.headers.forEach((k, v) -> sb.append(k).append(": ").append(v).append("\r\n"));
                out.write(sb.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
                out.write(a.body);
                out.flush();
                if ("close".equalsIgnoreCase(hs.get("connection"))) return;
            }
        } catch (Exception gone) {
        }
    }
}
