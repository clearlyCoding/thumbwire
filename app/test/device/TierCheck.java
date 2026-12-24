import dev.phonebridge.app.bridge.Tiers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks one running Thumbwire against one subscription level, over its MCP address:
 *   java TierCheck <mcp-url> lite-build|full-free|full-plus
 *
 * lite-build: Thumbwire Lite (Google Play). full-free: the full app without Plus. full-plus: the full
 * app with Plus. For each level it checks what Claude is offered (tools/list), that every Lite
 * request works, and the fail tests: every request that Plus allows must be refused in lite-build
 * and full-free, with the right wording, and must not be refused in full-plus.
 *
 * The requests are chosen to change nothing on the phone: reads, a tap and typing on text that
 * isn't on screen, made-up placeholders, a short wait. open_app opens Clock; press_key presses Home
 * (full-plus only, as the refused calls never run). "Plus allows" means only "not refused": files
 * fails without All files access, and the typing tools answer "not found" for their made-up targets.
 */
public class TierCheck {
    static String url, session;
    static int id, pass, fail;
    static final List<String> failures = new ArrayList<>();

    public static void main(String[] a) throws Exception {
        if (a.length != 2 || !a[1].matches("lite-build|full-free|full-plus")) {
            System.err.println("usage: TierCheck <mcp-url> lite-build|full-free|full-plus");
            System.exit(2);
        }
        url = a[0];
        String level = a[1];
        boolean plus = level.equals("full-plus"), liteBuild = level.equals("lite-build");
        System.out.println("== " + level + " at " + url.replaceAll("/[^/]+/mcp$", "/<token>/mcp"));

        JSONObject init = rpc("initialize", new JSONObject().put("protocolVersion", "2025-06-18")
                .put("capabilities", new JSONObject()).put("clientInfo", new JSONObject().put("name", "tier-check").put("version", "1")));
        check("initialize answers", init.has("result"), init.toString());
        String instructions = init.optJSONObject("result") == null ? "" : init.getJSONObject("result").optString("instructions");

        // What Claude is offered.
        JSONArray tools = rpc("tools/list", new JSONObject()).getJSONObject("result").getJSONArray("tools");
        Set<String> offered = new TreeSet<>(Tiers.names(tools)), want = new TreeSet<>();
        for (Map.Entry<String, Tiers.Tier> e : Tiers.TIER.entrySet()) if (plus || e.getValue() == Tiers.Tier.LITE) want.add(e.getKey());
        check("tools/list offers exactly " + want.size() + " tools", offered.equals(want), "offered " + offered);
        String all = tools.toString();
        check("no lite_description goes out", !all.contains("lite_description"), "");
        if (!plus) {
            check("notifications offers no open_shade", !enumOf(tools, "notifications", "action").contains("open_shade"), enumOf(tools, "notifications", "action").toString());
            check("phone_data offers contacts only", enumOf(tools, "phone_data", "kind").toString().equals("[contacts]"), enumOf(tools, "phone_data", "kind").toString());
        }
        if (liteBuild) {
            check("Lite offers no Plus upsell", !all.contains("Thumbwire Plus") && !instructions.contains("Thumbwire Plus"), "");
            check("Lite carries no download link", !all.matches("(?s).*https?://.*") && !instructions.matches("(?s).*https?://.*"), "");
        }

        // Requests that work at every level.
        Map<String, JSONObject> lite = new LinkedHashMap<>();
        lite.put("phone_status", new JSONObject());
        lite.put("notifications (default list)", new JSONObject());
        lite.put("notifications list", new JSONObject().put("action", "list"));
        lite.put("notifications history", new JSONObject().put("action", "history"));
        lite.put("media status", new JSONObject().put("action", "status"));
        lite.put("list_apps", new JSONObject().put("query", "clock"));
        lite.put("phone_data contacts", new JSONObject().put("kind", "contacts").put("limit", 3));
        lite.put("open_app Clock", new JSONObject().put("app", "Clock"));
        for (Map.Entry<String, JSONObject> e : lite.entrySet()) {
            String tool = e.getKey().split(" ")[0];
            JSONObject r = call(tool, e.getValue());
            check("works: " + e.getKey(), !r.optBoolean("isError"), text(r));
        }

        // Requests that Plus allows: refused without Plus, never refused with it.
        Map<String, JSONObject> plusOnly = new LinkedHashMap<>();
        plusOnly.put("screen", new JSONObject());
        plusOnly.put("tap", new JSONObject().put("text", "zz-tier-check-no-such-text"));
        plusOnly.put("type_text", new JSONObject().put("text", "x").put("field", "zz-tier-check-no-such-field"));
        plusOnly.put("fill_masked", new JSONObject().put("placeholder", "[code·zz]").put("field", "zz-tier-check-no-such-field"));
        plusOnly.put("reveal_masked", new JSONObject().put("placeholder", "[code·zz]").put("reason", "tier check"));
        plusOnly.put("scroll", new JSONObject().put("direction", "down").put("until_text", "zz-tier-check").put("max_scrolls", 0));
        plusOnly.put("swipe", new JSONObject().put("x1", 0.5).put("y1", 0.5).put("x2", 0.5).put("y2", 0.5).put("coords", "fraction"));
        plusOnly.put("press_key", new JSONObject().put("key", "home"));
        plusOnly.put("unlock", new JSONObject());
        plusOnly.put("wait", new JSONObject().put("seconds", 0.2));
        plusOnly.put("clipboard", new JSONObject().put("action", "get"));
        plusOnly.put("open_intent", new JSONObject().put("action", "android.settings.SETTINGS").put("kind", "broadcast").put("package", "zz.tier.check"));
        plusOnly.put("device_setting", new JSONObject().put("setting", "dark_mode"));
        plusOnly.put("files", new JSONObject().put("action", "list").put("path", "/sdcard/Download").put("limit", 1));
        plusOnly.put("call", new JSONObject().put("action", "zz-tier-check"));   // an unknown action: answers, changes nothing
        plusOnly.put("timer", new JSONObject().put("action", "zz-tier-check"));
        plusOnly.put("notifications open_shade", new JSONObject().put("action", "open_shade"));
        plusOnly.put("phone_data sms", new JSONObject().put("kind", "sms").put("limit", 1));
        plusOnly.put("phone_data calls", new JSONObject().put("kind", "calls").put("limit", 1));
        plusOnly.put("phone_data calendar", new JSONObject().put("kind", "calendar").put("limit", 1));
        String refused = liteBuild ? "isn't part of Thumbwire Lite" : "needs Thumbwire Plus";
        for (Map.Entry<String, JSONObject> e : plusOnly.entrySet()) {
            String tool = e.getKey().split(" ")[0];
            JSONObject r = call(tool, e.getValue());
            String t = text(r);
            boolean wasRefused = t.contains("isn't part of Thumbwire Lite") || t.contains("needs Thumbwire Plus");
            if (plus) check("Plus allows: " + e.getKey(), !wasRefused, t);
            else {
                check("refused without Plus: " + e.getKey(), r.optBoolean("isError") && t.contains(refused), t);
                if (liteBuild) check("Lite refusal has no upsell or link: " + e.getKey(), !t.contains("Plus") && !t.matches("(?s).*https?://.*"), t);
            }
        }
        if (plus) check("Plus covers every Plus tool", plusOnlyTools(plusOnly).equals(plusTools()), plusOnlyTools(plusOnly) + " vs " + plusTools());

        // A tool name nobody knows is an error, not a call.
        JSONObject unknown = rpc("tools/call", new JSONObject().put("name", "zz_tier_check_tool").put("arguments", new JSONObject()));
        check("unknown tool is rejected", unknown.has("error"), unknown.toString());

        System.out.println("== " + level + ": " + pass + " passed, " + fail + " failed");
        for (String f : failures) System.out.println("FAILED " + f);
        System.out.println(fail == 0 ? "ALL PASS" : "SOME FAILED");
        System.exit(fail == 0 ? 0 : 1);
    }

