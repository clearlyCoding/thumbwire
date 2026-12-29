package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Connecting Claude without a key in the link. The link is only this phone's address (https://host/mcp);
 * Claude is sent to a page here, on the phone, and the person taps Allow in Thumbwire. Claude then holds a
 * key of its own, which never was in a link, a browser's history or on a clipboard. The standard Claude
 * asks for: OAuth 2.1 as in the MCP authorization spec (2025-11-25), with PKCE.
 *
 * All of it is served over the private link only (PrivateLink), so the relay sees none of it.
 *
 * The phone's address is public (certificate logs), so anyone can open these pages. What keeps them out:
 * - nothing here exists until the person taps "Add to Claude", and a new connection can only be asked
 *   for in the WINDOW_MS after that tap;
 * - the answer always goes to Claude's own address (CALLBACK), nowhere else;
 * - Allow is a tap in the app, which then opens a one-time address in this phone's browser. It only
 *   works in the very browser that asked, known by its cookie. Someone who asks from another device
 *   has the cookie but never gets that address, so even an Allow by mistake gives them nothing.
 *
 * Only hashes of the keys are kept. "New link" (forget) ends them all. Plain Java, so it runs in tests too.
 */
public final class SignIn {
    /** Where the hosted Claude apps (web, desktop, phone) take the answer: Anthropic's documented address. */
    static final String CALLBACK = "https://claude.ai/api/mcp/auth_callback";
    /** Claude's name for itself here when it registers: the same for everyone, so nothing has to be stored. */
    static final String CLIENT = "claude";
    static final String COOKIE = "__Host-thumbwire";
    static final long WINDOW_MS = 15 * 60_000, ASK_MS = 10 * 60_000, CODE_MS = 2 * 60_000, ACCESS_MS = 24 * 3_600_000L,
            /** A refresh whose answer got lost may be repeated this long. */
            LOST_MS = 2 * 60_000;
    static final int MAX_ASKS = 20, MAX_GRANTS = 8, MAX_KEYS = 12, MAX_BODY = 32 << 10;

    /** Where the hashes are kept between starts. */
    public interface Store {
        String load();

        void save(String s);
    }

    /** One "may Claude use this phone?", from the page being opened until Claude is sent its answer. */
    private static final class Ask {
        String id, cookie, challenge, state, client, key;
        long until;
        boolean decided, allowed, inApp;
    }

    private static final class Code {
        String challenge, client, usedFor;
        long until;
    }

    private final Store store;
    private final Supplier<String> secret;
    private final String appPackage;
    private final LongSupplier clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Ask> asks = new LinkedHashMap<>();
    private final Map<String, Code> codes = new HashMap<>();
    private long openUntil;
    private JSONObject saved;

    /** secret: the private link's own; a request Claude signs with its key goes on to the server under it. */
    public SignIn(Store store, Supplier<String> secret, String appPackage) {
        this(store, secret, appPackage, System::currentTimeMillis);
    }

    SignIn(Store store, Supplier<String> secret, String appPackage, LongSupplier clock) {
        this.store = store;
        this.secret = secret;
        this.appPackage = appPackage;
        this.clock = clock;
        try {
            String s = store.load();
            saved = s == null || s.isEmpty() ? new JSONObject() : new JSONObject(s);
        } catch (JSONException e) {
            saved = new JSONObject(); // unreadable: Claude has to be allowed again
        }
    }

    // ------------------------------------------------------------------ the app's side

    /** The person tapped "Add to Claude": from now, for WINDOW_MS, Claude can ask. */
    public synchronized void open() {
        openUntil = clock.getAsLong() + WINDOW_MS;
        if (!saved.optBoolean("on")) {
            put(saved, "on", true);
            save();
        }
    }

    /** The link to give Claude: this phone's address and nothing secret. */
    public static String link(String base) { return base == null ? null : base + "/mcp"; }

    /** Whether this is a question that still waits for an answer. Asked by the app's Allow screen. */
    public synchronized boolean waiting(String id) {
        Ask a = ask(id);
        if (a == null || a.decided) return false;
        a.inApp = true;
        return true;
    }

