package dev.phonebridge.app.bridge;

import java.net.Socket;

/**
 * Moving from the older link (the relay can read it) to the private one: both work until Claude
 * uses the private one, then only that; and which link the app shows when. Run from app/ (see run.sh).
 */
public class PrivateLinkTest {
    static int failures;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static int get(int port, String secret) throws Exception {
        try (Socket s = NewLinkTest.open(port)) {
            return NewLinkTest.get(s, "/" + secret + "/mcp");
        }
    }

    static int list(int port, String secret) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL("http://127.0.0.1:" + port + "/" + secret + "/mcp").openConnection();
        c.setDoOutput(true);
        c.getOutputStream().write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}".getBytes());
        return c.getResponseCode();
    }

    public static void main(String[] args) throws Exception {
        String old = "a".repeat(48), priv = "b".repeat(48);
        int port = NewLinkTest.freePort();
        McpServer m = new McpServer(port, old, priv, true, null);
        m.start();
        for (int i = 0; i < 100; i++) {
            try (Socket s = new Socket("127.0.0.1", port)) {
                break;
            } catch (Exception e) {
                Thread.sleep(20);
            }
        }
        int[] seen = new int[2];
        McpServer.onToolsListed = () -> seen[0]++;
        McpServer.onPrivateToolsListed = () -> {
            seen[1]++;
            m.refuseOldLink();
        };
        check("the older link works while Claude hasn't used the private one", get(port, old) == 405);
        check("so does the private one", get(port, priv) == 405);
        check("a wrong link doesn't", get(port, "c".repeat(48)) == 404);
        list(port, old);
        check("Claude listing tools through the older link changes nothing", seen[0] == 1 && seen[1] == 0 && get(port, old) == 405);
        list(port, priv);
        check("Claude listing tools through the private link is noticed as that", seen[0] == 1 && seen[1] == 1);
        check("from then on the older link is refused", get(port, old) == 404);
        check("and the private one still works", get(port, priv) == 405);
        String log = m.requestLogText();
        check("neither secret is in the logs", !log.contains(old) && !log.contains(priv) && log.contains("<private>"));
        m.shutdown();
        McpServer again = NewLinkTest.start(port, old);
        again.shutdown();
        McpServer.onToolsListed = McpServer.onPrivateToolsListed = null;

        String pb = "https://x.phone.test", ob = "https://relay.test/p/x", pu = pb + "/" + priv + "/mcp", ou = ob + "/" + old + "/mcp";
        check("ready: the private link", pu.equals(LinkChoice.link(pb, priv, true, false, ob, old, false, 0)));
        check("setting up, still on its way: wait", LinkChoice.link(null, priv, true, false, ob, old, false, 5_000) == null);
        check("setting up, it takes too long: the older link", ou.equals(LinkChoice.link(null, priv, true, false, ob, old, false, 90_000)));
        check("setting up, the relay said no: the older link at once", ou.equals(LinkChoice.link(null, priv, false, false, ob, old, false, 0)));
        check("already connected: the older link stays shown until the private one is ready", ou.equals(LinkChoice.link(null, priv, true, false, ob, old, true, 0)));
        check("once the private link was used, never back to the older one", LinkChoice.link(null, priv, false, true, ob, old, true, 1 << 30) == null);
        check("a relay without private links: the older link", ou.equals(LinkChoice.link(null, priv, false, false, ob, old, false, 0)));

        Assistant cl = Assistant.CLAUDE, gp = Assistant.CHATGPT;
        check("Claude moves, nobody else there: nobody is cut off", LinkChoice.leftBehind(true, "claude", cl).isEmpty());
        check("Claude moves, ChatGPT was on the older link", LinkChoice.leftBehind(true, "claude chatgpt", cl).equals("chatgpt"));
        check("ChatGPT is added with the private link, Claude was on the older one", LinkChoice.leftBehind(true, "claude", gp).equals("claude"));
        check("the same on a phone that never noted who used it", LinkChoice.leftBehind(true, "", gp).equals("claude"));
        check("a phone new to both: nobody is cut off", LinkChoice.leftBehind(false, "", gp).isEmpty());
        check("each user of the older link is noted once", LinkChoice.withUser(LinkChoice.withUser(LinkChoice.withUser("", cl), gp), cl).equals("claude chatgpt"));
        System.out.println(failures == 0 ? "PASS all" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