    static Set<String> plusTools() {
        Set<String> s = new TreeSet<>();
        for (Map.Entry<String, Tiers.Tier> e : Tiers.TIER.entrySet()) if (e.getValue() == Tiers.Tier.PLUS) s.add(e.getKey());
        return s;
    }

    static Set<String> plusOnlyTools(Map<String, JSONObject> m) {
        Set<String> s = new TreeSet<>();
        for (String k : m.keySet()) if (!k.contains(" ")) s.add(k);
        return s;
    }

    static List<String> enumOf(JSONArray tools, String tool, String arg) throws Exception {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.getJSONObject(i);
            if (!t.getString("name").equals(tool)) continue;
            JSONArray en = t.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject(arg).optJSONArray("enum");
            for (int k = 0; en != null && k < en.length(); k++) out.add(en.getString(k));
        }
        return out;
    }

    static void check(String what, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("ok   " + what); }
        else {
            fail++;
            String d = detail.length() > 300 ? detail.substring(0, 300) + "…" : detail;
            failures.add(what + " :: " + d);
            System.out.println("FAIL " + what + " :: " + d);
        }
    }

    static String text(JSONObject r) {
        JSONArray c = r.optJSONArray("content");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; c != null && i < c.length(); i++) sb.append(c.optJSONObject(i).optString("text"));
        return sb.length() > 0 ? sb.toString() : r.toString();
    }

    static JSONObject call(String tool, JSONObject args) throws Exception {
        JSONObject r = rpc("tools/call", new JSONObject().put("name", tool).put("arguments", args));
        if (r.has("error")) return new JSONObject().put("isError", true).put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", "rpc error " + r.get("error"))));
        return r.getJSONObject("result");
    }

    static JSONObject rpc(String method, JSONObject params) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setRequestMethod("POST");
        h.setDoOutput(true);
        h.setConnectTimeout(10000);
        h.setReadTimeout(60000);
        h.setRequestProperty("Content-Type", "application/json");
        h.setRequestProperty("Accept", "application/json, text/event-stream");
        if (session != null) h.setRequestProperty("Mcp-Session-Id", session);
        byte[] body = new JSONObject().put("jsonrpc", "2.0").put("id", ++id).put("method", method).put("params", params)
                .toString().getBytes(StandardCharsets.UTF_8);
        try (OutputStream o = h.getOutputStream()) { o.write(body); }
        int code = h.getResponseCode();
        String sid = h.getHeaderField("Mcp-Session-Id");
        if (sid != null) session = sid;
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (in != null) { byte[] b = new byte[8192]; int n; while ((n = in.read(b)) > 0) bo.write(b, 0, n); }
        String s = bo.toString("UTF-8").trim();
        // A streamed answer: take the JSON from the last data: line.
        if (s.startsWith("event:") || s.startsWith("data:")) {
            String last = null;
            for (String line : s.split("\n")) if (line.startsWith("data:")) last = line.substring(5).trim();
            s = last == null ? "{}" : last;
        }
        if (code >= 400) throw new RuntimeException(method + ": HTTP " + code + " " + s);
        return new JSONObject(s);
    }
}