    /**
     * The person's answer. Returns the address to open in this phone's browser, which sends Claude the
     * answer, or null when the question is gone. host: this phone's own name.
     */
    public synchronized String answer(String id, boolean allow, String host) {
        Ask a = ask(id);
        if (a == null || host == null || a.decided && a.allowed != allow) return null;
        if (!a.decided) {
            a.decided = true;
            a.allowed = allow;
            a.key = hex(32);
        }
        return "https://" + host + "/authorize/done?r=" + a.id + "&k=" + a.key;
    }

    /** "New link": every key Claude holds stops working at once. */
    public synchronized void forget() {
        asks.clear();
        codes.clear();
        openUntil = 0;
        saved.remove("grants");
        save();
    }

    // ------------------------------------------------------------------ requests from outside

    static final class Request {
        final String method, path, query;
        final Map<String, String> headers;
        final byte[] body;

        Request(String method, String path, String query, Map<String, String> headers, byte[] body) {
            this.method = method;
            this.path = path;
            this.query = query;
            this.headers = headers;
            this.body = body;
        }
    }

    /** Paths this answers; for any other the older rules hold. */
    static boolean mine(String path) {
        switch (path) {
            case "/mcp":
            case "/register":
            case "/authorize":
            case "/authorize/done":
            case "/token":
            case "/.well-known/oauth-protected-resource":
            case "/.well-known/oauth-protected-resource/mcp":
            case "/.well-known/oauth-authorization-server":
                return true;
            default:
                return false;
        }
    }

    /** Where a request with a good key goes on to, on this phone's own server; null when the key isn't good. */
    synchronized String admit(Request r) {
        if (!r.path.equals("/mcp") || !saved.optBoolean("on")) return null;
        String auth = r.headers.get("Authorization"), s = secret.get();
        if (auth == null || auth.length() < 8 || !auth.substring(0, 7).equalsIgnoreCase("Bearer ") || s == null || s.isEmpty()) return null;
        String h = hash(auth.substring(7).trim());
        long now = clock.getAsLong();
        for (JSONObject g : grants()) {
            for (JSONObject k : list(g, "access")) {
                if (!h.equals(k.optString("h")) || k.optLong("until") <= now) continue;
                if (!g.optBoolean("seen") && k.optInt("n") == g.optInt("n")) { // Claude has the newest keys
                    put(g, "seen", true);
                    save();
                }
                return "/" + s + "/mcp";
            }
        }
        return null;
    }

    /** The answer to a request that isn't let through to the server. */
    synchronized PrivateLink.Reply handle(Request r, String host) {
        if (!mine(r.path) || host == null || !saved.optBoolean("on")) return json(404, "error", "not found");
        String self = "https://" + host;
        boolean get = r.method.equals("GET");
        try {
            switch (r.path) {
                case "/mcp": {
                    PrivateLink.Reply a = json(401, "error", "invalid_token");
                    a.headers.put("WWW-Authenticate", "Bearer resource_metadata=\"" + self + "/.well-known/oauth-protected-resource/mcp\", scope=\"phone\"");
                    return a;
                }
                case "/.well-known/oauth-protected-resource":
                case "/.well-known/oauth-protected-resource/mcp":
                    if (!get) break;
                    return json(200, new JSONObject().put("resource", link(self)).put("authorization_servers", new JSONArray().put(self))
                            .put("bearer_methods_supported", new JSONArray().put("header")).put("scopes_supported", new JSONArray().put("phone"))
                            .put("resource_name", "Thumbwire"));
                case "/.well-known/oauth-authorization-server":
                    if (!get) break;
                    return json(200, new JSONObject().put("issuer", self).put("authorization_endpoint", self + "/authorize")
                            .put("token_endpoint", self + "/token").put("registration_endpoint", self + "/register")
                            .put("response_types_supported", new JSONArray().put("code"))
                            .put("grant_types_supported", new JSONArray().put("authorization_code").put("refresh_token"))
                            .put("token_endpoint_auth_methods_supported", new JSONArray().put("none"))
                            .put("code_challenge_methods_supported", new JSONArray().put("S256"))
                            .put("scopes_supported", new JSONArray().put("phone").put("offline_access"))
                            .put("client_id_metadata_document_supported", true));
                case "/register":
                    if (!r.method.equals("POST")) break;
                    return register(r);
                case "/authorize":
                    if (!get) break;
                    return authorize(r, self);
                case "/authorize/done":
                    if (!get) break;
                    return done(r);
                case "/token":
                    if (!r.method.equals("POST")) break;
                    return token(r, self);
                default:
            }
        } catch (JSONException e) {
            return json(400, "error", "invalid_request");
        }
        return json(405, "error", "method not allowed");
    }

