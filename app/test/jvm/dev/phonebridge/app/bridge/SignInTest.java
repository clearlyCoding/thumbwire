package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Connecting Claude with a tap on Allow and no key in the link: as Claude does it, and as a stranger would try it. */
public class SignInTest {
    static int failures;
    static final String SELF = "https://" + DropTest.HOST, VERIFIER = "v".repeat(20) + "erifier-0123456789_~.ABCDEFG", STATE = "st/at+e=&x y";
    static final Map<String, String> NONE = Collections.emptyMap();
    static long now = 1_800_000_000_000L;
    static String kept = "";
    static FakeRelay relay;
    static SignIn in;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static final SignIn.Store STORE = new SignIn.Store() {
        public String load() { return kept; }
        public void save(String s) { kept = s; }
    };

    static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }
    static int status(JSONObject r) throws Exception { return r.getInt("s"); }
    static String text(JSONObject r) throws Exception { return new String(Base64.getDecoder().decode(r.getString("b")), StandardCharsets.UTF_8); }
    static JSONObject json(JSONObject r) throws Exception { return new JSONObject(text(r)); }

    static String head(JSONObject r, String name) throws Exception {
        Matcher m = Pattern.compile("(?im)^" + name + ": (.*?)\r?$").matcher(r.getString("h"));
        return m.find() ? m.group(1) : null;
    }

    static JSONObject get(String path) throws Exception { return relay.anyone("GET", path, NONE, ""); }

    static JSONObject mcp(String key) throws Exception {
        Map<String, String> h = new HashMap<>();
        h.put("Content-Type", "application/json");
        if (key != null) h.put("Authorization", "Bearer " + key);
        return relay.anyone("POST", "/mcp", h, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
    }

    static String authorize(String client, String redirect, String more) throws Exception {
        return "/authorize?response_type=code&client_id=" + enc(client) + "&redirect_uri=" + enc(redirect) + "&code_challenge="
                + SignIn.s256(VERIFIER) + "&code_challenge_method=S256&state=" + enc(STATE) + "&scope=phone+offline_access" + more;
    }

    static String authorize() throws Exception { return authorize("claude", SignIn.CALLBACK, "&resource=" + enc(SELF + "/mcp")); }

    static String question(JSONObject page) throws Exception {
        Matcher m = Pattern.compile("intent://allow/([0-9a-f]{32})#Intent;scheme=thumbwire;package=com\\.test\\.app;end").matcher(text(page));
        return m.find() ? m.group(1) : null;
    }

    static Map<String, String> cookie(JSONObject page) throws Exception {
        return Collections.singletonMap("Cookie", "other=1; " + head(page, "Set-Cookie").split(";")[0]);
    }

    static JSONObject token(String form) throws Exception {
        return relay.anyone("POST", "/token", Collections.singletonMap("Content-Type", "application/x-www-form-urlencoded"), form);
    }

    static JSONObject swap(String code) throws Exception {
        return token("grant_type=authorization_code&client_id=claude&code=" + enc(code) + "&code_verifier=" + enc(VERIFIER) + "&redirect_uri=" + enc(SignIn.CALLBACK));
    }

    static JSONObject refresh(String key) throws Exception { return token("grant_type=refresh_token&client_id=claude&refresh_token=" + enc(key)); }

    static String pathOf(String url) { return url.substring(SELF.length()); }

    /** The person's part, start to end; returns Claude's one-time code. */
    static String allowed() throws Exception {
        in.open();
        JSONObject page = get(authorize());
        String q = question(page);
        in.waiting(q);
        String to = head(relay.anyone("GET", pathOf(in.answer(q, true, DropTest.HOST)), cookie(page), ""), "Location");
        return to.split("code=")[1].split("&")[0];
    }

    public static void main(String[] args) throws Exception {
        DropTest.priv = true;
        DropTest.tlsKeys = DropTest.keys();
        DropTest.Rig rig = new DropTest.Rig();
        relay = rig.relay;
        String[] secret = {DropTest.TOKEN};
        in = new SignIn(STORE, () -> secret[0], "com.test.app", () -> now);

        check("without it, the address alone gives nothing", status(mcp(null)) == 404 && status(get(authorize())) == 404);
        rig.rc.signIn = in;
        check("before \"Add to Claude\" was ever tapped, still nothing", status(mcp(null)) == 404 && status(get("/.well-known/oauth-authorization-server")) == 404
                && status(get(authorize())) == 404 && status(swap("x")) == 404);

        // What Claude reads first.
        in.open();
        JSONObject r = mcp(null);
        check("no key: 401 that points to the sign-in", status(r) == 401
                && head(r, "WWW-Authenticate").contains("resource_metadata=\"" + SELF + "/.well-known/oauth-protected-resource/mcp\""));
        JSONObject meta = json(get("/.well-known/oauth-protected-resource/mcp"));
        check("the resource is exactly the address in the form", meta.getString("resource").equals(SignIn.link(SELF)) && meta.getString("resource").equals(SELF + "/mcp")
                && meta.getJSONArray("authorization_servers").getString(0).equals(SELF));
        JSONObject as = json(get("/.well-known/oauth-authorization-server"));
        check("the sign-in offers what Claude needs", as.getString("issuer").equals(SELF) && as.getJSONArray("code_challenge_methods_supported").toString().equals("[\"S256\"]")
                && as.getBoolean("client_id_metadata_document_supported") && as.getJSONArray("token_endpoint_auth_methods_supported").toString().equals("[\"none\"]")
                && as.getString("authorization_endpoint").equals(SELF + "/authorize") && as.getString("token_endpoint").equals(SELF + "/token"));
        r = relay.anyone("POST", "/register", NONE, "{\"redirect_uris\":[\"" + SignIn.CALLBACK + "\"],\"client_name\":\"<b>x\"}");
        check("Claude can register", status(r) == 201 && json(r).getString("client_id").equals("claude"));
        check("nobody with another answer address can", status(relay.anyone("POST", "/register", NONE, "{\"redirect_uris\":[\"https://evil.example/cb\"]}")) == 400
                && status(relay.anyone("POST", "/register", NONE, "{\"redirect_uris\":[\"" + SignIn.CALLBACK + "\",\"https://evil.example/cb\"]}")) == 400
                && status(relay.anyone("POST", "/register", NONE, "{\"redirect_uris\":[]}")) == 400 && status(relay.anyone("POST", "/register", NONE, "nonsense")) == 400);

        // The page.
        for (String bad : new String[]{authorize("claude", "https://evil.example/cb", ""), authorize("claude", SignIn.CALLBACK + "/x", ""),
                authorize("someone", SignIn.CALLBACK, ""), authorize("https://claude.ai.evil.example/c", SignIn.CALLBACK, ""),
                authorize("claude", SignIn.CALLBACK, "&resource=" + enc("https://other.phone.test/mcp")), authorize("claude", SignIn.CALLBACK, "&state=twice"),
                authorize().replace("S256", "plain"), authorize().replace("response_type=code", "response_type=token"), authorize().replaceAll("code_challenge=[^&]*", "code_challenge=short"),
                "/authorize"}) {
            r = get(bad);
            check("refused on the page, sent nowhere: " + bad.substring(0, Math.min(40, bad.length())), status(r) == 400 && head(r, "Location") == null && question(r) == null);
        }
        JSONObject page = get(authorize());
        String q = question(page);
        check("the page opens Thumbwire's own Allow screen", status(page) == 200 && q != null && text(page).contains("claude.ai"));
        check("no script can run there, nor another site frame it", head(page, "Content-Security-Policy").startsWith("default-src 'none'")
                && head(page, "Content-Security-Policy").contains("frame-ancestors 'none'") && !text(page).contains("<script") && head(page, "X-Frame-Options").equals("DENY"));
        String c = head(page, "Set-Cookie");
        check("its cookie is this phone's only, and scripts can't read it", c.startsWith("__Host-") && c.contains("; Secure") && c.contains("; HttpOnly") && c.contains("SameSite=Lax") && c.contains("Path=/;"));
        check("nothing from the request is shown", !text(page).contains(STATE) && !text(page).contains("at+e"));
        check("Claude's published identity works too", question(get(authorize("https://claude.ai/oauth/mcp-client-metadata", SignIn.CALLBACK, ""))) != null);

        // The person's answer.
        check("the Allow screen only knows real questions", in.waiting(q) && !in.waiting("0".repeat(32)) && !in.waiting(null));
        check("no answer yet: nothing to collect", status(relay.anyone("GET", "/authorize/done?r=" + q + "&k=", cookie(page), "")) == 400);
        String done = in.answer(q, true, DropTest.HOST);
        check("the answer can't be changed afterwards", in.answer(q, false, DropTest.HOST) == null && !in.waiting(q));
        check("a wrong one-time key gets nothing", status(relay.anyone("GET", pathOf(done).replaceAll("k=.{4}", "k=0000"), cookie(page), "")) == 400);
        r = relay.anyone("GET", pathOf(done), cookie(page), "");
        String to = head(r, "Location");
        check("Allow sends the browser to Claude, with a code and its state", status(r) == 302 && to.startsWith(SignIn.CALLBACK + "?code=twc_")
                && to.endsWith("&state=" + enc(STATE).replace("+", "%20")));
        check("only once", status(relay.anyone("GET", pathOf(done), cookie(page), "")) == 400);
        String code = to.split("code=")[1].split("&")[0];
        check("the code alone, without Claude's own proof, gives nothing", status(token("grant_type=authorization_code&client_id=claude&code=" + code + "&code_verifier=" + "w".repeat(50))) == 400
                && status(token("grant_type=authorization_code&client_id=claude&code=" + code)) == 400);
        r = swap(code);
        JSONObject keys = json(r);
        String access = keys.getString("access_token"), refresh = keys.getString("refresh_token");
        check("Claude gets its keys", status(r) == 200 && keys.getString("token_type").equals("Bearer") && keys.getLong("expires_in") == 86400);
        check("with its key, Claude reaches the phone's tools", status(mcp(access)) == 200 && json(mcp(access)).getJSONObject("result").getJSONArray("tools").length() > 5);
        check("with another, or the refresh key, it doesn't", status(mcp(access + "0")) == 401 && status(mcp(refresh)) == 401 && status(mcp("")) == 401);
        check("the key isn't taken from the address", status(relay.anyone("POST", "/mcp?access_token=" + access, NONE, "{}")) == 401);
        check("the older link with its secret still works", relay.tool("tap", DropTest.TAP).get(10, java.util.concurrent.TimeUnit.SECONDS).getInt("s") == 200);
        check("no key is kept on the phone as it is", !kept.contains(access) && !kept.contains(refresh) && !kept.contains(code) && kept.contains("grants"));
        String wire;
        synchronized (relay.seen) { wire = new String(relay.seen.toByteArray(), StandardCharsets.ISO_8859_1); }
        check("the relay saw none of it", !wire.contains(access) && !wire.contains("authorize") && !wire.contains("Bearer"));
        check("connected: a new question needs a new tap on \"Add to Claude\"", status(get(authorize())) == 403);

        // After a restart, and over time.
        in = new SignIn(STORE, () -> secret[0], "com.test.app", () -> now);
        rig.rc.signIn = in;
        check("still connected after a restart", status(mcp(access)) == 200);
        now += SignIn.ACCESS_MS;
        check("a key lasts a day", status(mcp(access)) == 401);
        JSONObject second = json(refresh(refresh));
        check("then Claude renews it by itself", status(mcp(second.getString("access_token"))) == 200);
        now += SignIn.LOST_MS + 1;
        check("a used refresh key again: the connection ends", status(refresh(refresh)) == 400 && status(mcp(second.getString("access_token"))) == 401
                && status(refresh(second.getString("refresh_token"))) == 400);

        // The phone's connection dropped before Claude had its new keys.
        refresh = json(swap(allowed())).getString("refresh_token");
        refresh(refresh); // this answer got lost
        now += 30 * 60_000;
        second = json(refresh(refresh));
        check("a lost answer doesn't end the connection", second.has("access_token") && status(mcp(second.getString("access_token"))) == 200);

        // A code used twice.
        code = allowed();
        access = json(swap(code)).getString("access_token");
        check("a code used twice ends what it gave", status(mcp(access)) == 200 && status(swap(code)) == 400 && status(mcp(access)) == 401);
        code = allowed();
        now += SignIn.CODE_MS;
        check("a code lasts two minutes", status(swap(code)) == 400);

        // Strangers.
        in.open();
        JSONObject strangers = get(authorize()), persons = get(authorize());
        String sq = question(strangers);
        in.waiting(sq);
        String sDone = pathOf(in.answer(sq, true, DropTest.HOST)); // the person was tricked into allowing the stranger's question
        r = relay.anyone("GET", sDone, cookie(persons), "");
        check("a stranger's question, allowed by mistake, gives nobody a code", status(r) == 403 && head(r, "Location") == null);
        check("nor does it work in the stranger's browser afterwards", status(relay.anyone("GET", sDone, cookie(strangers), "")) == 400);
        r = relay.anyone("GET", pathOf(in.answer(question(persons), true, DropTest.HOST)), NONE, "");
        check("nor in a browser with no cookie", status(r) == 403);
        page = get(authorize());
        q = question(page);
        in.waiting(q);
        for (int i = 0; i < SignIn.MAX_ASKS * 2; i++) get(authorize());
        check("a flood of questions doesn't push out the one on the person's screen", in.answer(q, false, DropTest.HOST) != null);
        page = get(authorize());
        q = question(page);
        r = relay.anyone("GET", pathOf(in.answer(q, false, DropTest.HOST)), cookie(page), "");
        check("\"Don't allow\" tells Claude so, with no code", head(r, "Location").startsWith(SignIn.CALLBACK + "?error=access_denied&state="));
        page = get(authorize());
        q = question(page);
        now += SignIn.ASK_MS;
        check("a question lasts ten minutes", !in.waiting(q) && in.answer(q, true, DropTest.HOST) == null);
        now += SignIn.WINDOW_MS;
        check("fifteen minutes after the tap nobody can ask any more", status(get(authorize())) == 403);

        // "New link".
        access = json(swap(allowed())).getString("access_token");
        check("connected once more", status(mcp(access)) == 200);
        in.forget();
        check("\"New link\" ends Claude's keys at once", status(mcp(access)) == 401);
        refresh = json(swap(allowed())).getString("refresh_token");
        for (int i = 0; i < SignIn.MAX_GRANTS; i++) allowedKeys();
        check("only so many connections are kept, the newest ones", status(refresh(refresh)) == 400);
        secret[0] = "";
        check("without the phone's own secret nothing is let through", status(mcp(json(swap(allowed())).getString("access_token"))) == 401);
        check("a broken note of the keys means asking again, not a crash", new SignIn(new SignIn.Store() {
            public String load() { return "{broken"; }
            public void save(String s) { }
        }, () -> "x", "p", () -> now) != null);
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void allowedKeys() throws Exception { swap(allowed()); }
}
