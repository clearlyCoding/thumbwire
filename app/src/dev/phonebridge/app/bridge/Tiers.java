package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Which tools are Lite (Free) and which need Plus: the one place that decides it.
 *
 * Lite (Thumbwire Lite on Google Play, and the full app without Plus): notifications, media,
 * contacts, opening apps and phone status, none of which needs the accessibility service.
 * Plus (full app only) adds everything that reads or drives the screen: screen, tap, type_text,
 * swipe, scroll, press_key, unlock, plus the rest of the tools below.
 *
 * Fails closed: a tool that isn't in {@link #TIER} (one added later and forgotten here) is Plus,
 * as on the relay, which enforces the same split for phones whose account isn't on Plus. The JVM
 * test TiersTest fails if tools.json and this map disagree.
 */
public final class Tiers {
    private Tiers() {}

    public enum Tier { LITE, PLUS }

    /** Every tool in assets/tools.json, with its tier. Keep in step with the relay's freeTools. */
    public static final Map<String, Tier> TIER;
    static {
        Map<String, Tier> m = new LinkedHashMap<>();
        // Lite: no accessibility service needed.
        m.put("phone_status", Tier.LITE);
        m.put("notifications", Tier.LITE);   // not action=open_shade (see LITE_VALUES)
        m.put("media", Tier.LITE);
        m.put("open_app", Tier.LITE);        // the direct launch only; no tapping icons on the home screen
        m.put("list_apps", Tier.LITE);
        m.put("phone_data", Tier.LITE);      // kind=contacts only (see LITE_VALUES)
        // Plus: the screen and everything that drives it.
        m.put("screen", Tier.PLUS);
        m.put("tap", Tier.PLUS);
        m.put("type_text", Tier.PLUS);
        m.put("swipe", Tier.PLUS);
        m.put("scroll", Tier.PLUS);
        m.put("press_key", Tier.PLUS);
        m.put("unlock", Tier.PLUS);
        m.put("fill_masked", Tier.PLUS);     // types into a field on screen
        m.put("reveal_masked", Tier.PLUS);
        m.put("wait", Tier.PLUS);            // waits for something on screen
        m.put("clipboard", Tier.PLUS);       // reading it needs the accessibility service
        // Plus, not named in the Dec 23 split: they need permissions Google Play restricts (all
        // files, system settings) or reach past "open apps" (any intent, broadcast or service).
        m.put("open_intent", Tier.PLUS);
        m.put("device_setting", Tier.PLUS);
        m.put("files", Tier.PLUS);
        // Plus, new with locked-phone mode (Dec 24): both work while the phone is locked (LockedMode).
        m.put("call", Tier.PLUS);            // answer or end a ringing call, open the emergency dialer
        m.put("timer", Tier.PLUS);           // timers and alarms through the clock app
        TIER = Collections.unmodifiableMap(m);
    }

    /** For Lite tools that also do Plus things: the one argument that decides it, and its Lite values. */
    public static final Map<String, Map.Entry<String, Set<String>>> LITE_VALUES;
    static {
        Map<String, Map.Entry<String, Set<String>>> m = new LinkedHashMap<>();
        // open_shade pulls the shade down on screen (an accessibility action); the rest go through
        // Thumbwire's notification access.
        m.put("notifications", entry("action", "list", "new", "history", "open", "dismiss", "reply", "press", "snooze"));
        // Text messages, the call log and the calendar are Plus: Lite reads contacts only (and
        // Google Play restricts reading SMS and call logs).
        m.put("phone_data", entry("kind", "contacts"));
        LITE_VALUES = Collections.unmodifiableMap(m);
    }

    /** The argument's value when it's left out (the tool's own default), or null if it's required. */
    static final Map<String, String> DEFAULTS = Collections.singletonMap("notifications", "list");

    private static Map.Entry<String, Set<String>> entry(String arg, String... values) {
        return new java.util.AbstractMap.SimpleImmutableEntry<>(arg, Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values))));
    }

    public static Tier tierOf(String tool) {
        Tier t = TIER.get(tool);
        return t == null ? Tier.PLUS : t;
    }

    /** Whether this call may run without Plus. */
    public static boolean liteCall(String tool, JSONObject args) {
        if (tierOf(tool) != Tier.LITE) return false;
        Map.Entry<String, Set<String>> v = LITE_VALUES.get(tool);
        if (v == null) return true;
        Object raw = args == null || args.isNull(v.getKey()) ? DEFAULTS.get(tool) : args.opt(v.getKey());
        return raw instanceof String && v.getValue().contains(raw);
    }

    public static boolean allowed(String tool, JSONObject args, boolean plus) {
        return plus || liteCall(tool, args);
    }

    /**
     * The tools/list entries for this plan. With Plus: every spec, as written. Without: only the
     * Lite tools, each with its Lite description (lite_description) and its Lite-only values, so
     * Claude is never offered something that will be refused. The lite_description field itself
     * never goes out.
     */
    public static JSONArray listing(JSONArray specs, boolean plus) throws JSONException {
        JSONArray out = new JSONArray();
        for (int i = 0; i < specs.length(); i++) {
            JSONObject s = new JSONObject(specs.getJSONObject(i).toString());
            String liteDesc = (String) s.remove("lite_description");
            String name = s.getString("name");
            if (plus) { out.put(s); continue; }
            if (tierOf(name) != Tier.LITE) continue;
            if (liteDesc != null) s.put("description", liteDesc);
            Map.Entry<String, Set<String>> v = LITE_VALUES.get(name);
            if (v != null) {
                JSONObject prop = s.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject(v.getKey());
                JSONArray en = prop.optJSONArray("enum"), kept = new JSONArray();
                for (int k = 0; en != null && k < en.length(); k++) if (v.getValue().contains(en.getString(k))) kept.put(en.getString(k));
                prop.put("enum", kept);
                if (kept.length() == 1) prop.put("default", kept.getString(0));
            }
            out.put(s);
        }
        return out;
    }

    /** Names of the tools a listing offers. */
    public static Set<String> names(JSONArray listing) throws JSONException {
        Set<String> s = new HashSet<>();
        for (int i = 0; i < listing.length(); i++) s.add(listing.getJSONObject(i).getString("name"));
        return s;
    }

    /**
     * What Claude is told when a call needs Plus. liteBuild: the Google Play app, which names the
     * full version and the website but carries no download link and no Plus offer.
     */
    public static String refusal(String tool, boolean liteBuild) {
        String what = "That";
        if (tool.equals("notifications")) what = "Pulling down the notification shade";
        else if (tool.equals("phone_data")) what = "Reading text messages, the call log or the calendar";
        else if (TIER.containsKey(tool)) what = "The " + tool + " tool";
        return what + (liteBuild
                ? " isn't part of Thumbwire Lite: reading the screen, tapping, typing, swiping and unlocking need the full version of Thumbwire (see thumbwire.com)."
                : " needs Thumbwire Plus. Without Plus, Thumbwire offers notifications, media, contacts, opening apps and phone status (see thumbwire.com).")
                + " Tell the user that, and do what you can with the tools you have.";
    }

    /** Fills {upgrade} in instructions_lite for the build. */
    public static String liteInstructions(String template, boolean liteBuild) {
        return template.replace("{upgrade}", liteBuild ? "the full version of Thumbwire (see thumbwire.com)" : "Thumbwire Plus (see thumbwire.com)");
    }
}