    /** Claude introduces itself. Only its own answer address is accepted, and nothing is stored. */
    private PrivateLink.Reply register(Request r) throws JSONException {
        if (r.body.length > MAX_BODY) return json(400, "error", "invalid_client_metadata");
        JSONArray to = new JSONObject(new String(r.body, StandardCharsets.UTF_8)).optJSONArray("redirect_uris");
        boolean ok = to != null && to.length() > 0;
        for (int i = 0; ok && i < to.length(); i++) ok = CALLBACK.equals(to.optString(i));
        if (!ok) return json(400, "error", "invalid_redirect_uri");
        return json(201, new JSONObject().put("client_id", CLIENT).put("client_name", "Claude").put("redirect_uris", new JSONArray().put(CALLBACK))
                .put("grant_types", new JSONArray().put("authorization_code").put("refresh_token"))
                .put("response_types", new JSONArray().put("code")).put("token_endpoint_auth_method", "none").put("scope", "phone offline_access"));
    }

    /** Registered here, or the published identity Anthropic hosts. Either way the answer only goes to CALLBACK. */
    private static boolean claude(String client) {
        return CLIENT.equals(client) || client != null && client.matches("https://claude\\.ai/[A-Za-z0-9/._-]{1,200}");
    }

    /** The person's browser, sent here by Claude. */
    private PrivateLink.Reply authorize(Request r, String self) {
        Map<String, String> q = form(r.query);
        String to = q == null ? null : q.get("redirect_uri"), state = q == null ? null : q.get("state"), challenge = q == null ? null : q.get("code_challenge");
        if (q == null || !claude(q.get("client_id")) || !CALLBACK.equals(to))
            return page(400, "This isn't from Claude", "Only Claude can ask to use this phone here.", null);
        if (!"code".equals(q.get("response_type")) || !"S256".equals(q.get("code_challenge_method")) || challenge == null
                || !challenge.matches("[A-Za-z0-9_-]{43}") || state != null && state.length() > 4096 || !thisPhone(q.get("resource"), self))
            return page(400, "That didn't work", "Claude's request was incomplete. Go back to Thumbwire and tap Add to Claude again.", null);
        long now = clock.getAsLong();
        if (now >= openUntil)
            return page(403, "Start in Thumbwire", "Open Thumbwire on your phone and tap Add to Claude. Then try again.", null);
        tidy(now);
        if (asks.size() >= MAX_ASKS) { // a stranger knocking; the ones open in the app stay
            for (Iterator<Ask> it = asks.values().iterator(); it.hasNext(); ) if (!it.next().inApp) {
                it.remove();
                break;
            }
            if (asks.size() >= MAX_ASKS) return page(429, "Try again in a few minutes", "There were too many requests.", null);
        }
        Ask a = new Ask();
        a.id = hex(16);
        a.cookie = hex(32);
        a.challenge = challenge;
        a.state = state;
        a.client = q.get("client_id");
        a.until = now + ASK_MS;
        asks.put(a.id, a);
        PrivateLink.Reply p = page(200, "Almost done", "Claude wants to use your phone. Thumbwire asks you if that's OK.", a.id);
        p.headers.put("Set-Cookie", COOKIE + "=" + a.cookie + "; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=" + ASK_MS / 1000);
        return p;
    }

    /** The address the app opened after the person's answer: on to Claude, once, and only in the browser that asked. */
    private PrivateLink.Reply done(Request r) {
        Map<String, String> q = form(r.query);
        Ask a = q == null ? null : ask(q.get("r"));
        if (a == null || !a.decided || !same(a.key, q.get("k")))
            return page(400, "This page was used already", "If Claude isn't connected yet, go back to Thumbwire and tap Add to Claude again.", null);
        asks.remove(a.id);
        if (!same(a.cookie, cookie(r.headers.get("Cookie"))))
            return page(403, "Another browser asked", "Nothing was connected. Go back to Thumbwire and tap Add to Claude again, "
                    + "or add it by hand.", null);
        String to = CALLBACK;
        if (a.allowed) {
            String code = "twc_" + hex(32);
            Code c = new Code();
            c.challenge = a.challenge;
            c.client = a.client;
            c.until = clock.getAsLong() + CODE_MS;
            codes.put(hash(code), c);
            to += "?code=" + code;
        } else {
            to += "?error=access_denied";
        }
        if (a.state != null) to += "&state=" + encode(a.state);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Location", to);
        return new PrivateLink.Reply(302, h, new byte[0]);
    }

