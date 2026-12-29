package dev.phonebridge.app.bridge;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONException;
import dev.phonebridge.app.Notify;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.phonebridge.app.ClipActivity;
import dev.phonebridge.app.ClipReader;
import dev.phonebridge.app.Reveal;
import dev.phonebridge.app.a11y.InAppA11y;

/** The MCP tools. Specs (names, descriptions, schemas) come from assets/tools.json, shared with the Python bridge. */
public final class Tools {
    final Context ctx;
    final Device dev;
    final Notifs notifs;
    final Audit audit;
    /** Masked values (placeholders) and the masking rules; every result passes through {@link #redact}. */
    public final MaskVault vault = new MaskVault();
    public final Redactor redactor = new Redactor(vault);
    public final AppPolicy policy;
    /** Claude's floating call card, swiped away before Thumbwire touches the screen. */
    final CallCard callCard;
    final Floating floating;
    final Press press;
    /** The line at the top of the phone that says what Claude is doing. */
    final NowLine now;
    private final JSONObject doingSpec;
    public final JSONArray specs;
    private final String instructions, asking, askingFinish;
    /** The server instructions of Thumbwire Lite. */
    public final String instructionsLite;
    /** Full or Lite: what Claude is offered and may call (Tiers decides which tool is which). */
    public final Flavor flavor;
    private final Map<String, JSONObject> byName = new LinkedHashMap<>();
    private long lastNew;

    public Tools(Context ctx, Device dev, Notifs notifs, Audit audit) throws Exception {
        this(ctx, dev, notifs, audit, new Flavor(ctx));
    }

    public Tools(Context ctx, Device dev, Notifs notifs, Audit audit, Flavor flavor) throws Exception {
        this(ctx, dev, notifs, audit, flavor, readSpecs(ctx));
    }

