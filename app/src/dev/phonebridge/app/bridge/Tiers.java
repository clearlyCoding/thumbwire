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
 * Which tools Thumbwire Lite has and which only the full app has: the one place that decides it.
 *
 * Lite (Thumbwire Lite, on Google Play): notifications, media, contacts, opening apps and phone
 * status, none of which needs the accessibility service. The full app adds everything that reads or drives the screen: screen, tap, type_text,
 * swipe, scroll, press_key, unlock, plus the rest of the tools below.
 *
 * Fails closed: a tool that isn't in {@link #TIER} (one added later and forgotten here) is
 * for the full app only. The JVM test TiersTest fails if tools.json and this map disagree.
 */
public final class Tiers {
    private Tiers() {}

    public enum Tier { LITE, FULL }

    /** Every tool in assets/tools.json, with its tier. */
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
        // Full app only: the screen and everything that drives it.
        m.put("screen", Tier.FULL);
        m.put("tap", Tier.FULL);
        m.put("type_text", Tier.FULL);
        m.put("swipe", Tier.FULL);
        m.put("scroll", Tier.FULL);
        m.put("press_key", Tier.FULL);
        m.put("unlock", Tier.FULL);
        m.put("fill_masked", Tier.FULL);     // types into a field on screen
        m.put("reveal_masked", Tier.FULL);
        m.put("wait", Tier.FULL);            // waits for something on screen
        m.put("clipboard", Tier.FULL);       // reading it needs the accessibility service
        // Also full app only: they need permissions Google Play restricts (all
        // files, system settings) or reach past "open apps" (any intent, broadcast or service).
        m.put("open_intent", Tier.FULL);
        m.put("device_setting", Tier.FULL);
        m.put("files", Tier.FULL);
        // Added with locked-phone mode: both work while the phone is locked (LockedMode).
        m.put("call", Tier.FULL);            // answer or end a ringing call, open the emergency dialer
        m.put("timer", Tier.FULL);           // timers and alarms through the clock app
        TIER = Collections.unmodifiableMap(m);
    }

    /** For Lite tools that can also do more in the full app: the one argument that decides it, and its Lite values. */
    public static final Map<String, Map.Entry<String, Set<String>>> LITE_VALUES;
    static {
        Map<String, Map.Entry<String, Set<String>>> m = new LinkedHashMap<>();
        // open_shade pulls the shade down on screen (an accessibility action); the rest go through
        // Thumbwire's notification access.
        m.put("notifications", entry("action", "list", "new", "history", "open", "dismiss", "reply", "press", "snooze"));
        // Text messages, the call log and the calendar are for the full app: Lite reads contacts only (and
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
        return t == null ? Tier.FULL : t;
    }

    /** Whether this call may run in Thumbwire Lite. */
    public static boolean liteCall(String tool, JSONObject args) {
        if (tierOf(tool) != Tier.LITE) return false;
        Map.Entry<String, Set<String>> v = LITE_VALUES.get(tool);
        if (v == null) return true;
        Object raw = args == null || args.isNull(v.getKey()) ? DEFAULTS.get(tool) : args.opt(v.getKey());
        return raw instanceof String && v.getValue().contains(raw);
    }

    public static boolean allowed(String tool, JSONObject args, boolean full) {
        return full || liteCall(tool, args);
    }

    /**
     * The tools/list entries for this build. Full app: every spec, as written. Lite: only the Lite
     * tools, each with its Lite description (lite_description) and its Lite-only values, so
     * Claude is never offered something that will be refused. The lite_description field itself
     * never goes out.
     */
    public static JSONArray listing(JSONArray specs, boolean full) throws JSONException {
        JSONArray out = new JSONArray();
        for (int i = 0; i < specs.length(); i++) {
            JSONObject s = new JSONObject(specs.getJSONObject(i).toString());
            String liteDesc = (String) s.remove("lite_description");
            String name = s.getString("name");
            if (full) { out.put(s); continue; }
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
     * What Claude is told when Thumbwire Lite is asked for something only the full app does. It
     * names the full version and the website, with no download link (Google Play).
     */
    public static String refusal(String tool) {
        String what = "That";
        if (tool.equals("notifications")) what = "Pulling down the notification shade";
        else if (tool.equals("phone_data")) what = "Reading text messages, the call log or the calendar";
        else if (TIER.containsKey(tool)) what = "The " + tool + " tool";
        return what + " isn't part of Thumbwire Lite: reading the screen, tapping, typing, swiping and unlocking "
                + "need the full version of Thumbwire (see thumbwire.com). Tell the user that, and do what you can with the tools you have.";
    }
}