    /** Claude swaps its one-time code for keys, and later its refresh key for new ones. */
    private PrivateLink.Reply token(Request r, String self) throws JSONException {
        Map<String, String> q = r.body.length > MAX_BODY ? null : form(new String(r.body, StandardCharsets.UTF_8));
        if (q == null) return json(400, "error", "invalid_request");
        if (!claude(q.get("client_id"))) return json(401, "error", "invalid_client");
        if (!thisPhone(q.get("resource"), self)) return json(400, "error", "invalid_target");
        long now = clock.getAsLong();
        tidy(now);
        if ("authorization_code".equals(q.get("grant_type"))) {
            String h = hash(String.valueOf(q.get("code"))), v = q.get("code_verifier"), to = q.get("redirect_uri");
            Code c = codes.get(h);
            if (c == null) return json(400, "error", "invalid_grant");
            if (c.usedFor != null) { // used twice: someone else has it too
                revoke(c.usedFor);
                return json(400, "error", "invalid_grant");
            }
            if (v == null || !v.matches("[A-Za-z0-9._~-]{43,128}") || !same(c.challenge, s256(v)) || !c.client.equals(q.get("client_id"))
                    || to != null && !CALLBACK.equals(to)) return json(400, "error", "invalid_grant");
            List<JSONObject> all = grants();
            while (all.size() >= MAX_GRANTS) all.remove(0);
            JSONObject g = new JSONObject().put("id", hex(8)).put("client", c.client).put("made", now);
            all.add(g);
            put(saved, "grants", new JSONArray(all));
            c.usedFor = g.optString("id");
            openUntil = 0; // connected: the next one needs its own tap on "Add to Claude"
            return keys(g, null, now);
        }
        if ("refresh_token".equals(q.get("grant_type"))) {
            String h = hash(String.valueOf(q.get("refresh_token")));
            for (JSONObject g : grants()) for (JSONObject k : list(g, "refresh")) {
                if (!h.equals(k.optString("h"))) continue;
                if (!g.optString("client").equals(q.get("client_id"))) return json(400, "error", "invalid_grant");
                long spent = k.optLong("spent");
                // A phone's connection drops: Claude may ask again when the answer never arrived.
                boolean lost = spent > 0 && (now - spent < LOST_MS || !g.optBoolean("seen") && h.equals(g.optString("from")));
                if (spent > 0 && !lost) { // an old key again: stolen or not, it ends here
                    revoke(g.optString("id"));
                    return json(400, "error", "invalid_grant");
                }
                if (spent == 0) k.put("spent", now);
                return keys(g, h, now);
            }
            return json(400, "error", "invalid_grant");
        }
        return json(400, "error", "unsupported_grant_type");
    }

    /** New keys for one connection. from: the refresh key they were asked with. */
    private PrivateLink.Reply keys(JSONObject g, String from, long now) throws JSONException {
        String access = "twa_" + hex(32), refresh = "twr_" + hex(32);
        int n = g.optInt("n") + 1;
        List<JSONObject> as = list(g, "access"), rs = list(g, "refresh");
        for (Iterator<JSONObject> it = as.iterator(); it.hasNext(); ) if (it.next().optLong("until") <= now) it.remove();
        as.add(new JSONObject().put("h", hash(access)).put("until", now + ACCESS_MS).put("n", n));
        rs.add(new JSONObject().put("h", hash(refresh)));
        while (as.size() > MAX_KEYS) as.remove(0);
        while (rs.size() > MAX_KEYS) rs.remove(0);
        g.put("n", n).put("seen", false).put("from", from == null ? "" : from).put("access", new JSONArray(as)).put("refresh", new JSONArray(rs));
        save();
        return json(200, new JSONObject().put("access_token", access).put("token_type", "Bearer").put("expires_in", ACCESS_MS / 1000)
                .put("refresh_token", refresh).put("scope", "phone offline_access"));
    }

