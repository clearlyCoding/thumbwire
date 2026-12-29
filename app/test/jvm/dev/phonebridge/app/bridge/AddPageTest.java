package dev.phonebridge.app.bridge;

import android.net.Uri;

import java.net.URI;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.Map;

/** The link that opens Claude's form filled in: right page, right names, and the person's link arrives unchanged. */
public class AddPageTest {
    static int failures;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static Map<String, String> query(String url) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        for (String p : new URI(url).getRawQuery().split("&")) {
            String[] kv = p.split("=", 2);
            // As a web page reads it, where "+" is a space...
            m.put(kv[0], URLDecoder.decode(kv[1], "UTF-8"));
        }
        return m;
    }

    public static void main(String[] args) throws Exception {
        String priv = "https://abc123.phone.example.com/" + "s".repeat(48) + "/mcp";
        String old = "https://relay.example.com/p/abc123/" + "t".repeat(48) + "/mcp";
        for (String link : new String[]{priv, old}) {
            String page = AddPage.claudeFilled(AddPage.NAME, link);
            URI u = new URI(page);
            Map<String, String> q = query(page);
            check("it opens Claude's connectors page over https", u.getScheme().equals("https") && u.getHost().equals("claude.ai")
                    && u.getPath().equals("/customize/connectors") && u.getFragment() == null);
            check("exactly the three values Claude documents", q.keySet().toString().equals("[modal, connectorName, connectorUrl]")
                    && q.get("modal").equals("add-custom-connector"));
            check("the name and the link arrive unchanged", q.get("connectorName").equals("Thumbwire") && q.get("connectorUrl").equals(link));
            check("the link is encoded, not loose in the address", !page.contains(link) && page.endsWith("%2Fmcp"));
            check("Android reads the same values", link.equals(Uri.parse(page).getQueryParameter("connectorUrl")));
        }
        String two = AddPage.claudeFilled(AddPage.NAME_PRIVATE, priv);
        check("a space in the name is a space on either reading", !two.contains("+") && two.contains("connectorName=Thumbwire%20Private&")
                && query(two).get("connectorName").equals("Thumbwire Private"));
        String odd = "https://a.example.com/x&modal=other#y?z=1+2%2F/mcp";
        Map<String, String> q = query(AddPage.claudeFilled("T", odd));
        check("odd characters can't add or change a value", q.size() == 3 && q.get("modal").equals("add-custom-connector") && q.get("connectorUrl").equals(odd));
        check("no link yet: the plain page", AddPage.claudeFilled("T", null).equals(AddPage.CLAUDE) && AddPage.claudeFilled("T", "").equals(AddPage.CLAUDE));
        check("only an https link goes in", AddPage.claudeFilled("T", "http://a.example.com/mcp").equals(AddPage.CLAUDE));
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
