package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thumbwire with ChatGPT beside Claude: who is asking, over the real server; Claude's tool list
 * and instructions exactly as tools.json has them (a changed list makes Claude ask everything
 * again); ChatGPT's list with the looking half of four tools split off, and those halves refusing
 * to do anything but look. Run from app/ (see run.sh).
 */
public class AssistantTest {
    static int fails, passes;

    static void check(String what, boolean ok) {
        if (ok) passes++;
        else { fails++; System.out.println("FAIL " + what); }
    }

    static void is(String what, Object got, Object want) { check(what + "; got " + got, String.valueOf(want).equals(String.valueOf(got))); }

    static sun.misc.Unsafe unsafe() throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (sun.misc.Unsafe) f.get(null);
    }

    static void set(Object o, String field, Object v) throws Exception {
        unsafe().putObject(o, unsafe().objectFieldOffset(Tools.class.getDeclaredField(field)), v);
    }

    /** Tools as the app has them, without a phone: enough to list them and to refuse a call. */
    static Tools tools(JSONObject d, boolean lite) throws Exception {
        Tools t = (Tools) unsafe().allocateInstance(Tools.class);
        JSONArray specs = d.getJSONArray("tools");
        Map<String, JSONObject> byName = new LinkedHashMap<>();
        for (int i = 0; i < specs.length(); i++) byName.put(specs.getJSONObject(i).getString("name"), specs.getJSONObject(i));
        set(t, "specs", specs);
        set(t, "instructions", d.getString("instructions"));
        set(t, "instructionsLite", d.getString("instructions_lite"));
        set(t, "doingSpec", d.optJSONObject(NowLine.ARG));
        set(t, "flavor", new Flavor(lite));
        set(t, "byName", byName);
        set(t, "broughtBack", new ThreadLocal<String>());
        return t;
    }

    static int port;

    static final class Reply { int code; String session; JSONObject result, error; }

    static Reply post(String ua, String session, String method, JSONObject params) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/link/mcp").openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", ua);
        if (session != null) c.setRequestProperty("Mcp-Session-Id", session);
        try (OutputStream o = c.getOutputStream()) {
            o.write(new JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params).toString().getBytes(StandardCharsets.UTF_8));
        }
        Reply r = new Reply();
        r.code = c.getResponseCode();
        r.session = c.getHeaderField("Mcp-Session-Id");
        try (InputStream in = c.getInputStream()) {
            JSONObject j = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            r.result = j.optJSONObject("result");
            r.error = j.optJSONObject("error");
        }
        return r;
    }

    static Reply connect(String ua, String client) throws Exception {
        return post(ua, null, "initialize", new JSONObject().put("protocolVersion", "2025-06-18").put("clientInfo", new JSONObject().put("name", client)));
    }

    static JSONObject tool(JSONArray l, String name) throws Exception {
        for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getString("name").equals(name)) return l.getJSONObject(i);
        return null;
    }

    static Set<String> actions(JSONObject tool, String arg) throws Exception {
        JSONArray a = tool.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject(arg).getJSONArray("enum");
        Set<String> s = new TreeSet<>();
        for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
        return s;
    }

    static boolean looks(JSONObject tool) throws Exception { return tool.getJSONObject("annotations").getBoolean("readOnlyHint"); }

    public static void main(String[] args) throws Exception {
        String file = new String(Files.readAllBytes(new File("assets/tools.json").toPath()), StandardCharsets.UTF_8);
        JSONObject d = new JSONObject(file);

        // 1. Names.
        is("Claude's client", Assistant.fromClient("claude-ai"), Assistant.CLAUDE);
        is("Anthropic's client", Assistant.fromClient("Anthropic/Toolbox"), Assistant.CLAUDE);
        is("OpenAI's client", Assistant.fromClient("openai-mcp"), Assistant.CHATGPT);
        is("ChatGPT by name", Assistant.fromClient("ChatGPT"), Assistant.CHATGPT);
        is("another client", Assistant.fromClient("inspector"), null);
        is("no name", Assistant.fromClient(null), null);
        is("a marked session", Assistant.ofSession(Assistant.sessionId(Assistant.CHATGPT, "ab12")), Assistant.CHATGPT);
        is("a session from before 2.2", Assistant.ofSession("ab12"), null);
        is("a made-up session", Assistant.ofSession("other-ab12"), null);
        is("nothing saved yet", Assistant.byId(""), null);

        // 2. Stepping back from the assistant's own app after an approval: only its own.
        String maps = "com.google.android.apps.maps", gpt = "com.openai.chatgpt", claude = "com.anthropic.claude";
        check("ChatGPT came up over Maps", Assistant.CHATGPT.steppedInFrontOf(maps, gpt));
        check("Claude came up over Maps", Assistant.CLAUDE.steppedInFrontOf(maps, claude));
        check("Claude leaves the ChatGPT app alone", !Assistant.CLAUDE.steppedInFrontOf(maps, gpt));
        check("ChatGPT leaves the Claude app alone", !Assistant.CHATGPT.steppedInFrontOf(maps, claude));
        check("working in its own app isn't stepping in", !Assistant.CHATGPT.steppedInFrontOf(gpt, gpt));
        check("nothing read yet", !Assistant.CHATGPT.steppedInFrontOf("", gpt));

        // 3. Over the server: both at once on one link, each keeping its own list.
        Tools t = new FakePhone().tools;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        McpServer server = new McpServer(port, "link", t);
        AtomicInteger listed = new AtomicInteger();
        Assistant[] who = new Assistant[1];
        McpServer.onToolsListed = () -> { listed.incrementAndGet(); who[0] = Assistant.asking(); };
        server.start();
        Thread.sleep(300);
        Reply c = connect("python-httpx/0.27", "claude-ai"), g = connect("python-httpx/0.27", "openai-mcp"), x = connect("curl/8", "inspector");
        check("Claude's session says so", c.session.startsWith("claude-"));
        check("ChatGPT's session says so", g.session.startsWith("chatgpt-"));
        check("another client's session says nothing", x.session.matches("[0-9a-f]{32}"));
        is("Claude's instructions are untouched", c.result.getString("instructions"), d.getString("instructions").replace("@ASKING@", d.getString("asking")));
        String gi = g.result.getString("instructions");
        check("ChatGPT is told about approvals", gi.endsWith(Tools.CHATGPT_NOTE) && gi.length() > Tools.CHATGPT_NOTE.length() + 200 && !gi.contains("@ASKING@"));
        check("ChatGPT isn't called Claude", !gi.contains("Claude"));

        JSONArray cl = post("python-httpx/0.27", c.session, "tools/list", new JSONObject()).result.getJSONArray("tools");
        is("the app hears that Claude listed the tools", who[0], Assistant.CLAUDE);
        JSONArray gl = post("python-httpx/0.27", g.session, "tools/list", new JSONObject()).result.getJSONArray("tools");
        is("the app hears that ChatGPT listed the tools", who[0], Assistant.CHATGPT);
        JSONArray cl2 = post("python-httpx/0.27", c.session, "tools/list", new JSONObject()).result.getJSONArray("tools");
        is("ChatGPT's list leaves Claude's alone", cl2, cl);
        is("Claude's list is the one it has today", cl, NowLine.offer(Tiers.listing(new JSONObject(file).getJSONArray("tools"), true), d.optJSONObject(NowLine.ARG)));
        is("an unmarked client gets the chosen assistant's list", post("curl/8", x.session, "tools/list", new JSONObject()).result.getJSONArray("tools"), cl);
        Assistant.choose(Assistant.CHATGPT);
        is("and ChatGPT's when that's chosen", post("curl/8", x.session, "tools/list", new JSONObject()).result.getJSONArray("tools"), gl);
        is("Claude keeps its list even then", post("curl/8", c.session, "tools/list", new JSONObject()).result.getJSONArray("tools"), cl);
        Assistant.choose(Assistant.CLAUDE);
        is("no session: the client's name on the request decides", post("openai-mcp/1.0.0", null, "tools/list", new JSONObject()).result.getJSONArray("tools"), gl);

        // 4. ChatGPT's list.
        is("four tools more", gl.length(), cl.length() + 4);
        for (int i = 0; i < gl.length(); i++) {
            JSONObject o = gl.getJSONObject(i);
            check(o.getString("name") + " isn't described for Claude", !o.getString("description").contains("Claude"));
            check(o.getString("name") + " takes the line for the top of the phone",
                    o.getJSONObject("inputSchema").getJSONObject("properties").has(NowLine.ARG));
        }
        String[][] split = {{"read_notifications", "notifications", "action"}, {"read_files", "files", "action"},
                {"read_clipboard", "clipboard", "action"}, {"now_playing", "media", "action"}};
        for (String[] p : split) {
            JSONObject look = tool(gl, p[0]), act = tool(gl, p[1]), whole = tool(cl, p[1]);
            check(p[0] + " is marked as only looking", look != null && looks(look));
            check(p[1] + " isn't", act != null && !looks(act));
            check(p[0] + " is new to Claude", tool(cl, p[0]) == null);
            Set<String> both = new TreeSet<>(LookOnly.HALVES.get(p[0]).looks), rest = actions(act, p[2]);
            for (String a : rest) check(p[1] + " " + a + " is in one half only", both.add(a));
            is(p[1] + ": the halves make the whole", both, actions(whole, p[2]));
            check(p[1] + " must say what to do", act.getJSONObject("inputSchema").getJSONArray("required").toString().contains("\"" + p[2] + "\""));
        }
        is("what reading files covers", LookOnly.HALVES.get("read_files").looks, "[list, recent, find, read, info]");

        // 5. A look-only name can't act, whatever is sent; it runs the tool behind it.
        for (String[] bad : new String[][]{{"read_notifications", "{\"action\":\"reply\",\"key\":\"k\",\"text\":\"hi\"}"},
                {"read_notifications", "{\"action\":\"dismiss\"}"}, {"read_notifications", "{\"key\":\"k\"}"}, {"read_notifications", "{\"action\":3}"},
                {"read_files", "{\"action\":\"delete\",\"path\":\"/sdcard/a\"}"}, {"read_files", "{\"action\":\"write\"}"}, {"read_files", "{}"},
                {"read_files", "{\"action\":\"read\",\"path\":\"/sdcard/a\",\"text\":\"x\"}"},
                {"read_clipboard", "{\"action\":\"set\",\"text\":\"x\"}"}, {"now_playing", "{\"action\":\"pause\"}"}}) {
            JSONObject r = post("openai-mcp/1.0.0", g.session, "tools/call",
                    new JSONObject().put("name", bad[0]).put("arguments", new JSONObject(bad[1]))).result;
            check(bad[0] + " " + bad[1] + " is refused; got " + r, r != null && r.optBoolean("isError"));
        }
        for (String[] good : new String[][]{{"read_notifications", "{}", "{\"action\":\"list\"}"}, {"read_clipboard", "{}", "{\"action\":\"get\"}"},
                {"now_playing", "{}", "{\"action\":\"status\"}"}, {"read_files", "{\"action\":\"recent\",\"limit\":3}", "{\"action\":\"recent\",\"limit\":3}"}}) {
            JSONObject a = new JSONObject(good[1]);
            is(good[0] + " may look", LookOnly.check(good[0], a), null);
            is(good[0] + " fills in the usual", a, new JSONObject(good[2]));
        }
        is("other tools pass untouched", LookOnly.check("tap", new JSONObject().put("x", 1)), null);
        is("an unknown tool is still unknown", post("openai-mcp/1.0.0", g.session, "tools/call", new JSONObject().put("name", "read_mail")).error.getInt("code"), -32602);
        check("a refusal comes under the name ChatGPT used", LookOnly.check("now_playing", new JSONObject().put("action", "next")).contains("use media"));
        server.shutdown();

        // 6. Thumbwire Lite for ChatGPT: the same six tools, two of them split, nothing more.
        Assistant.choose(Assistant.CHATGPT);
        Tools lite = tools(new JSONObject(file), true);
        JSONArray ll = lite.listing();
        is("the Lite tools for ChatGPT", new TreeSet<>(Tiers.names(ll)), new TreeSet<>(Arrays.asList("phone_status", "read_notifications", "notifications",
                "now_playing", "media", "open_app", "list_apps", "phone_data")));
        check("no open_shade in Lite", !actions(tool(ll, "notifications"), "action").contains("open_shade"));
        for (Map.Entry<String, LookOnly.Half> e : LookOnly.HALVES.entrySet())
            check(e.getKey() + " belongs to Lite only if its tool does",
                    Tiers.names(ll).contains(e.getKey()) == (Tiers.tierOf(e.getValue().tool) == Tiers.Tier.LITE));
        check("Lite's text names no tool it lacks", !ll.toString().contains("read_files") && !lite.instructions().contains("reveal_masked"));
        // What's added for ChatGPT names no tool Lite lacks ("screen" too: the note may only name tools).
        for (String name : Tiers.TIER.keySet())
            if (Tiers.tierOf(name) != Tiers.Tier.LITE)
                check("the note for ChatGPT in Lite doesn't name " + name, !java.util.regex.Pattern.compile("\\b" + name + "\\b").matcher(Tools.CHATGPT_NOTE_LITE).find());
        check("Lite gets that note", lite.instructions().endsWith(Tools.CHATGPT_NOTE_LITE));

        System.out.println(fails == 0 ? "AssistantTest: ALL PASS (" + passes + " checks)" : fails + " FAILED, " + passes + " passed");
        System.exit(fails == 0 ? 0 : 1);
    }
}