    private void revoke(String id) {
        List<JSONObject> all = grants();
        for (Iterator<JSONObject> it = all.iterator(); it.hasNext(); ) if (id.equals(it.next().optString("id"))) it.remove();
        put(saved, "grants", new JSONArray(all));
        save();
    }

    // ------------------------------------------------------------------ small things

    private Ask ask(String id) {
        Ask a = id == null ? null : asks.get(id);
        return a == null || a.until <= clock.getAsLong() ? null : a;
    }

    private void tidy(long now) {
        for (Iterator<Ask> it = asks.values().iterator(); it.hasNext(); ) if (it.next().until <= now) it.remove();
        for (Iterator<Code> it = codes.values().iterator(); it.hasNext(); ) if (it.next().until <= now) it.remove();
    }

    private List<JSONObject> grants() { return list(saved, "grants"); }

    private static List<JSONObject> list(JSONObject o, String key) {
        List<JSONObject> l = new ArrayList<>();
        JSONArray a = o.optJSONArray(key);
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) l.add(a.optJSONObject(i));
        return l;
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (JSONException e) {
            throw new AssertionError(e); // only for numbers that aren't numbers
        }
    }

    private void save() { store.save(saved.toString()); }

    /** The resource Claude names, if it names one, has to be this phone. */
    private static boolean thisPhone(String resource, String self) {
        return resource == null || resource.toLowerCase(Locale.ROOT).replaceAll("/$", "").equals(link(self));
    }

    /** a=b&c=d, or null when it's too long, unreadable or says something twice. */
    private static Map<String, String> form(String s) {
        Map<String, String> m = new HashMap<>();
        if (s == null || s.length() > 12000) return s == null ? m : null;
        try {
            for (String p : s.split("&")) {
                if (p.isEmpty()) continue;
                int i = p.indexOf('=');
                if (i > 0 && m.put(URLDecoder.decode(p.substring(0, i), "UTF-8"), URLDecoder.decode(p.substring(i + 1), "UTF-8")) != null) return null;
            }
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return null;
        }
        return m;
    }

    private static String cookie(String header) {
        if (header != null) for (String c : header.split(";")) if (c.trim().startsWith(COOKIE + "=")) return c.trim().substring(COOKIE.length() + 1);
        return null;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private String hex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return hex(b);
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String hash(String s) { return hex(sha256(s)); }

    static String s256(String verifier) { return Base64.getUrlEncoder().withoutPadding().encodeToString(sha256(verifier)); }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    private static PrivateLink.Reply json(int status, String key, String value) {
        JSONObject o = new JSONObject();
        put(o, key, value);
        return json(status, o);
    }

    private static PrivateLink.Reply json(int status, JSONObject o) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json");
        return new PrivateLink.Reply(status, h, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** A page in Thumbwire's look: no scripts, nothing loaded, and only fixed words, never something from the request. */
    private PrivateLink.Reply page(int status, String title, String text, String ask) {
        String open = ask == null ? "" : "<a class=\"b\" href=\"intent://allow/" + ask + "#Intent;scheme=thumbwire;package=" + appPackage + ";end\">OPEN THUMBWIRE</a>"
                + "<p class=\"s\">Your answer goes back to claude.ai. On a computer? This only works in the browser on your phone.</p>";
        String html = "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>Thumbwire</title><style>body{margin:0;background:#0c1a45;color:#fff;font:500 18px/1.45 Inter,system-ui,sans-serif}"
                + "main{max-width:420px;margin:0 auto;padding:56px 24px}h1{font-size:36px;line-height:1.1;font-weight:800;margin:0 0 16px}"
                + ".b{display:block;margin:32px 5px 28px 0;padding:18px;border:3px solid #fff;border-radius:12px;background:#2f6bff;color:#fff;"
                + "box-shadow:5px 5px 0 #fff;text-align:center;text-decoration:none;font-weight:800}.s{font-size:15px;color:#b9c3dc}</style>"
                + "<main><h1>" + title + "</h1><p>" + text + "</p>" + open + "</main></html>";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "text/html; charset=utf-8");
        h.put("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        return new PrivateLink.Reply(status, h, html.getBytes(StandardCharsets.UTF_8));
    }
}