    private static JSONObject readSpecs(Context ctx) throws Exception {
        try (InputStream in = ctx.getAssets().open("tools.json")) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return new JSONObject(o.toString("UTF-8"));
        }
    }

    /** d: tools.json. Tests, which have no app file to read it from, come in here. */
    Tools(Context ctx, Device dev, Notifs notifs, Audit audit, Flavor flavor, JSONObject d) throws Exception {
        this.ctx = ctx;
        this.flavor = flavor;
        dev.directRoute = () -> flavor.lite;
        this.dev = dev;
        this.notifs = notifs;
        this.audit = audit;
        this.policy = new AppPolicy(ctx);
        this.callCard = new CallCard(dev, p -> policy.level(p) != AppPolicy.Level.BLOCKED);
        dev.callCard = callCard;
        this.floating = new Floating(dev, p -> policy.level(p) != AppPolicy.Level.BLOCKED);
        this.press = new Press(dev);
        redactor.opts = policy.options();
        dev.hideCodeBoxes = () -> redactor.opts.codes;
        this.now = new NowLine(InAppA11y.STRIP, redactor::hasSecret);
        specs = d.getJSONArray("tools");
        instructions = d.getString("instructions");
        asking = d.getString("asking");
        askingFinish = d.getString("asking_finish");
        instructionsLite = d.getString("instructions_lite");
        doingSpec = d.optJSONObject(NowLine.ARG);
        for (int i = 0; i < specs.length(); i++) byName.put(specs.getJSONObject(i).getString("name"), specs.getJSONObject(i));
    }

    public boolean has(String name) { return byName.containsKey(LookOnly.tool(name)); }

    /** The full app, where every tool is offered and runs. Thumbwire Lite has the Lite tools only. */
    public boolean full() { return !flavor.lite; }

    /** tools/list: everything (each tool also taking NowLine.ARG); in Thumbwire Lite the Lite tools only, described for Lite. */
    public JSONArray listing() throws JSONException {
        JSONArray l = Tiers.listing(specs, full());
        Assistant who = Assistant.now();
        if (who == Assistant.CHATGPT) l = LookOnly.split(l); // it asks before every tool that isn't marked as only looking
        if (who != Assistant.CLAUDE)
            for (int i = 0; i < l.length(); i++) l.getJSONObject(i).put("description", Assistant.say(l.getJSONObject(i).getString("description")));
        return full() ? NowLine.offer(l, doingSpec) : l;
    }

    /** The server instructions for this build, with the ask-first rule the user chose ({@link #FINISH}). */
    public String instructions() {
        return Assistant.say(full() ? instructions.replace("@ASKING@", finishes() ? askingFinish : asking) : instructionsLite)
                + (Assistant.now() != Assistant.CHATGPT ? "" : full() ? CHATGPT_NOTE : CHATGPT_NOTE_LITE);
    }

    /**
     * "Finish what I ask", off until the user turns it on: Thumbwire no longer tells Claude to ask
     * again before sending, booking, buying or entering a code that the user asked for. It changes
     * only what Thumbwire says; the assistant keeps whatever rules of its own it has.
     */
    public static final String FINISH = "finish_what_i_ask";

    public boolean finishes() { return full() && policy.option(FINISH, false); }

    /** ChatGPT asks for approval on the screen, also in voice, where saying yes doesn't count. */
    static final String CHATGPT_NOTE = "\nApprovals: ChatGPT may ask the user to approve a step before it runs. They approve by tapping on the "
            + "screen, also in voice, where saying yes isn't enough. Tell them so before the first such step, and get things done in few "
            + "steps: look with the tools that only look (screen, read_notifications, phone_data), and prefer one direct step (open_intent, "
            + "a notification reply, media) over many taps.";
    static final String CHATGPT_NOTE_LITE = "\nApprovals: ChatGPT may ask the user to approve a step before it runs. They approve by hand on "
            + "the phone, also in voice, where saying yes isn't enough. Tell them so before the first such step. Looking (read_notifications, "
            + "now_playing, phone_data) needs no approval.";

    // ------------------------------------------------------------------ results

    static JSONObject text(String s) throws JSONException {
        if (s.length() > 24000) s = s.substring(0, 24000) + "\n…(truncated)";
        return new JSONObject().put("type", "text").put("text", s);
    }

    static JSONObject ok(Object... parts) throws JSONException {
        JSONArray c = new JSONArray();
        for (Object p : parts) {
            if (p == null) continue;
            if (p instanceof JSONObject) c.put(p);
            else c.put(text(String.valueOf(p)));
        }
        return new JSONObject().put("content", c);
    }

    static void prepend(JSONObject r, String msg) {
        try {
            JSONArray c = r.optJSONArray("content");
            if (c == null) return;
            JSONArray n = new JSONArray().put(text(msg));
            for (int i = 0; i < c.length(); i++) n.put(c.get(i));
            r.put("content", n);
        } catch (JSONException ignored) {
        }
    }

    static JSONObject fail(String msg) throws JSONException {
        return new JSONObject().put("content", new JSONArray().put(text(msg))).put("isError", true);
    }

    static JSONObject image(Device.Shot s) throws JSONException {
        return new JSONObject().put("type", "image").put("data", Device.b64(s.data)).put("mimeType", s.mime);
    }

    static class Bad extends Exception { Bad(String m) { super(m); } }

    // ------------------------------------------------------------------ dispatch

    /** The app returnToWork brought back during the current call, so the reply can say so. */
    private final ThreadLocal<String> broughtBack = new ThreadLocal<>();
    /** The tool being run right now (null between calls): tells questions meant for the person that a tap came from Claude. */
    public static volatile String inCall;

    /** Answers lost with the connection (see Journal). */
    public final Journal journal = new Journal();

    /** A call that came over the relay; from is the relay client's name for it, null for a direct call; chat is Claude's session, if it said. */
    public JSONObject call(String name, JSONObject args, String from, String chat) {
        if (from == null) return call(name, args);
        return journal.run(from, chat, name, args, new Journal.Phone() {
            public JSONObject call(String tool, JSONObject a) { return Tools.this.call(tool, a); }

            public JSONObject look() { return full() && !dev.secureLocked() ? Tools.this.call("screen", new JSONObject()) : null; }

            public boolean locked() { return dev.secureLocked(); }
        });
    }

    public JSONObject call(String name, JSONObject args) {
        long started = System.currentTimeMillis();
        String[] status = {"ok"};
        String doing = NowLine.take(args);
        broughtBack.remove();
        try {
            String no = LookOnly.check(name, args);
            if (no != null) return fail(no);
        } catch (JSONException e) {
            return safeFail(name + " failed: " + e.getMessage());
        }
        name = LookOnly.tool(name);
        callCard.begin();
        floating.begin();
        dev.takeTouchNote();
        inCall = name;
        JSONObject r;
        try {
            r = run(name, args, doing, status);
        } finally {
            inCall = null;
        }
        String touch = dev.takeTouchNote();
        if (touch != null) prepend(r, touch);
        String card = callCard.note();
        if (card != null) prepend(r, card);
        String aside = floating.note();
        if (aside != null) prepend(r, aside);
        String back = broughtBack.get();
        broughtBack.remove();
        if (back != null && !name.equals("screen"))
            prepend(r, "(Brought " + dev.label(back) + " back to the front first: the " + Assistant.now().title + " app had come up, likely for an approval.)");
        int masked = name.equals("reveal_masked") ? 0 : redact(r, source(name));
        if (audit != null) audit.log(name, args, status[0] + (masked > 0 ? " · " + masked + " masked" : ""), System.currentTimeMillis() - started);
        return r;
    }

    /** Where a value in this tool's result came from, for the reveal prompt ("a code from Messages"). */
    String source(String tool) {
        switch (tool) {
            case "notifications": return "a notification";
            case "phone_data": return "your messages or contacts";
            case "clipboard": return "the clipboard";
            case "files": return "a file";
            default: {
                UiTree.Screen l = dev.last;
                return l != null && !l.focusPkg.isEmpty() ? dev.label(l.focusPkg) : "the screen";
            }
        }
    }

    /** Masks secrets in every text part of a result (in place). Returns how many values were masked. */
    int redact(JSONObject r, String source) {
        JSONArray c = r.optJSONArray("content");
        int[] n = {0};
        for (int i = 0; c != null && i < c.length(); i++) {
            JSONObject part = c.optJSONObject(i);
            if (part == null || !"text".equals(part.optString("type"))) continue;
            try {
                part.put("text", redactor.mask(part.optString("text"), source, n));
            } catch (JSONException ignored) {
            }
        }
        return n[0];
    }

    private JSONObject run(String name, JSONObject args, String doing, String[] statusOut) {
        String status = "ok";
        try {
            JSONObject spec = byName.get(name);
            if (spec == null) return fail("Unknown tool " + name + ".");
            if (!Tiers.allowed(name, args, full())) {
                status = "not-in-lite";
                return fail(Tiers.refusal(name));
            }
            // Locked-phone mode: while the phone is securely locked, only harmless things (see LockedMode).
            boolean locked = dev.secureLocked();
            if (locked) {
                String no = LockedMode.refusal(name, args);
                if (no != null) {
                    status = "locked-mode";
                    return fail(no);
                }
            }
            JSONObject schema = spec.getJSONObject("inputSchema");
            JSONObject props = schema.optJSONObject("properties");
            Set<String> allowed = new HashSet<>();
            if (props != null) { Iterator<String> it = props.keys(); while (it.hasNext()) allowed.add(it.next()); }
            List<String> unknown = new ArrayList<>(), missing = new ArrayList<>();
            Iterator<String> it = args.keys();
            while (it.hasNext()) { String k = it.next(); if (!allowed.contains(k)) unknown.add(k); }
            JSONArray req = schema.optJSONArray("required");
            for (int i = 0; req != null && i < req.length(); i++) if (args.isNull(req.getString(i))) missing.add(req.getString(i));
            if (!unknown.isEmpty() || !missing.isEmpty()) {
                status = "bad-args";
                return fail("Invalid arguments for " + name + ":" + (unknown.isEmpty() ? "" : " unknown " + unknown + ";")
                        + (missing.isEmpty() ? "" : " missing required " + missing + ";") + " allowed: " + allowed + ".");
            }
            UiTree.Screen seen = dev.last;
            now.start(name, args, doing, locked, seen == null || seen.focusPkg.isEmpty() ? null : dev.label(seen.focusPkg), dev::label);
            JSONObject r;
            try {
                r = dispatch(name, args);
            } finally {
                now.end(name.equals("open_app") && Assistant.now().isApp(args.optString("app")));
            }
            if (r.optBoolean("isError")) status = "error";
            return r;
        } catch (Device.Locked e) {
            status = "locked";
            // Lite has no unlock tool, so there the only way past the lock is the user.
            return safeFail(full() ? e.getMessage() : "The phone is locked. Ask the user to unlock it, then try again.");
        } catch (Bad | IllegalArgumentException e) {
            status = "error";
            return safeFail(e.getMessage());
        } catch (IOException e) {
            status = "error";
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            return safeFail(name + " failed: " + m);
        } catch (Exception e) {
            status = "crash";
            android.util.Log.e("Thumbwire", "tool " + name, e);
            return safeFail(name + " hit an internal error: " + e);
        } finally {
            statusOut[0] = status;
        }
    }

    private static JSONObject safeFail(String m) {
        try {
            return fail(m);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private JSONObject dispatch(String name, JSONObject a) throws Exception {
        switch (name) {
            case "phone_status": return status();
            case "screen": return screen(a);
            case "tap": return tap(a);
            case "type_text": return typeText(a);
            case "fill_masked": return fillMasked(a);
            case "reveal_masked": return revealMasked(a);
            case "scroll": return scroll(a);
            case "swipe": return swipe(a);
            case "press_key": return pressKey(a);
            case "unlock": return ok(dev.unlock(a.optString("pin", null)));
            case "open_app": return openApp(a);
            case "list_apps": return listApps(a);
            case "open_intent": return openIntent(a);
            case "notifications": return notifications(a);
            case "device_setting": return Settings2.run(this, a);
            case "media": return media(a);
            case "files": return files(a);
            case "phone_data": return phoneData(a);
            case "clipboard": return clipboard(a);
            case "wait": return waitFor(a);
            case "call": return CallsAndTimers.call(this, a);
            case "timer": return CallsAndTimers.timer(this, a);
            default: return fail("Unknown tool " + name);
        }
    }

    static String str(JSONObject a, String k) { return a.isNull(k) ? null : a.optString(k, null); }
    static boolean bool(JSONObject a, String k, boolean d) { return a.isNull(k) ? d : a.optBoolean(k, d); }

    // ------------------------------------------------------------------ observe

    String observe(int settleMs, String prefix, String before) {
        return observe(settleMs, prefix, before, true);
    }

    /** compare false: don't hold the new screen against the last reading (it may rightly be the same). */
    String observe(int settleMs, String prefix, String before, boolean compare) {
        return observe(settleMs, prefix, before, compare, null);
    }

    /** nothing: the reply's first line instead of prefix when the screen stayed the same. */
    String observe(int settleMs, String prefix, String before, boolean compare, String nothing) {
        Device.sleep(Math.max(0, settleMs));
        // In Lite, results never carry the screen: reading it is for the full app.
        if (!full()) return prefix;
        boolean bare = dev.last != null && dev.last.elements.isEmpty(); // nothing to read before either: don't wait for it
        if (!compare) before = null;
        else if (before == null && dev.last != null && !bare) before = dev.last.signature();
        try {
            UiTree.Screen scr = dev.dumpUi(false);
            // Re-read while the action is not visible yet (unchanged) or the next screen is still
            // being drawn (no elements: activity transitions briefly have no accessible window).
            for (int i = 0; i < (bare ? 1 : 4) && scr.hiddenWindow.isEmpty() && (scr.elements.isEmpty() || (before != null && scr.signature().equals(before))); i++) {
                Device.sleep(i < 2 ? 700 : 1200);
                scr = dev.dumpUi(false);
            }
            boolean same = before != null && scr.signature().equals(before);
            if (same && nothing != null && scr.hiddenWindow.isEmpty()) return nothing + "\nScreen now:\n" + fmt(scr, 150, null);
            String note = afterActionNote(same, !scr.hiddenWindow.isEmpty());
            return (prefix.isEmpty() ? "" : prefix + "\n") + note + "Screen now:\n" + fmt(scr, 150, null);
        } catch (Exception e) {
            return (prefix.isEmpty() ? "" : prefix + "\n") + "(Could not read the screen after the action: " + e.getMessage()
                    + ". Call screen with mode=screenshot.)";
        }
    }

    /**
     * The line after an action. A page that hides its content has no elements to compare, so the
     * same reading doesn't mean nothing happened: say it opened but can't be read (the screen
     * listing then says whether a screenshot can show it).
     */
    static String afterActionNote(boolean sameAsBefore, boolean hiddenPage) {
        if (hiddenPage) return "(A page is open that hides its content from Thumbwire, so Thumbwire can't read it or tell what changed.)\n";
        return sameAsBefore ? "(The screen looks unchanged after the action.)\n" : "";
    }

    // ------------------------------------------------------------------ privacy

    /** Formats a screen for Claude, following the app's privacy level (masking happens later, in redact). */
    public String fmt(UiTree.Screen scr, int max, String query) {
        AppPolicy.Level l = policy.level(scr.focusPkg);
        if (l == AppPolicy.Level.BLOCKED)
            return scr.header() + "\n(" + dev.label(scr.focusPkg) + " is blocked in Thumbwire's privacy settings, so " + Assistant.now().title + " can't see it. "
                    + "The user can change that in Thumbwire › Privacy.)";
        if (l == AppPolicy.Level.LABELS)
            return labelsOnly(scr).format(max, query) + "\n(" + dev.label(scr.focusPkg) + " shows labels only (privacy settings): buttons "
                    + "and field names, no text, values or screenshots. The user can change that in Thumbwire › Privacy.)";
        return scr.format(max, query);
    }

    static final Set<String> CONTROLS = new HashSet<>(java.util.Arrays.asList("Button", "Tab", "Checkbox", "Switch", "Toggle",
            "Radio", "Option", "Dropdown", "Slider", "Image"));

    /** Buttons and field names only: plain text, field values and list items' content are left out. */
    static UiTree.Screen labelsOnly(UiTree.Screen scr) {
        UiTree.Screen s = new UiTree.Screen();
        s.width = scr.width;
        s.height = scr.height;
        s.rotation = scr.rotation;
        s.keyboard = scr.keyboard;
        s.focusPkg = scr.focusPkg;
        s.takenAt = scr.takenAt;
        s.source = scr.source;
        s.windows = scr.windows;
        for (UiTree.Element e : scr.elements) {
            if (!e.interactive) continue;
            UiTree.Element c = e.copy();
            if (c.flags.contains("edit")) {
                c.text = "";
                c.parts.clear();
            } else if (!CONTROLS.contains(c.kind) && !shortLabel(c.label())) {
                // A list row or message: content. Short clickable text without digits is a label (a tab, a menu item).
                c.text = "";
                c.desc = "";
                c.parts.clear();
            }
            s.elements.add(c);
        }
        return s;
    }

    static boolean shortLabel(String s) {
        return !s.isEmpty() && s.length() <= 30 && !s.matches(".*\\d.*");
    }

    /** Areas to black out in a screenshot: password fields, and elements whose text holds a masked value. */
    List<int[]> redactBoxes(UiTree.Screen scr) {
        List<int[]> boxes = new ArrayList<>();
        if (scr == null) return boxes;
        for (UiTree.Element e : scr.elements) {
            if (e.flags.contains("password")) {
                boxes.add(e.b);
                continue;
            }
            if (redactor.hasSecret(e.text) || redactor.hasSecret(e.desc) || redactor.hasSecret(e.hint)) boxes.add(e.b);
            for (Object[] part : e.parts) if (redactor.hasSecret((String) part[0])) boxes.add((int[]) part[1]);
        }
        if (redactor.opts.codes) {
            for (UiTree.Element e : CodeBoxes.filled(scr)) boxes.add(e.b);
            for (UiTree.Element e : scr.elements) if (e.flags.contains("edit") && e.parts.stream().filter(p -> CodeBoxes.HIDDEN.equals(p[0])).count() >= 3) boxes.add(e.b);
        }
        return boxes;
    }

    /** The app in front (for privacy checks before acting). */
    String frontApp() {
        try {
            String fg = dev.foreground().get("package");
            if (fg != null) return fg;
        } catch (IOException ignored) {
        }
        UiTree.Screen l = dev.last;
        return l != null ? l.focusPkg : "";
    }

    Bad blocked(String pkg) {
        return new Bad(dev.label(pkg) + " is blocked in Thumbwire's privacy settings, so " + Assistant.now().title + " can't use it. The user can change that in "
                + "Thumbwire › Privacy.");
    }

    /** A notification line following its app's privacy level; null when the app is blocked. */
    String notifLine(Map<String, Object> n, long now) {
        String pkg = (String) n.get("pkg");
        AppPolicy.Level l = policy.level(pkg);
        if (l == AppPolicy.Level.BLOCKED) return null;
        if (l == AppPolicy.Level.LABELS)
            return "[" + dev.label(pkg) + "] notification (content hidden by privacy settings) " + "(" + Notifs.ago(t(n), now) + ")  key=" + n.get("key");
        return Notifs.format(n, dev.label(pkg), now);
    }

    // ------------------------------------------------------------------ status

    @SuppressWarnings("unchecked")
    /** In phone_status too: a chat that was already open read its instructions before the switch changed. */
    String finishLine() {
        return finishes() ? "Finish what I ask: on (the user's request covers sending, booking, ordering, confirming and codes; no second yes needed by Thumbwire)"
                : "Finish what I ask: off (ask before anything outward unless the user already said exactly that)";
    }

    JSONObject status() throws Exception {
        Map<String, Object> st = dev.screenState();
        Map<String, String> focus = (Map<String, String>) st.get("focus");
        String fg = focus.get("package");
        boolean kg = (Boolean) st.get("keyguard"), locked = (Boolean) st.get("secure"), awake = (Boolean) st.get("awake");
        boolean kb = false;
        try {
            if (full()) kb = dev.keyboardShown();
        } catch (Exception ignored) {
        }
        if (!full()) fg = null; // the app in front comes from the accessibility service, which Lite doesn't have
        StringBuilder s = new StringBuilder();
        s.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(") — ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss zzz (EEEE)", Locale.US).format(new Date())).append('\n');
        s.append("Screen: ").append(awake ? "on" : String.valueOf(st.get("wakefulness")).toLowerCase(Locale.ROOT))
                .append(locked ? ", LOCKED" : (kg ? ", lock screen (no PIN)" : ""));
        if (full()) s.append("; foreground: ").append(fg != null ? dev.label(fg) : focus.getOrDefault("system_window", "?"))
                .append(" (").append(fg == null ? "-" : fg).append("); keyboard ").append(kb ? "shown" : "hidden");
        s.append('\n');
        if (full()) s.append(finishLine()).append('\n');
        Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bi != null) {
            int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int bst = bi.getIntExtra(BatteryManager.EXTRA_STATUS, 1), plugged = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            int temp = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            String[] names = {"", "", "charging", "discharging", "not charging", "full"};
            String plug = plugged == 1 ? "AC" : plugged == 2 ? "USB" : plugged == 4 ? "wireless" : plugged == 8 ? "dock" : null;
            s.append("Battery ").append(scale > 0 ? level * 100 / scale : level).append("%")
                    .append(bst >= 2 && bst <= 5 ? " " + names[bst] : "").append(plug != null ? ", plugged " + plug : "")
                    .append(temp != Integer.MIN_VALUE ? ", " + temp / 10.0 + "°C" : "").append('\n');
        }
        android.content.ContentResolver cr = ctx.getContentResolver();
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        String ssid = null;
        s.append("Wi-Fi: ").append(wm != null && wm.isWifiEnabled() ? "on" : "off").append(ssid != null ? ", connected to " + ssid : "")
                .append("; internet via ").append(internetVia())
                .append("; airplane mode ").append(Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 ? "on" : "off")
                .append("; Bluetooth ").append(Settings.Global.getInt(cr, Settings.Global.BLUETOOTH_ON, 0) == 1 ? "on" : "off").append('\n');
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        int[] streams = {AudioManager.STREAM_RING, AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM, AudioManager.STREAM_NOTIFICATION};
        String[] snames = {"ring", "media", "alarm", "notification"};
        StringBuilder vol = new StringBuilder();
        for (int k = 0; k < streams.length; k++) {
            if (vol.length() > 0) vol.append(", ");
            vol.append(snames[k]).append(' ').append(am.getStreamVolume(streams[k])).append('/').append(am.getStreamMaxVolume(streams[k]));
        }
        int rm = am.getRingerMode();
        int filter = ((android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE)).getCurrentInterruptionFilter();
        s.append("Volume: ").append(vol).append("; ringer ").append(rm == 0 ? "silent" : rm == 1 ? "vibrate" : "normal")
                .append("; Do Not Disturb ").append(filter >= 1 && filter <= 4 ? Parse.ZEN[filter - 1] : "unknown").append('\n');
        List<String> media = new ArrayList<>();
        try {
            for (String m : playing()) media.add(m);
        } catch (Exception ignored) {
        }
        if (!media.isEmpty()) s.append("Media: ").append(String.join("; ", media)).append('\n');
        try {
            notifs.poll();
            int count = 0;
            for (Map<String, Object> n : notifs.current.values()) if (!Notifs.noise(n) && !Boolean.TRUE.equals(n.get("ongoing"))) count++;
            s.append("Notifications: ").append(count).append(" in the shade (use the notifications tool to read them)\n");
        } catch (Exception ignored) {
        }
        StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
        s.append("Storage: ").append(gb(fs.getAvailableBytes())).append(" free of ").append(gb(fs.getTotalBytes())).append('\n');
        s.append("Thumbwire: ");
        if (full()) s.append("accessibility ").append(dev.useCompanion() ? "on" : "OFF").append("; ");
        else s.append("Lite; ");
        s.append("notification access ").append(dev.companion.notificationsAvailable() ? "on" : "OFF");
        return ok(s.toString());
    }

    static String gb(long bytes) {
        return String.format(Locale.US, "%.1f GB", bytes / 1e9);
    }

    String internetVia() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities nc = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (nc == null) return "nothing (offline)";
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "mobile data";
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "a VPN";
        return "another network";
    }

    /** Active media sessions (needs Thumbwire's notification access). */
    List<MediaController> sessions() throws Bad {
        MediaSessionManager msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
        try {
            return msm.getActiveSessions(InAppA11y.listenerComponent(ctx));
        } catch (SecurityException e) {
            throw new Bad("Reading what's playing needs Thumbwire's notification access. " + Device.NOTIF_OFF);
        }
    }

    static String stateName(int st) {
        switch (st) {
            case PlaybackState.STATE_PLAYING: return "playing";
            case PlaybackState.STATE_PAUSED: return "paused";
            case PlaybackState.STATE_BUFFERING: return "buffering";
            case PlaybackState.STATE_STOPPED: return "stopped";
            default: return "";
        }
    }

    /** "App: state — title" for each session that is playing, paused or buffering. */
    List<String> playing() throws Bad {
        List<String> out = new ArrayList<>();
        for (MediaController mc : sessions()) {
            PlaybackState ps = mc.getPlaybackState();
            String st = ps == null ? "" : stateName(ps.getState());
            if (!(st.equals("playing") || st.equals("paused") || st.equals("buffering"))) continue;
            MediaMetadata md = mc.getMetadata();
            String title = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            out.add(dev.label(mc.getPackageName()) + ": " + st + " — " + (title == null ? "unknown title" : title + (artist == null ? "" : " by " + artist)));
        }
        return out;
    }

    // ------------------------------------------------------------------ screen

    JSONObject screen(JSONObject a) throws Exception {
        String mode = a.optString("mode", "elements");
        String query = str(a, "query");
        boolean incSys = bool(a, "include_system", false);
        List<Object> parts = new ArrayList<>();
        UiTree.Screen scr = null;
        // With the screen off, Android can still list the lock screen's elements, and a picture is only black.
        if (!dev.isAwake()) {
            Map<String, Object> st = dev.screenState();
            if (!(Boolean) st.get("awake"))
                return ok("The screen is off (" + st.get("wakefulness") + "). Press the 'wake' key first (press_key key=wake).");
        }
        String back = returnToWork();
        if (back != null) parts.add("(Brought " + dev.label(back) + " back to the front: the " + Assistant.now().title + " app had come up, likely for an approval.)");
        if (!mode.equals("screenshot")) {
            try {
                scr = dev.dumpUi(incSys);
                parts.add(fmt(scr, 180, query));
                if (scr.hiddenWindow.isEmpty() && scr.elements.isEmpty() && ctx.getPackageName().equals(scr.focusPkg))
                    parts.add("(Thumbwire's own invisible screen is in front: most likely Android's permission prompt that Thumbwire "
                            + "asked for. Android hides that prompt from accessibility, so only the user can answer it.)");
            } catch (IOException e) {
                Map<String, Object> st = dev.screenState();
                if (!(Boolean) st.get("awake"))
                    return ok("The screen is off (" + st.get("wakefulness") + "). Press the 'wake' key first (press_key key=wake).");
                parts.add("Element list unavailable (" + e.getMessage() + "). Showing a screenshot instead.");
                mode = "screenshot";
            }
            boolean awake = true;
            if (scr != null && (scr.elements.isEmpty() || !scr.hiddenWindow.isEmpty()) && mode.equals("elements")) {
                Map<String, Object> st = dev.screenState();
                awake = (Boolean) st.get("awake");
                if (!awake) return ok("The screen is off (" + st.get("wakefulness") + "). Use press_key key=wake first.");
            }
            // A page that hides its content from Thumbwire: show it as a picture right away,
            // unless the screen is off or its app can't be told.
            if (scr != null && mode.equals("elements")) {
                String step = hiddenPageStep(scr.hiddenWindow, scr.focusPkg, awake);
                if (step.equals("shot")) {
                    parts.add("Showing a screenshot instead.");
                    mode = "screenshot";
                } else if (!step.isEmpty()) parts.add(step);
            }
        }
        if (!mode.equals("elements")) {
            if (scr == null) {
                try { scr = dev.dumpUi(incSys); } catch (Exception ignored) {}
            }
            String pkg = scr != null ? scr.focusPkg : frontApp();
            if (scr != null && !scr.hiddenWindow.isEmpty() && (pkg == null || pkg.isEmpty())) {
                parts.add(UNKNOWN_APP_NOTE);
                return ok(parts.toArray());
            }
            AppPolicy.Level level = policy.level(pkg);
            if (level != AppPolicy.Level.NORMAL) {
                parts.add("(No screenshot: " + dev.label(pkg) + " is " + AppPolicy.describe(level) + " in Thumbwire's privacy settings.)");
                return ok(parts.toArray());
            }
            List<UiTree.Element> marks = null;
            if (bool(a, "marks", true) && scr != null) {
                marks = new ArrayList<>();
                for (UiTree.Element e : scr.elements) if (e.interactive) marks.add(e);
            }
            List<int[]> boxes = redactBoxes(scr);
            Device.Shot shot = dev.screenshot(a.optInt("max_dim", 1280), 70, marks, bool(a, "grid", false), boxes);
            parts.add(shot.note() + (boxes.isEmpty() ? "" : " " + boxes.size() + " area(s) are blacked out (passwords or masked values).")
                    + unmaskedNote(scr));
            parts.add(image(shot));
        }
        return ok(parts.toArray());
    }

    static final String UNKNOWN_APP_NOTE = "(No screenshot: this page hides its content and Thumbwire can't tell which app it "
            + "belongs to, so it can't check that app's privacy setting. Ask the user what the page shows, or go back and try "
            + "another route.)";

    /**
     * For a page that hides its content from Thumbwire: "shot" to show a screenshot instead, a
     * note to give instead when its app can't be told (so its privacy setting can't be checked),
     * or "" when the page isn't hidden or the screen is off (the caller then says to wake it:
     * a screenshot of an off screen is only black).
     */
    static String hiddenPageStep(String hidden, String pkg, boolean awake) {
        if (hidden == null || hidden.isEmpty() || !awake) return "";
        if (pkg == null || pkg.isEmpty()) return UNKNOWN_APP_NOTE;
        return "shot";
    }

    /** Masking works from the element list: on a page with none, nothing on the picture could be blacked out. */
    static String unmaskedNote(UiTree.Screen scr) {
        if (scr != null && scr.hiddenWindow.isEmpty()) return "";
        return " Nothing on this picture could be blacked out: Thumbwire couldn't read this page's text, so passwords or "
                + "codes on it may show.";
    }

    static final long WORK_APP_WINDOW_MS = 3 * 60_000;

    /**
     * Approving a tool call in the Claude or ChatGPT app brings that app to the front, which made
     * the approved action fail or land in the wrong app. When the app of the assistant that is
     * asking is in front and it was just working in another app (it read that app's screen in the
     * last 3 minutes), bring that app back first. Returns the app brought back, or null if nothing
     * changed.
     */
    String returnToWork() {
        UiTree.Screen l = dev.last;
        if (l == null || !Assistant.now().steppedInFrontOf(l.focusPkg, null)) return null;
        if (System.currentTimeMillis() - l.takenAt > WORK_APP_WINDOW_MS) return null;
        try {
            String fg = dev.foreground().get("package");
            if (fg == null || !Assistant.now().steppedInFrontOf(l.focusPkg, fg)) return null;
            Map<String, Object> r = dev.launch(l.focusPkg);
            if (!Boolean.TRUE.equals(r.get("opened"))) return null;
            Device.sleep(600); // let it finish drawing before the action lands on it
            broughtBack.set(l.focusPkg);
            return l.focusPkg;
        } catch (Exception e) {
            return null;
        }
    }

    UiTree.Element resolve(int id) throws Exception {
        UiTree.Screen scr = dev.last != null ? dev.last : dev.dumpUi(false);
        UiTree.Element e = scr.byId(id);
        if (e == null) throw new Bad("There is no element [" + id + "] on the last screen read. Call screen again.");
        if (System.currentTimeMillis() - scr.takenAt > 1500) {
            String fg = dev.foreground().get("package");
            if (fg != null && !scr.focusPkg.isEmpty() && !fg.equals(scr.focusPkg)) {
                // The Claude or ChatGPT app came to the front (an approval prompt): go back and find the element again.
                if (returnToWork() != null) {
                    UiTree.Element again = refind(e);
                    if (again != null) return again;
                    throw new Bad("Went back to " + dev.label(scr.focusPkg) + ", but element [" + id + "] isn't there any more. "
                            + "Call screen again and use the new ids.");
                }
                throw new Bad("The screen changed since it was read (now " + fg + "). Call screen again and use the new ids.");
            }
        }
        return e;
    }

    /**
     * Finds an element again on a fresh read of the screen (it moved, or the app was brought back).
     * An app that has just come back may still be laying out, so this looks a few times.
     */
    UiTree.Element refind(UiTree.Element el) throws Exception {
        long end = System.currentTimeMillis() + 2500;
        while (true) {
            UiTree.Element c = match(dev.dumpUi(false), el);
            if (c != null || System.currentTimeMillis() > end) return c;
            Device.sleep(400);
        }
    }

    /** The same element on another read: same kind and full label, else same own text, else same resource id. */
    static UiTree.Element match(UiTree.Screen scr, UiTree.Element el) {
        String full = el.label();
        if (!full.isEmpty())
            for (UiTree.Element c : scr.elements) if (c.kind.equals(el.kind) && c.label().equals(full)) return c;
        // List items often carry their text in parts ("Display | Dark theme, font size, brightness").
        String own = !el.text.isEmpty() ? el.text : !el.desc.isEmpty() ? el.desc : el.parts.isEmpty() ? "" : (String) el.parts.get(0)[0];
        if (!own.isEmpty())
            for (Object[] m : scr.find(own, true)) if (((UiTree.Element) m[1]).kind.equals(el.kind)) return (UiTree.Element) m[1];
        if (!el.rid.isEmpty())
            for (UiTree.Element c : scr.elements) if (c.rid.equals(el.rid) && c.kind.equals(el.kind)) return c;
        return null;
    }

    UiTree.Element uncover(UiTree.Element el) throws Exception {
        if (el.hiddenBy.equals("keyboard")) {
            dev.key("back", 1, false);
            Device.sleep(500);
            UiTree.Element again = refind(el);
            if (again == null) throw new Bad("The keyboard was covering that element; after closing it the element is gone. Call screen again.");
            return again;
        }
        if (el.underFloating) return el; // reach() gets past the floating window, or refuses
        if (!el.hiddenBy.isEmpty()) throw new Bad("Element [" + el.id + "] is covered by '" + el.hiddenBy + "'. Deal with that first (read the screen).");
        return el;
    }

    /** Where a touch reaches the control: a floating window over it is avoided or moved first. Throws when it can't. */
    int[] reach(UiTree.Element e, int x, int y) throws Bad {
        callCard.notUnder(x, y);
        if (e.inFloating) return new int[]{x, y};
        List<int[]> others = new ArrayList<>();
        UiTree.Screen scr = dev.last;
        if (scr != null) for (UiTree.Element o : scr.elements) if (o != e && o.id != e.id && o.interactive && !o.inFloating) others.add(o.b);
        // On a slider, a web page or a list, another spot means something else: only this one will do.
        int[] p = floating.reach(ONE_SPOT.contains(e.kind) ? new int[]{x - 20, y - 20, x + 20, y + 20} : e.b, x, y, e.underFloating, others);
        if (p[0] != x || p[1] != y) callCard.notUnder(p[0], p[1]);
        return p;
    }

    static final Set<String> ONE_SPOT = new HashSet<>(java.util.Arrays.asList("Slider", "Rating", "Progress", "Web", "List", "Grid", "Scroll", "Pager"));

    Object[] pick(String text, Integer index, boolean exact) throws Exception {
        UiTree.Screen scr = null;
        List<Object[]> m = new ArrayList<>();
        // The screen may still be loading or changing: look a few times before saying it isn't there.
        for (int attempt = 0; attempt < 3 && m.isEmpty() && (scr == null || scr.hiddenWindow.isEmpty()); attempt++) {
            if (attempt > 0) Device.sleep(800);
            scr = dev.dumpUi(false);
            m = scr.find(text, exact);
        }
        if (m.isEmpty()) throw new Bad("Nothing on screen matches \"" + text + "\" (looked 3 times over 2 seconds).\n" + fmt(scr, 60, null));
        if (index != null) {
            if (index < 0 || index >= m.size()) throw new Bad("index " + index + " out of range: " + m.size() + " matches");
            return m.get(index);
        }
        Object[] best = m.get(0);
        List<String> ties = new ArrayList<>();
        for (int i = 1; i < m.size(); i++)
            if (((Integer) m.get(i)[0]).equals(best[0]) && ((UiTree.Element) m.get(i)[1]).id != ((UiTree.Element) best[1]).id)
                ties.add(((UiTree.Element) m.get(i)[1]).line());
        if (!ties.isEmpty())
            throw new Bad("\"" + text + "\" matches several elements equally well. Tap by element id instead:\n"
                    + ((UiTree.Element) best[1]).line() + "\n" + String.join("\n", ties.subList(0, Math.min(8, ties.size()))));
        return best;
    }

    // ------------------------------------------------------------------ touch

    /** After going to the home screen or an app: a call card that came up with it goes first, then the screen is read. */
    JSONObject arrived(String msg, boolean obs, int settleMs) throws Exception {
        if (obs) Device.sleep(settleMs);
        if (full()) callCard.clear();
        return ok(obs ? observe(0, msg, null) : msg);
    }

    JSONObject tap(JSONObject a) throws Exception {
        boolean obs = bool(a, "observe", true);
        dev.ensureReady(false);
        if (a.isNull("element")) returnToWork();
        callCard.clear();
        int px, py;
        String what;
        UiTree.Element on = null;
        if (!a.isNull("element")) {
            UiTree.Element e = uncover(resolve(a.getInt("element")));
            px = e.cx(); py = e.cy(); what = e.line(); on = e;
            if (CallCard.CALL_APPS.contains(e.pkg)) callCard.notWhereItWas(px, py); // it was on the card itself
        } else if (str(a, "text") != null) {
            Object[] p = pick(a.getString("text"), a.isNull("index") ? null : a.getInt("index"), bool(a, "exact", false));
            UiTree.Element e = (UiTree.Element) p[1];
            px = (Integer) p[2]; py = (Integer) p[3];
            if (!e.hiddenBy.isEmpty()) { e = uncover(e); px = e.cx(); py = e.cy(); }
            what = e.line();
            on = e;
        } else if (!a.isNull("x") && !a.isNull("y")) {
            int[] p = dev.toDevice(a.getDouble("x"), a.getDouble("y"), a.optString("coords", "device"));
            int[] d = dev.displaySize();
            if (p[0] < 0 || p[1] < 0 || p[0] >= d[0] || p[1] >= d[1]) return fail("(" + p[0] + "," + p[1] + ") is outside the screen (" + d[0] + "x" + d[1] + ").");
            px = p[0]; py = p[1]; what = "(" + px + "," + py + ")";
            callCard.notWhereItWas(px, py);
        } else {
            return fail("Say what to tap: element, text, or x and y.");
        }
        // The screen right before the touch, to tell whether the touch changed anything.
        UiTree.Screen seen = obs ? seenNow() : null;
        String before = seen == null ? null : seen.signature();
        boolean toFloating;
        if (on == null) {
            callCard.notUnder(px, py);
            toFloating = floating.notUnderUnlessMeant(px, py);
        } else {
            int[] p = reach(on, px, py);
            px = p[0]; py = p[1];
            toFloating = on.inFloating;
        }
        String verb;
        boolean hold = bool(a, "long_press", false), twice = !hold && bool(a, "double", false);
        // Some lists ignore every touch that isn't a real finger's: those are pressed through the control's own action.
        Press.Way way = twice || toFloating || !full() ? null : press.choose(on, px, py, hold, seen);
        if (way != null && way.action && !press.did(way, hold, before)) way.action = false; // nothing was pressed: a touch, as always
        boolean touched = way == null || !way.action;
        if (hold) { if (touched) dev.longPress(px, py, a.optInt("duration_ms", 800)); verb = "Long-pressed"; }
        else if (twice) { dev.doubleTap(px, py); verb = "Double-tapped"; }
        else { if (touched) dev.tap(px, py); verb = "Tapped"; }
        what += " at (" + px + "," + py + ")";
        if (!obs) return ok(verb + " " + what + ". (Not checked: observe was off, so Thumbwire can't say whether it changed anything.)");
        String nothing = "NOTHING CHANGED on the screen after Thumbwire touched ";
        String said = observe(600, verb + " " + what + ".", before, before != null && !toFloating, seen != null && seen.mayHideChanges()
                ? verb + " " + what + ". (Thumbwire sees no change, but this page doesn't show it everything, so the touch may well have worked. "
                + "Look with screen mode=screenshot before touching it again.)"
                : nothing + what
                + ", so it may have done nothing. Look with screen mode=screenshot before touching it again, above all if it sends or pays."
                + (way == null ? "" : way.advice()));
        press.result(way, before, said.startsWith(nothing));
        return ok(said);
    }

    /** What the screen shows at this moment, to compare with after an action; null when it can't be read. */
    private UiTree.Screen seenNow() {
        if (!full()) return null;
        UiTree.Screen last = dev.last;
        // A page Thumbwire couldn't read a moment ago (a game, a camera): asking again only takes time.
        if (last != null && (!last.hiddenWindow.isEmpty() || last.elements.isEmpty())) return null;
        try {
            UiTree.Screen scr = dev.dumpUi(false);
            return scr.hiddenWindow.isEmpty() && !scr.elements.isEmpty() ? scr : null;
        } catch (IOException e) {
            return null;
        }
    }

    JSONObject typeText(JSONObject a) throws Exception {
        return typeInto(a, a.getString("text"), null, false);
    }

    JSONObject fillMasked(JSONObject a) throws Exception {
        MaskVault.Entry e = vault.get(a.getString("placeholder"));
        if (e == null) return fail("There's no masked value " + a.getString("placeholder") + " (placeholders expire after 10 minutes). "
                + "Read the screen, notification or message again to get a fresh one.");
        return typeInto(a, e.value, "[" + e.id + "]", e.kind.equals("code"));
    }

    JSONObject revealMasked(JSONObject a) throws Exception {
        MaskVault.Entry e = vault.get(a.getString("placeholder"));
        if (e == null) return fail("There's no masked value " + a.getString("placeholder") + " (placeholders expire after 10 minutes).");
        String what = e.kind.equals("code") ? "a code" : e.kind.equals("card") ? "a card number" : e.kind.equals("iban") ? "an IBAN"
                : e.kind.equals("account") ? "an account number" : e.kind.equals("id") ? "an ID number" : e.kind.equals("email") ? "an email address"
                : e.kind.equals("phone") ? "a phone number" : "a value";
        String reason = a.getString("reason").trim();
        if (reason.length() > 200) reason = reason.substring(0, 200) + "…";
        boolean ok = Reveal.ask(ctx, Assistant.now().title + " wants to see " + what,
                "From " + (e.source.isEmpty() ? "your phone" : e.source) + ". " + Assistant.now().title + " says: \"" + reason + "\". Allow once?", 60000);
        if (!ok) return fail("The user didn't allow it (denied, or no answer within 60 seconds). Don't ask again unless the user says so.");
        return ok("The user allowed it once. " + e.id + " = " + e.value + "\nTreat it as private: don't repeat it beyond what the user asked.");
    }

    /**
     * Puts a masked value into a row of one-character boxes, or returns null when the screen has no
     * such row for it. meant: the field it should go to, or null when nothing says.
     */
    private JSONObject fillBoxes(UiTree.Screen scr, UiTree.Element meant, String value, String maskedAs, boolean code, boolean submit, boolean obs) throws Exception {
        List<UiTree.Element> boxes = null;
        String text = value;
        for (String t : CodeBoxes.spellings(value, code)) {
            boxes = CodeBoxes.find(scr, t.length(), meant);
            text = t;
            if (boxes != null) break;
        }
        if (boxes == null) return null;
        int n = boxes.size();
        for (int i = 0; i < n; i++) {
            UiTree.Element box = boxes.get(i);
            try {
                // Many pages go on by themselves after the last character. Then Android may say that the
                // box refused it, and a second try would type into whatever is there now.
                dev.typeText(text.substring(i, i + 1), false, true, box.b, i < n - 1);
            } catch (IOException e) {
                List<UiTree.Element> now = CodeBoxes.find(dev.dumpUi(false), n, null);
                if (now == null && i == n - 1) break;
                if (now != null && box.text.trim().isEmpty() && !now.get(i).text.trim().isEmpty()) continue; // it is in there after all
                return fail("Filled " + i + " of the " + n + " boxes for " + maskedAs + ", then stopped: " + e.getMessage()
                        + ". Read the screen before trying again.");
            }
        }
        String msg = "Filled " + maskedAs + " into " + n + " boxes, one character each";
        // Enter only while the boxes are still there: on the next page it could press something else.
        if (submit) {
            Device.sleep(300);
            if (CodeBoxes.find(dev.dumpUi(false), n, null) == null) msg += ". The page went on by itself, so Enter wasn't pressed";
            else {
                try {
                    dev.typeText("", true, false, null);
                    msg += ", then pressed Enter";
                } catch (IOException e) {
                    msg += ", so don't fill them again. " + e.getMessage().replaceAll("\\.$", "");
                }
            }
        }
        msg += ".";
        return ok(obs ? observe(600, msg, null) : msg);
    }

    /** type_text and fill_masked: find and focus the field, type, and describe it without the value when masked. code: the value is a one-time code. */
    JSONObject typeInto(JSONObject a, String text, String maskedAs, boolean code) throws Exception {
        boolean obs = bool(a, "observe", true);
        dev.ensureReady(false);
        if (a.isNull("element")) returnToWork();
        String front = frontApp();
        if (policy.level(front) == AppPolicy.Level.BLOCKED) throw blocked(front);
        callCard.clear();
        // Before any new read, which gives the elements new ids.
        UiTree.Element named = a.isNull("element") ? null : resolve(a.getInt("element"));
        UiTree.Element target = null;
        // With no field named, before anything else is looked for; with a field named, once it is found.
        boolean byName = named == null && str(a, "field") != null;
        if (maskedAs != null && !byName) {
            UiTree.Screen now = dev.dumpUi(false);
            UiTree.Element meant = named;
            if (meant == null) for (UiTree.Element e : now.elements) if (e.flags.contains("edit") && e.flags.contains("focused")) { meant = e; break; }
            JSONObject r = fillBoxes(now, meant, text, maskedAs, code, bool(a, "submit", false), obs);
            if (r != null) return r;
        }
        if (named != null) target = uncover(named);
        else if (str(a, "field") != null) {
            UiTree.Screen scr = null;
            // The field may still be appearing (a screen that is loading): look a few times.
            for (int attempt = 0; attempt < 3 && target == null && (scr == null || scr.hiddenWindow.isEmpty()); attempt++) {
                if (attempt > 0) Device.sleep(800);
                scr = dev.dumpUi(false);
                List<Object[]> c = scr.find(a.getString("field"), false);
                for (Object[] m : c) if (((UiTree.Element) m[1]).flags.contains("edit")) { target = (UiTree.Element) m[1]; break; }
                if (target == null && !c.isEmpty()) target = (UiTree.Element) c.get(0)[1];
            }
            if (target == null) return fail("No text field matching \"" + a.getString("field") + "\" (looked 3 times over 2 seconds).\n" + fmt(scr, 50, null));
            if (maskedAs != null) {
                JSONObject r = fillBoxes(scr, target.flags.contains("edit") ? target : CodeBoxes.nearestField(scr, target), text, maskedAs, code, bool(a, "submit", false), obs);
                if (r != null) return r;
            }
        } else {
            UiTree.Screen scr = dev.dumpUi(false);
            for (UiTree.Element e : scr.elements) if (e.flags.contains("edit") && e.flags.contains("focused")) { target = e; break; }
            if (target == null) {
                List<UiTree.Element> fields = new ArrayList<>();
                for (UiTree.Element e : scr.elements) if (e.flags.contains("edit") && e.hiddenBy.isEmpty()) fields.add(e);
                if (fields.size() == 1) target = fields.get(0);
                else if (!dev.keyboardShown()) {
                    StringBuilder l = new StringBuilder();
                    for (UiTree.Element e : fields.subList(0, Math.min(10, fields.size()))) l.append(e.line()).append('\n');
                    return fail("No text field is focused. Pass element=<id> of the field to type into:\n" + (l.length() == 0 ? "(no text fields visible)" : l));
                }
            }
        }
        if (target != null) {
            if (!target.hiddenBy.isEmpty()) target = uncover(target);
            if (!target.flags.contains("focused")) {
                int[] p = reach(target, target.cx(), target.cy());
                dev.tap(p[0], p[1]);
                Device.sleep(500);
            }
        }
        // Replace by default: whatever the field shows (a placeholder such as "Message", or old
        // text) is not kept. append=true adds after the existing text. clear=false is the old
        // spelling of append=true.
        boolean append = a.has("append") ? bool(a, "append", false) : (a.has("clear") && !bool(a, "clear", true));
        boolean submit = bool(a, "submit", false);
        if (maskedAs != null) append = false;
        if (maskedAs != null && code) text = CodeBoxes.oneField(text);
        String method = dev.typeText(text, submit, !append, target != null ? target.b : null);
        String shown = maskedAs != null ? maskedAs : text.length() <= 60 ? text : text.substring(0, 57) + "…";
        String msg = (text.isEmpty() ? "Cleared the field" : (maskedAs != null ? "Filled " : "Typed ") + (maskedAs != null ? shown : "\"" + shown + "\"")
                + " (" + text.length() + " chars, " + (append ? "after the existing text" : "replacing the field's content") + ")") + " via " + method
                + (!submit ? "" : method.endsWith(Device.WENT_ON) ? ", so Enter wasn't pressed" : ", then pressed Enter") + ".";
        return ok(obs ? observe(600, msg, null) : msg);
    }

    JSONObject scroll(JSONObject a) throws Exception {
        boolean obs = bool(a, "observe", true);
        String dir = a.getString("direction");
        dev.ensureReady(false);
        if (a.isNull("element")) returnToWork();
        callCard.clear();
        int[] region = null;
        boolean onFloating = false;
        if (!a.isNull("element")) {
            UiTree.Element e = resolve(a.getInt("element"));
            region = e.b;
            onFloating = e.inFloating;
        }
        UiTree.Screen scr = dev.dumpUi(false);
        if (region == null) {
            UiTree.Element best = null;
            for (UiTree.Element e : scr.elements)
                if (e.flags.contains("scroll") && e.hiddenBy.isEmpty() && (best == null || UiTree.area(e.b) > UiTree.area(best.b))) best = e;
            if (best != null) region = best.b;
        }
        int[] d = dev.displaySize();
        if (region == null || UiTree.area(region) < 20000) region = new int[]{0, (int) (d[1] * 0.12), d[0], (int) (d[1] * 0.88)};
        if (scr.keyboard != null && (dir.equals("down") || dir.equals("up"))) region = new int[]{region[0], region[1], region[2], Math.min(region[3], scr.keyboard[1])};
        String amount = a.optString("amount", "page");
        double frac = amount.equals("small") ? 0.25 : amount.equals("half") ? 0.45 : 0.7;
        int dur = amount.equals("fling") ? 120 : 450;
        final int[] rg = region;
        int mx = (rg[0] + rg[2]) / 2, my = (rg[1] + rg[3]) / 2, hh = rg[3] - rg[1], ww = rg[2] - rg[0];
        boolean upDown = dir.equals("down") || dir.equals("up");
        int[] from = dir.equals("down") ? new int[]{mx, (int) (my + hh * frac / 2)} : dir.equals("up") ? new int[]{mx, (int) (my - hh * frac / 2)}
                : dir.equals("right") ? new int[]{(int) (mx + ww * frac / 2), my} : new int[]{(int) (mx - ww * frac / 2), my};
        // A floating window over the middle: scroll beside it, else move it.
        if (!onFloating) from = floating.start(from[0], from[1], rg, upDown);
        final int cx = upDown ? from[0] : mx, cy = upDown ? my : from[1];
        callCard.notUnder(from[0], from[1]);
        Runnable[] one = new Runnable[1];
        IOException[] err = new IOException[1];
        one[0] = () -> {
            try {
                switch (dir) {
                    case "down": dev.swipe(cx, (int) (cy + hh * frac / 2), cx, (int) (cy - hh * frac / 2), dur); break;
                    case "up": dev.swipe(cx, (int) (cy - hh * frac / 2), cx, (int) (cy + hh * frac / 2), dur); break;
                    case "right": dev.swipe((int) (cx + ww * frac / 2), cy, (int) (cx - ww * frac / 2), cy, dur); break;
                    default: dev.swipe((int) (cx - ww * frac / 2), cy, (int) (cx + ww * frac / 2), cy, dur); break;
                }
            } catch (IOException e) {
                err[0] = e;
            }
        };
        String until = str(a, "until_text");
        if (until != null) {
            int limit = Math.max(1, Math.min(a.optInt("max_scrolls", 10), 30));
            UiTree.Screen before = scr;
            for (int i = 0; i <= limit; i++) {
                for (Object[] m : before.find(until, false)) {
                    UiTree.Element e = (UiTree.Element) m[1];
                    if (e.hiddenBy.isEmpty()) return ok("Found \"" + until + "\" after " + i + " scroll(s): " + e.line(), "Screen now:\n" + fmt(before, 150, null));
                }
                if (i == limit) break;
                one[0].run();
                if (err[0] != null) throw err[0];
                Device.sleep(600);
                UiTree.Screen after = dev.dumpUi(false);
                if (after.signature().equals(before.signature()))
                    return ok("\"" + until + "\" not found: end of the list reached after " + (i + 1) + " scroll(s).", "Screen now:\n" + fmt(after, 150, null));
                before = after;
            }
            return ok("\"" + until + "\" not found after " + limit + " scrolls.", "Screen now:\n" + fmt(before, 150, null));
        }
        String sig = scr.signature();
        one[0].run();
        if (err[0] != null) throw err[0];
        if (!obs) return ok("Scrolled " + dir + ".");
        Device.sleep(600);
        UiTree.Screen after = dev.dumpUi(false);
        return ok("Scrolled " + dir + ": " + (after.signature().equals(sig) ? "end reached (nothing moved)" : "moved") + ".", "Screen now:\n" + fmt(after, 150, null));
    }

    JSONObject swipe(JSONObject a) throws Exception {
        boolean obs = bool(a, "observe", true);
        dev.ensureReady(false);
        returnToWork();
        callCard.clear();
        String coords = a.optString("coords", "device");
        String msg;
        if (a.optJSONArray("strokes") != null) {
            JSONArray in = a.getJSONArray("strokes"), conv = new JSONArray();
            for (int i = 0; i < in.length(); i++) {
                JSONObject s = in.getJSONObject(i);
                JSONArray pts = s.getJSONArray("points"), out = new JSONArray();
                for (int j = 0; j < pts.length(); j++) {
                    int[] p = dev.toDevice(pts.getJSONArray(j).getDouble(0), pts.getJSONArray(j).getDouble(1), coords);
                    if (j == 0) callCard.notWhereItWas(p[0], p[1]);
                    out.put(new JSONArray().put(p[0]).put(p[1]));
                }
                conv.put(new JSONObject().put("points", out).put("start", s.optInt("start", 0)).put("duration", s.optInt("duration", 300)));
            }
            String outcome = dev.gesture(conv);
            if (outcome.equals("not_dispatched")) return fail("Android didn't accept the gesture (the screen may be off or locked).");
            msg = "Performed a " + conv.length() + "-finger gesture." + (outcome.equals("completed") ? ""
                    : " Android reported it as interrupted, so it may not have finished. Check the screen before trying again.");
        } else {
            if (a.isNull("x1") || a.isNull("y1") || a.isNull("x2") || a.isNull("y2")) return fail("Give x1, y1, x2, y2 (or strokes).");
            int[] p1 = dev.toDevice(a.getDouble("x1"), a.getDouble("y1"), coords), p2 = dev.toDevice(a.getDouble("x2"), a.getDouble("y2"), coords);
            int ms = a.optInt("duration_ms", 300);
            callCard.notWhereItWas(p1[0], p1[1]);
            dev.swipe(p1[0], p1[1], p2[0], p2[1], ms);
            msg = "Swiped (" + p1[0] + "," + p1[1] + ") -> (" + p2[0] + "," + p2[1] + ") in " + ms + "ms.";
        }
        return ok(obs ? observe(600, msg, null) : msg);
    }

    static final Set<String> NAV = new HashSet<>(java.util.Arrays.asList("back", "home", "recents", "app_switch", "enter", "notifications",
            "quick_settings", "collapse", "search", "menu", "tab", "escape", "power_menu"));
    static final Set<String> NO_WAKE = new HashSet<>(java.util.Arrays.asList("wake", "sleep", "lock", "power", "volume_up", "volume_down",
            "mute", "play_pause", "next", "previous", "play", "pause", "stop"));

    /** Keys that act on the app in front (unlike home, recents or volume), so they go back to the work app first. */
    static final Set<String> IN_APP_KEYS = new HashSet<>(java.util.Arrays.asList("back", "enter", "delete", "backspace", "forward_delete",
            "tab", "escape", "space", "select_all", "copy", "paste", "cut", "move_home", "move_end", "up", "down", "left", "right",
            "search", "menu", "page_up", "page_down"));

    JSONObject pressKey(JSONObject a) throws Exception {
        String key = a.getString("key");
        String k = key.trim().toLowerCase(Locale.ROOT);
        if (!NO_WAKE.contains(k)) dev.ensureReady(k.equals("notifications") || k.equals("quick_settings") || k.equals("collapse") || k.equals("power_menu"));
        if (IN_APP_KEYS.contains(k)) returnToWork();
        int times = a.optInt("times", 1);
        String out = dev.key(key, times, bool(a, "long_press", false)).trim();
        String msg = "Pressed " + key + (times > 1 ? " x" + times : "") + "." + (out.isEmpty() ? "" : " " + out);
        boolean obs = bool(a, "observe", NAV.contains(k));
        if (k.equals("home") || k.equals("recents") || k.equals("app_switch")) return arrived(msg, obs, 600);
        return ok(obs ? observe(600, msg, null) : msg);
    }

    // ------------------------------------------------------------------ apps & intents

    JSONObject openApp(JSONObject a) throws Exception {
        String name = a.getString("app").trim();
        String pkg = null;
        if (name.matches("[A-Za-z][\\w]*(\\.[\\w]+)+")) {
            try { ctx.getPackageManager().getPackageInfo(name, 0); pkg = name; } catch (Exception ignored) {}
        }
        if (pkg == null) {
            List<String[]> m = dev.matchApp(name);
            if (m.isEmpty()) return fail("No installed app matches \"" + name + "\". It may not be installed"
                    + (full() ? ": offer to search the Play Store (open_intent url=\"market://search?q=" + name + "\")." : "."));
            int top = Integer.parseInt(m.get(0)[2]);
            int second = m.size() > 1 ? Integer.parseInt(m.get(1)[2]) : -1000;
            if (top >= 550 && (top - second >= 100 || top >= 900)) pkg = m.get(0)[0];
            else {
                StringBuilder l = new StringBuilder();
                for (String[] x : m) l.append("- ").append(x[1]).append(" (").append(x[0]).append(")\n");
                return fail("\"" + name + "\" could be several apps. Call again with the package name:\n" + l);
            }
        }
        dev.ensureReady(false);
        // Opening it from the home screen or app drawer taps the screen: not in Lite.
        Map<String, Object> r = dev.launch(pkg, full());
        String via = String.valueOf(r.get("via"));
        Object note = r.get("route_note");
        if (!full()) { // Lite: say only whether it opened, never which app is in front (that's the screen)
            if (Boolean.TRUE.equals(r.get("opened"))) return ok("Opened " + dev.label(pkg) + " (" + pkg + ").");
            Object how = r.get("direct");
            return ok(how instanceof Notify.Opened ? Notify.said((Notify.Opened) how, dev.label(pkg) + " (" + pkg + ")")
                    : "Asked Android to open " + dev.label(pkg) + " (" + pkg + "). Thumbwire can't confirm it here, so ask the user if it came up.");
        }
        boolean opened = Boolean.TRUE.equals(r.get("opened"));
        String msg = openMessage(dev.label(pkg), pkg, opened, via, Boolean.TRUE.equals(r.get("tried_visible")),
                note == null ? null : note.toString(), String.valueOf(r.get("foreground")));
        boolean obs = bool(a, "observe", true);
        // An app that opened can show the very screen Thumbwire last read in it (the user left it and
        // Claude opens it again): that isn't "unchanged", so don't compare with the old reading.
        if (CallCard.CALL_APPS.contains(pkg)) return ok(obs ? observe(900, msg, null, !opened) : msg); // back to the call itself
        if (obs) Device.sleep(900);
        if (full()) callCard.clear();
        return ok(obs ? observe(0, msg, null, !opened) : msg);
    }

    /** open_app's reply line (full app): whether it opened, and by which route, as it happened. */
    static String openMessage(String label, String pkg, boolean opened, String via, boolean triedVisible, String note, String foreground) {
        long secs = Device.LAUNCH_MOTION_MS / 1000;
        if (!opened) return "Asked Android to open " + pkg + "; the foreground app is now " + foreground + " (it may still be loading"
                + (note != null ? "; " + note : "") + ").";
        return "Opened " + label + " (" + pkg + ")"
                + (!"launch".equals(via) ? ": Android didn't start it within " + secs + " seconds, so Thumbwire tapped its icon on the " + via + "."
                : triedVisible ? " (Android was slow to start it; Thumbwire went to the home screen to open it"
                + (note != null ? ", but " + note : "") + ", then asked Android again)." : ".");
    }

    JSONObject listApps(JSONObject a) throws Exception {
        String q = str(a, "query");
        Map<String, String> apps = dev.launchableApps();
        List<String[]> items = new ArrayList<>();
        if (q != null) items.addAll(dev.matchApp(q));
        else for (Map.Entry<String, String> e : apps.entrySet()) items.add(new String[]{e.getKey(), e.getValue()});
        if (q == null) items.sort((x, y) -> x[1].compareToIgnoreCase(y[1]));
        if (items.isEmpty()) return ok(q != null ? "No apps match \"" + q + "\"." : "No launchable apps found.");
        StringBuilder s = new StringBuilder(items.size() + " app(s).\n");
        for (String[] i : items) s.append(i[1]).append(" — ").append(i[0]).append(dev.isSystem(i[0]) ? " (system)" : "").append('\n');
        return ok(s.toString());
    }

    JSONObject openIntent(JSONObject a) throws Exception {
        String url = str(a, "url"), action = str(a, "action"), data = str(a, "data"), kind = a.optString("kind", "start");
        if (url != null) { data = url; if (action == null) action = "android.intent.action.VIEW"; }
        if (action == null && data == null && str(a, "component") == null) return fail("Give url, action, data or component.");
        JSONArray flags = a.optJSONArray("flags") != null ? new JSONArray(a.getJSONArray("flags").toString()) : new JSONArray();
        if (kind.equals("start")) {
            dev.ensureReady(false);
            boolean hex = false;
            for (int i = 0; i < flags.length(); i++) if (flags.getString(i).startsWith("0x")) hex = true;
            if (!hex) flags.put("0x10000000");
        }
        JSONObject extras = a.optJSONObject("extras");
        JSONObject spec = new JSONObject().put("action", action).put("data", data).put("mime_type", str(a, "mime_type"))
                .put("category", str(a, "category")).put("package", str(a, "package")).put("component", str(a, "component"))
                .put("extras", extras == null ? new JSONObject() : extras).put("flags", flags);
        String r;
        try {
            r = dev.sendIntent(kind, spec);
        } catch (IOException | SecurityException | IllegalStateException | android.content.ActivityNotFoundException e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            Matcher denied = Pattern.compile("requires ([\\w.]+)").matcher(m);
            if (m.contains("Permission Denial") && denied.find())
                return fail("Android refused: Thumbwire lacks " + denied.group(1) + ". Open the app and use its screen instead.");
            if (m.contains("No Activity found") || m.contains("unable to resolve") || m.contains("no such service"))
                return fail("No app handles that intent (" + m + "). The action, component or extras may be wrong.");
            return fail("Android refused the intent: " + m);
        }
        boolean obs = bool(a, "observe", kind.equals("start"));
        return kind.equals("start") ? arrived(r, obs, 1000) : ok(obs ? observe(1000, r, null) : r);
    }

    // ------------------------------------------------------------------ notifications

    @SuppressWarnings("unchecked")
    boolean matches(Map<String, Object> n, String app, String query) {
        if (app != null) {
            String al = app.toLowerCase(Locale.ROOT), pkg = String.valueOf(n.get("pkg")).toLowerCase(Locale.ROOT);
            if (!pkg.contains(al) && !String.valueOf(dev.label((String) n.get("pkg"))).toLowerCase(Locale.ROOT).contains(al)) return false;
        }
        if (query != null) {
            StringBuilder blob = new StringBuilder();
            for (String k : new String[]{"title", "text", "big_text", "conversation", "sub_text"}) blob.append(n.get(k)).append(' ');
            for (String[] m : (List<String[]>) n.get("messages")) blob.append(m[0]).append(' ').append(m[1]).append(' ');
            for (String l : (List<String>) n.get("lines")) blob.append(l).append(' ');
            if (!blob.toString().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }

    JSONObject notifications(JSONObject a) throws Exception {
        String action = a.optString("action", "list"), app = str(a, "app"), query = str(a, "query"), key = str(a, "key");
        if (action.equals("open_shade")) {
            dev.ensureReady(true);
            dev.key("notifications", 1, false);
            return ok(observe(600, "Opened the notification shade.", null));
        }
        if (action.equals("open") || action.equals("dismiss") || action.equals("reply") || action.equals("press")) {
            if (key == null) return fail("Give the notification key (from notifications action=list).");
            if (!dev.companion.notificationsAvailable()) return fail("Acting on a notification directly needs Thumbwire's notification access. "
                    + (full() ? "Instead: notifications action=open_shade, then tap it on screen. " : "") + "(" + Device.NOTIF_OFF + ")");
            if (action.equals("reply") && str(a, "text") == null) return fail("Give the reply text.");
            Map<String, Object> target = notifs.current.get(key);
            if (target != null && policy.level((String) target.get("pkg")) == AppPolicy.Level.BLOCKED) throw blocked((String) target.get("pkg"));
            JSONObject r = dev.companion.notif("POST", "/notification", new JSONObject().put("key", key).put("action", action)
                    .put("index", a.isNull("index") ? JSONObject.NULL : a.getInt("index")).put("text", str(a, "text")), 15000);
            if (!r.optBoolean("ok")) return fail("Could not " + action + " the notification: " + r.optString("error"));
            // Without accessibility (Lite, or the full app with its switch off) Android may block the app from coming up,
            // and Thumbwire can't see whether it did, so it doesn't claim it.
            String opened = dev.useCompanion() ? "Opened it."
                    : r.has("opened") ? Notify.said(Notify.Opened.valueOf(r.getString("opened")), "it")
                    : "Asked Android to open it. Android may block that while Thumbwire isn't on screen, so ask the user if it came up.";
            String done = action.equals("dismiss") ? "Dismissed it." : action.equals("open") ? opened
                    : action.equals("press") ? "Pressed \"" + r.optString("pressed") + "\"." : "Replied (through \"" + r.optString("via") + "\").";
            return ok(action.equals("dismiss") ? done : observe(800, done, null));
        }
        if (action.equals("snooze")) {
            if (key == null) return fail("Give the notification key.");
            int min = a.optInt("minutes", 60);
            if (!dev.companion.notificationsAvailable()) return fail("Snoozing needs Thumbwire's notification access. " + Device.NOTIF_OFF);
            JSONObject r = dev.companion.notif("POST", "/notification", new JSONObject().put("key", key).put("action", "snooze").put("minutes", min), 15000);
            return r.optBoolean("ok") ? ok("Snoozed for " + min + " min.") : fail("Could not snooze it: " + r.optString("error"));
        }
        long now = System.currentTimeMillis();
        notifs.poll();
        if (action.equals("new") || action.equals("history")) {
            long since;
            if (action.equals("new")) {
                since = !a.isNull("since_minutes") ? now - a.getInt("since_minutes") * 60000L : (lastNew > 0 ? lastNew : now - 3600000L);
                lastNew = now;
            } else {
                since = now - a.optInt("since_minutes", 120) * 60000L;
            }
            List<String> lines = new ArrayList<>();
            SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
            if (dev.secureLocked()) {
                List<Map<String, Object>> seen = new ArrayList<>();
                for (Notifs.Event e : notifs.since(since))
                    if (matches(e.n, app, query) && !e.kind.equals("removed")) seen.add(e.n);
                return ok(appCounts(seen, action.equals("new") ? "Nothing new." : "No notifications in the last " + ((now - since) / 60000) + " minutes."));
            }
            for (Notifs.Event e : notifs.since(since)) {
                if (!matches(e.n, app, query) || (action.equals("new") && e.kind.equals("removed"))) continue;
                String line = notifLine(e.n, now);
                if (line != null) lines.add(hm.format(new Date(e.t)) + " " + e.kind + ": " + line);
            }
            if (lines.isEmpty()) return ok(action.equals("new") ? "Nothing new." : "No notifications in the last " + ((now - since) / 60000) + " minutes.");
            int limit = Math.max(1, Math.min(a.optInt("limit", 30), 200));
            return ok(String.join("\n", lines.subList(Math.max(0, lines.size() - limit), lines.size())));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> n : notifs.current.values()) {
            if (Notifs.noise(n)) continue;
            if (Boolean.TRUE.equals(n.get("group_summary")) && n.get("text") == null && ((List<?>) n.get("messages")).isEmpty()) continue;
            if (Boolean.TRUE.equals(n.get("ongoing")) && !bool(a, "include_ongoing", false)) continue;
            if (matches(n, app, query) && policy.level((String) n.get("pkg")) != AppPolicy.Level.BLOCKED) items.add(n);
        }
        items.sort((x, y) -> Long.compare(t(y), t(x)));
        if (items.isEmpty()) return ok("No notifications" + (app != null || query != null ? " matching that." : " in the shade."));
        if (dev.secureLocked()) return ok(appCounts(items, "No notifications in the shade."));
        int limit = Math.max(1, Math.min(a.optInt("limit", 30), 100));
        StringBuilder s = new StringBuilder(Math.min(limit, items.size()) + " notification(s), newest first:");
        for (Map<String, Object> n : items.subList(0, Math.min(limit, items.size())))
            s.append('\n').append(notifLine(n, now));
        lastNew = now;
        return ok(s.toString() + otpNote(items));
    }

    /**
     * Locked-phone mode: which apps have notifications and how many, newest app first, without a
     * sender, title or text. Apps the user blocked in Thumbwire are left out, as in the full list.
     */
    String appCounts(List<Map<String, Object>> items, String none) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, Object> n : items) {
            if (Notifs.noise(n) || Boolean.TRUE.equals(n.get("ongoing"))) continue;
            if (policy.level((String) n.get("pkg")) == AppPolicy.Level.BLOCKED) continue;
            String name = dev.label((String) n.get("pkg"));
            counts.merge(name, 1, Integer::sum);
        }
        if (counts.isEmpty()) return none;
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet())
            s.append(s.length() == 0 ? "" : ", ").append(e.getKey()).append(e.getValue() > 1 ? " (" + e.getValue() + ")" : "");
        return "Notifications from: " + s + ".\n" + LockedMode.NAMES_NOTE;
    }

    /** Android 15+ hides detected one-time codes from notification listeners (Thumbwire reads notifications through one). */
    String otpNote(List<Map<String, Object>> items) {
        return otpNote(items, Build.VERSION.SDK_INT, full());
    }

    /**
     * Android 15 and later hide notifications that hold a code ("Sensitive notification content
     * hidden"). A texted code can still be read from the texts, where Thumbwire masks it as a
     * placeholder that fill_masked can enter; Thumbwire Lite can't read texts, so there the
     * note sends the user to their texts app instead.
     */
    static String otpNote(List<Map<String, Object>> items, int sdk, boolean full) {
        if (sdk < 35) return "";
        for (Map<String, Object> n : items) {
            String blob = n.get("title") + " " + n.get("text") + " " + n.get("big_text");
            if (blob.toLowerCase(Locale.ROOT).contains("content hidden"))
                return full
                        ? "\n(Android hides one-time codes in notifications from Thumbwire. For a code that came by text, read the "
                                + "texts instead: phone_data kind=sms returns the code as a placeholder, and fill_masked enters it. "
                                + "For a code from another app, open the message in that app.)"
                        : "\n(Android hides one-time codes in notifications from Thumbwire. Ask the user to read the code in "
                                + "their texts app, or in the app that sent it.)";
        }
        return "";
    }

    static long t(Map<String, Object> n) {
        for (String k : new String[]{"updated", "created", "when"}) if (n.get(k) instanceof Long) return (Long) n.get(k);
        return 0;
    }

    // ------------------------------------------------------------------ media

    JSONObject media(JSONObject a) throws Exception {
        return mediaStandard(a, a.getString("action"));
    }

    JSONObject mediaStandard(JSONObject a, String action) throws Exception {
        if (action.equals("status")) {
            List<String> out = playing();
            return ok(out.isEmpty() ? "Nothing is playing." : String.join("\n", out));
        }
        if (action.equals("play_search")) {
            String q = str(a, "query");
            if (q == null) return fail("Give query.");
            String pkg = null;
            if (str(a, "app") != null) {
                List<String[]> m = dev.matchApp(a.getString("app"));
                if (!m.isEmpty()) pkg = m.get(0)[0];
            }
            dev.ensureReady(false);
            Notify.Opened how = dev.startActivity(new JSONObject().put("action", "android.media.action.MEDIA_PLAY_FROM_SEARCH").put("package", pkg)
                    .put("extras", new JSONObject().put("query", q).put("android.intent.extra.focus", "vnd.android.cursor.item/*")),
                    "'" + q + "'");
            String player = pkg == null ? "the default player" : dev.label(pkg);
            if (how == Notify.Opened.NOTICE) return ok(Notify.said(how, player + " for '" + q + "'"));
            return ok("Asked " + player + " to play '" + q + "'."
                    + (how == Notify.Opened.OVERLAY ? " Thumbwire can't see the screen here, so ask the user if it started." : ""),
                    observe(2500, "", null));
        }
        int code;
        switch (action) {
            case "play": code = KeyEvent.KEYCODE_MEDIA_PLAY; break;
            case "pause": code = KeyEvent.KEYCODE_MEDIA_PAUSE; break;
            case "toggle": code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; break;
            case "next": code = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case "previous": code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            default: code = KeyEvent.KEYCODE_MEDIA_STOP;
        }
        dev.mediaKey(code);
        Device.sleep(800);
        return ok("Sent " + action + ".");
    }

    // ------------------------------------------------------------------ files

    static final String[] IMAGE_EXT = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif"};

    static String safePath(String p) {
        p = p.trim();
        if (p.startsWith("~")) p = "/sdcard" + p.substring(1);
        if (!p.startsWith("/")) p = "/sdcard/" + p;
        if (p.contains("\0")) throw new IllegalArgumentException("bad path");
        return p;
    }

    JSONObject files(JSONObject a) throws Exception {
        String action = a.getString("action");
        int limit = Math.max(1, Math.min(a.optInt("limit", 40), 500));
        return filesStandard(a, action, limit);
    }

    static boolean isImage(String p) {
        String lower = p.toLowerCase(Locale.ROOT);
        for (String ext : IMAGE_EXT) if (lower.endsWith(ext)) return true;
        return false;
    }

    static JSONObject imageResult(byte[] img, String p, long size) throws JSONException {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeByteArray(img, 0, img.length, o);
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 1280) sample *= 2;
        o = new android.graphics.BitmapFactory.Options();
        o.inSampleSize = sample;
        android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeByteArray(img, 0, img.length, o);
        if (bm == null) return fail("Can't decode this image here.");
        float sc = Math.min(1f, 1280f / Math.max(bm.getWidth(), bm.getHeight()));
        if (sc < 1f) bm = android.graphics.Bitmap.createScaledBitmap(bm, Math.round(bm.getWidth() * sc), Math.round(bm.getHeight() * sc), true);
        ByteArrayOutputStream jo = new ByteArrayOutputStream();
        bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, jo);
        return ok(p + " (" + size + " bytes, shown at " + bm.getWidth() + "x" + bm.getHeight() + ")",
                new JSONObject().put("type", "image").put("data", Device.b64(jo.toByteArray())).put("mimeType", "image/jpeg"));
    }

    static byte[] readHead(File f, int max) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while (o.size() < max && (n = in.read(b, 0, Math.min(b.length, max - o.size()))) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    static String globRegex(String glob) {
        StringBuilder r = new StringBuilder("(?i)");
        for (char c : glob.toCharArray()) {
            if (c == '*') r.append(".*");
            else if (c == '?') r.append('.');
            else r.append(Pattern.quote(String.valueOf(c)));
        }
        return r.toString();
    }

    /** files: shared storage, through "All files access". */
    JSONObject filesStandard(JSONObject a, String action, int limit) throws Exception {
        if (!Environment.isExternalStorageManager())
            return fail("Reading and writing files needs Thumbwire's 'All files access'. Ask the user to allow it: Settings › Apps › "
                    + "Special app access › All files access › Thumbwire.");
        String root = Environment.getExternalStorageDirectory().getPath();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        if (action.equals("recent")) {
            String[] dirs = str(a, "path") != null ? new String[]{a.getString("path")}
                    : new String[]{"/sdcard/DCIM/Camera", "/sdcard/Pictures/Screenshots", "/sdcard/DCIM/Screenshots", "/sdcard/Download", "/sdcard/Pictures", "/sdcard/Movies"};
            List<File> all = new ArrayList<>();
            for (String d : dirs) {
                File[] kids = new File(shared(safePath(d), root)).listFiles();
                if (kids != null) for (File k : kids) if (k.isFile()) all.add(k);
            }
            all.sort((x, y) -> Long.compare(y.lastModified(), x.lastModified()));
            if (all.isEmpty()) return ok("No files found in the usual folders.");
            StringBuilder s = new StringBuilder("Newest first (date, path, size):\n");
            for (File k : all.subList(0, Math.min(limit, all.size())))
                s.append(f.format(new Date(k.lastModified()))).append("  ").append(k.getPath()).append("  ").append(k.length()).append("B\n");
            return ok(s.toString());
        }
        if (str(a, "path") == null && !action.equals("find")) return fail("Give path.");
        String p = shared(str(a, "path") != null ? safePath(a.getString("path")) : "/sdcard", root);
        File file = new File(p);
        switch (action) {
            case "list": {
                File[] kids = file.listFiles();
                if (kids == null) return fail(file.exists() ? p + " can't be listed." : p + " doesn't exist.");
                java.util.Arrays.sort(kids, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
                StringBuilder s = new StringBuilder(kids.length + " item(s) in " + p + ":\n");
                for (int k = 0; k < Math.min(limit, kids.length); k++) {
                    File c = kids[k];
                    s.append(c.isDirectory() ? "d " : "- ").append(f.format(new Date(c.lastModified()))).append("  ")
                            .append(c.isDirectory() ? "" : c.length() + "B  ").append(c.getName()).append(c.isDirectory() ? "/" : "").append('\n');
                }
                return ok(s.toString());
            }
            case "find": {
                Pattern pat = Pattern.compile(globRegex(a.optString("pattern", "*")));
                List<String> hits = new ArrayList<>();
                java.util.ArrayDeque<File> todo = new java.util.ArrayDeque<>();
                todo.add(file);
                int seen = 0;
                while (!todo.isEmpty() && hits.size() < limit && seen < 200000) {
                    File[] kids = todo.poll().listFiles();
                    if (kids == null) continue;
                    for (File c : kids) {
                        seen++;
                        if (pat.matcher(c.getName()).matches()) hits.add(c.getPath() + (c.isDirectory() ? "/" : ""));
                        if (c.isDirectory() && !c.getPath().endsWith("/Android/data") && !c.getPath().endsWith("/Android/obb")) todo.add(c);
                    }
                }
                return ok(hits.isEmpty() ? "No matches." : String.join("\n", hits));
            }
            case "info":
                if (!file.exists()) return fail(p + " doesn't exist.");
                return ok(p + ": " + (file.isDirectory() ? "folder" : "file, " + file.length() + " bytes") + ", modified "
                        + f.format(new Date(file.lastModified())) + (file.canWrite() ? "" : ", read-only"));
            case "read": {
                if (!file.isFile()) return fail("Can't read " + p + ": " + (file.exists() ? "it's a folder" : "it doesn't exist"));
                long size = file.length();
                if (isImage(p)) {
                    if (size > 40L * 1024 * 1024) return fail("Image is too large to view (over 40 MB).");
                    return imageResult(readHead(file, (int) size), p, size);
                }
                byte[] data = readHead(file, 200000);
                for (int k = 0; k < Math.min(4096, data.length); k++) if (data[k] == 0) return ok(p + " is a binary file (" + size + " bytes); it can't be shown as text.");
                return ok(new String(data, StandardCharsets.UTF_8) + (size > 200000 ? "\n…(first 200000 of " + size + " bytes)" : ""));
            }
            case "mkdir":
                return file.isDirectory() || file.mkdirs() ? ok("created " + p) : fail("Couldn't create " + p + ".");
            case "write": {
                String text = str(a, "text");
                if (text == null) return fail("Give text.");
                if (file.exists() && !bool(a, "overwrite", false)) return fail(p + " already exists. Pass overwrite=true to replace it (check with the user).");
                byte[] b = text.getBytes(StandardCharsets.UTF_8);
                try (FileOutputStream o = new FileOutputStream(file)) {
                    o.write(b);
                }
                return ok("Wrote " + b.length + " bytes to " + p + ".");
            }
            case "delete": {
                if (!bool(a, "allow_risky", false)) return fail(Safety.refusal("destructive", "deletes " + p));
                String norm = p.replaceAll("/+$", "");
                if (norm.equals(root) || norm.equals(root + "/DCIM") || norm.equals(root + "/Download") || norm.isEmpty())
                    return fail("Refusing to delete a top-level folder.");
                if (!file.exists()) return fail(p + " doesn't exist.");
                return deleteTree(file) ? ok("deleted " + p) : fail("Couldn't delete everything in " + p + ".");
            }
            default: return fail("unknown action " + action);
        }
    }

    /** Maps /sdcard/... to shared storage; Thumbwire reaches nothing else. */
    static String shared(String p, String root) {
        if (p.equals("/sdcard") || p.startsWith("/sdcard/")) return root + p.substring(7);
        if (p.equals(root) || p.startsWith(root + "/")) return p;
        if (p.startsWith("/storage/self/primary")) return root + p.substring(21);
        throw new IllegalArgumentException("Thumbwire can only reach the phone's shared storage (/sdcard/…), not " + p + ".");
    }

    static boolean deleteTree(File f) {
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        boolean ok = true;
        if (kids != null) for (File k : kids) ok &= deleteTree(k);
        return f.delete() && ok;
    }

    // ------------------------------------------------------------------ personal data

    static String local(String ms) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(Long.parseLong(ms)));
        } catch (Exception e) {
            return ms;
        }
    }

    static String permFor(String uri) {
        if (uri.startsWith("content://com.android.contacts")) return android.Manifest.permission.READ_CONTACTS;
        if (uri.startsWith("content://call_log")) return android.Manifest.permission.READ_CALL_LOG;
        if (uri.startsWith("content://sms")) return android.Manifest.permission.READ_SMS;
        if (uri.startsWith("content://com.android.calendar")) return android.Manifest.permission.READ_CALENDAR;
        return null;
    }

    List<Map<String, String>> query(String uri, String[] cols, String where, String sort) throws Exception {
        String perm = permFor(uri);
        boolean granted = perm == null || ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            dev.askPermission(perm);
            String what = perm.endsWith("CONTACTS") ? "contacts" : perm.endsWith("CALL_LOG") ? "the call log"
                    : perm.endsWith("SMS") ? "text messages" : "the calendar";
            throw new Bad("Thumbwire needs the user's permission to read " + what + ". Android is asking on the phone now: ask the "
                    + "user to tap Allow, then try again. (If Android says \"App was denied access\" or \"Restricted setting\", "
                    + "the user first allows restricted settings in Thumbwire's App info: ⋮ at the top right, Allow restricted "
                    + "settings. Then try again.)");
        }
        List<Map<String, String>> rows = new ArrayList<>();
        try (Cursor c = ctx.getContentResolver().query(Uri.parse(uri), cols, where, null, sort)) {
            if (c == null) throw new Bad("Android returned nothing for " + uri + ".");
            while (c.moveToNext()) {
                Map<String, String> row = new HashMap<>();
                for (String col : cols) {
                    int k = c.getColumnIndex(col);
                    if (k >= 0 && !c.isNull(k)) row.put(col, c.getString(k));
                }
                rows.add(row);
            }
        } catch (SecurityException e) {
            throw new Bad("Android didn't allow reading this: " + e.getMessage());
        }
        return rows;
    }

    JSONObject phoneData(JSONObject a) throws Exception {
        String kind = a.getString("kind"), q = str(a, "query");
        int limit = Math.max(1, Math.min(a.optInt("limit", 20), 200));
        long now = System.currentTimeMillis();
        switch (kind) {
            case "contacts": {
                String[] cols = {"contact_id", "display_name", "data1", "data2", "mimetype"};
                String where = "(mimetype='vnd.android.cursor.item/phone_v2' OR mimetype='vnd.android.cursor.item/email_v2')";
                if (q != null) {
                    String digits = q.replaceAll("\\D", "");
                    String cond = "display_name LIKE " + Sql.like(q);
                    if (digits.length() >= 4) cond += " OR data1 LIKE " + Sql.like(digits.substring(Math.max(0, digits.length() - 7)));
                    where += " AND (" + cond + ")";
                }
                Map<String, String[]> people = new LinkedHashMap<>();
                Map<String, List<String>> vals = new LinkedHashMap<>();
                for (Map<String, String> r : query("content://com.android.contacts/data", cols, where, "display_name ASC")) {
                    String id = r.getOrDefault("contact_id", r.get("display_name"));
                    people.putIfAbsent(id, new String[]{r.get("display_name")});
                    vals.computeIfAbsent(id, x -> new ArrayList<>());
                    String v = r.get("data1");
                    if (v != null && !v.isEmpty() && !vals.get(id).contains(v)) vals.get(id).add(v);
                }
                if (people.isEmpty()) return ok(q != null ? "No contacts match." : "No contacts.");
                StringBuilder s = new StringBuilder();
                int n = 0;
                for (Map.Entry<String, String[]> e : people.entrySet()) {
                    if (n++ >= limit) break;
                    s.append(e.getValue()[0]).append(": ").append(String.join(", ", vals.get(e.getKey()))).append('\n');
                }
                return ok(s.toString());
            }
            case "calls": {
                long since = now - a.optInt("days", 30) * 86400000L;
                String[] cols = {"number", "name", "type", "date", "duration"};
                String where = "date > " + since;
                if (q != null) where += " AND (name LIKE " + Sql.like(q) + " OR number LIKE " + Sql.like(q.replaceAll("[^0-9+]", "").isEmpty() ? q : q.replaceAll("[^0-9+]", "")) + ")";
                List<Map<String, String>> rows = query("content://call_log/calls", cols, where, "date DESC");
                if (rows.isEmpty()) return ok("No calls in that period.");
                String[] kinds = {"?", "incoming", "outgoing", "MISSED", "voicemail", "rejected", "blocked", "answered elsewhere"};
                StringBuilder s = new StringBuilder();
                for (Map<String, String> r : rows.subList(0, Math.min(limit, rows.size()))) {
                    int ty = r.getOrDefault("type", "0").matches("\\d") ? Integer.parseInt(r.get("type")) : 0;
                    s.append(local(r.get("date"))).append(' ').append(ty < kinds.length ? kinds[ty] : r.get("type")).append(' ')
                            .append(r.getOrDefault("name", "")).append(' ').append(r.get("number")).append(' ').append(r.get("duration")).append("s\n");
                }
                return ok(s.toString());
            }
            case "sms": {
                long since = now - a.optInt("days", 30) * 86400000L;
                String[] cols = {"address", "body", "date", "type", "read"};
                String where = "date > " + since;
                if (q != null) where += " AND (address LIKE " + Sql.like(q.replaceAll("[^0-9+]", "").isEmpty() ? q : q.replaceAll("[^0-9+]", "")) + " OR body LIKE " + Sql.like(q) + ")";
                List<Map<String, String>> rows = query("content://sms", cols, where, "date DESC");
                if (rows.isEmpty()) return ok("No SMS in that period" + (q != null ? " matching that." : "."));
                StringBuilder s = new StringBuilder();
                for (Map<String, String> r : rows.subList(0, Math.min(limit, rows.size()))) {
                    String dir = "1".equals(r.get("type")) ? "from" : "2".equals(r.get("type")) ? "to" : "?";
                    s.append(local(r.get("date"))).append(' ').append(dir).append(' ').append(r.get("address"))
                            .append("0".equals(r.get("read")) ? " (unread)" : "").append(": ").append(r.getOrDefault("body", "").trim()).append('\n');
                }
                return ok(s.toString());
            }
            case "calendar": {
                long end = now + a.optInt("days", 7) * 86400000L;
                String[] cols = {"title", "begin", "end", "allDay", "eventLocation"};
                List<Map<String, String>> rows = query("content://com.android.calendar/instances/when/" + (now - 3600000) + "/" + end, cols, null, "begin ASC");
                StringBuilder s = new StringBuilder();
                int n = 0;
                for (Map<String, String> r : rows) {
                    if (q != null && !(r.getOrDefault("title", "") + r.getOrDefault("eventLocation", "")).toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT))) continue;
                    if (n++ >= limit) break;
                    String e = local(r.get("end"));
                    s.append(local(r.get("begin"))).append('–').append(e.length() > 11 ? e.substring(11) : e).append(' ')
                            .append("1".equals(r.get("allDay")) ? "(all day) " : "").append(r.get("title"))
                            .append(r.get("eventLocation") != null && !r.get("eventLocation").isEmpty() ? " @ " + r.get("eventLocation") : "").append('\n');
                }
                return ok(s.length() == 0 ? "No events in that period." : s.toString());
            }
            default: return fail("unknown kind " + kind);
        }
    }

    // ------------------------------------------------------------------ clipboard / wait

    JSONObject clipboard(JSONObject a) throws Exception {
        if (a.getString("action").equals("set")) {
            String t = str(a, "text");
            if (t == null) return fail("Give text.");
            // Any app may write the clipboard, even from the background.
            android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText(Assistant.now().title, t));
            return ok("Clipboard set. Paste it with a long press on a field, or press_key paste.");
        }
        // Reading: Android 10+ allows it only to the app in front, so show an invisible activity for a moment.
        if (!dev.useCompanion()) return fail("Reading the clipboard needs Thumbwire's accessibility service. " + A11yRouter.OFF);
        long token = ClipReader.begin();
        dev.startOwn(ClipActivity.class, false);
        try {
            String text = ClipReader.await(token, 12000);
            if (text.isEmpty()) return ok("The clipboard is empty (or holds something that is not text).");
            return ok("Clipboard text:\n" + text);
        } catch (Exception e) {
            return fail("Could not read the clipboard: " + e.getMessage() + ". Unlock the phone and try again, or paste it into a field and read the screen.");
        }
    }

    JSONObject waitFor(JSONObject a) throws Exception {
        String ut = str(a, "until_text"), ug = str(a, "until_gone"), ua = str(a, "until_app");
        if (ut == null && ug == null && ua == null) {
            double s = Math.max(0, Math.min(a.optDouble("seconds", 2), 30));
            Device.sleep((long) (s * 1000));
            return ok(observe(0, "Waited " + s + "s.", null));
        }
        long deadline = System.currentTimeMillis() + (long) (Math.max(1, Math.min(a.optDouble("timeout_s", 15), 60)) * 1000);
        UiTree.Screen scr = null;
        while (true) {
            try { scr = dev.dumpUi(false); } catch (Exception e) { scr = null; }
            if (scr != null) {
                if (ut != null && !scr.find(ut, false).isEmpty()) return ok("\"" + ut + "\" is on screen.", "Screen now:\n" + fmt(scr, 180, null));
                if (ug != null && scr.find(ug, false).isEmpty()) return ok("\"" + ug + "\" is gone.", "Screen now:\n" + fmt(scr, 180, null));
                if (ua != null && scr.focusPkg.toLowerCase(Locale.ROOT).contains(ua.toLowerCase(Locale.ROOT)))
                    return ok(scr.focusPkg + " is in front.", "Screen now:\n" + fmt(scr, 180, null));
            }
            if (System.currentTimeMillis() > deadline) return ok("Timed out waiting.", "Screen now:\n" + (scr != null ? fmt(scr, 180, null) : "(unreadable)"));
            Device.sleep(1500);
        }
    }
}
