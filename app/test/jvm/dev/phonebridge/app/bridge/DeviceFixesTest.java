package dev.phonebridge.app.bridge;

import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The four fixes from the v2 device run (Dec 24): Settings pages open the page asked for, PIN
 * unlock retries only when nothing was entered, dark mode finds the right switch, and hidden
 * notification codes point to the texts.
 */
public final class DeviceFixesTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static UiTree.Element el(String text, String... flags) {
        UiTree.Element e = new UiTree.Element();
        e.kind = "Switch"; e.cls = "android.widget.Switch"; e.text = text; e.desc = ""; e.rid = ""; e.pkg = "com.android.settings";
        e.window = ""; e.b = new int[]{0, 100, 1000, 200};
        for (String f : flags) e.flags.add(f);
        return e;
    }

    static UiTree.Screen screen(UiTree.Element... els) {
        UiTree.Screen s = new UiTree.Screen();
        for (UiTree.Element e : els) s.elements.add(e);
        return s;
    }

    static Map<String, Object> notif(String title, String text) {
        Map<String, Object> n = new HashMap<>();
        n.put("title", title); n.put("text", text); n.put("big_text", null);
        return n;
    }

    public static void main(String[] args) throws Exception {
        // Wi-Fi settings: a Settings page clears Settings' old task so Display can't come back instead.
        Intent wifi = Intents.forActivity(Intents.build(new JSONObject().put("action", "android.settings.WIFI_SETTINGS")),
                new JSONObject().put("action", "android.settings.WIFI_SETTINGS"));
        check("settings page: new task", (wifi.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        check("settings page: clears Settings' old task", (wifi.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0);
        JSONObject own = new JSONObject().put("action", "android.settings.WIFI_SETTINGS").put("flags", new JSONArray().put("--activity-clear-top"));
        Intent ownFlags = Intents.forActivity(Intents.build(own), own);
        check("caller's own flags are kept as given", (ownFlags.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TASK) == 0);
        JSONObject web = new JSONObject().put("action", "android.intent.action.VIEW").put("data", "https://example.com");
        Intent view = Intents.forActivity(Intents.build(web), web);
        check("other apps: only a new task", (view.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TASK) == 0
                && (view.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        // PIN unlock: try again only when no key at all was pressed.
        check("no keypad yet: retry", Device.safeToRetry(new JSONObject().put("ok", false).put("pressed", 0).put("error", "no PIN keypad or password field on screen")));
        check("first key failed: retry", Device.safeToRetry(new JSONObject().put("ok", false).put("pressed", 0).put("error", "couldn't press keypad key 1 of 4")));
        check("some keys pressed: no retry", !Device.safeToRetry(new JSONObject().put("ok", false).put("pressed", 2).put("error", "couldn't press keypad key 3 of 4")));
        check("PIN entered (maybe wrong): no retry", !Device.safeToRetry(new JSONObject().put("ok", true).put("via", "keypad").put("enter", true)));
        check("unknown answer: no retry", !Device.safeToRetry(new JSONObject().put("ok", false).put("error", "something else")));
        check("no answer: no retry", !Device.safeToRetry(null));

        // Settings pages: open_intent's own NEW_TASK isn't a flag of the caller's.
        try {
            org.json.JSONObject none = new org.json.JSONObject();
            org.json.JSONObject newTask = new org.json.JSONObject().put("flags", new org.json.JSONArray().put("0x10000000"));
            org.json.JSONObject clearTop = new org.json.JSONObject().put("flags", new org.json.JSONArray().put("0x10000000").put("0x04000000"));
            org.json.JSONObject num = new org.json.JSONObject().put("flags", 0x10000000);
            check("no flags: Thumbwire picks", !Intents.callerFlags(none));
            check("only NEW_TASK (open_intent's own): Thumbwire picks", !Intents.callerFlags(newTask));
            check("NEW_TASK as a number: Thumbwire picks", !Intents.callerFlags(num));
            check("caller's CLEAR_TOP: left as asked", Intents.callerFlags(clearTop));
            check("unreadable flag counts as the caller's", Intents.callerFlags(new org.json.JSONObject().put("flags", new org.json.JSONArray().put("--bogus"))));
        } catch (org.json.JSONException e) { check("flag tests ran", false); }
        // Dark mode: the right switch on the Dark theme page.
        UiTree.Element use = el("Use Dark theme", "click", "unchecked");
        check("finds 'Use Dark theme'", Settings2.darkSwitch(screen(el("Schedule", "click"), use)) == use);
        check("skips the schedule switch", Settings2.darkSwitch(screen(el("Dark theme schedule", "click", "checked"), use)) == use);
        check("skips a disabled switch", Settings2.darkSwitch(screen(el("Use Dark theme", "click", "unchecked", "disabled"))) == null);
        check("no switch: nothing tapped", Settings2.darkSwitch(screen(el("Dark theme"))) == null);
        // Android 17: the main switch has no text; "Use dark theme" is the row's text, and the
        // always-selected "Standard" option mentions dark theme only in its description.
        UiTree.Element row = el("Use dark theme"); row.kind = "Text"; row.cls = "android.widget.TextView"; row.interactive = false;
        UiTree.Element bare = el("", "click", "unchecked"); bare.b = new int[]{850, 120, 950, 180};
        UiTree.Element standard = el("Standard", "click", "checked"); standard.kind = "Item"; standard.cls = "android.widget.LinearLayout";
        standard.b = new int[]{0, 300, 1000, 400};
        standard.parts.add(new Object[]{"Uses a dark theme on some screens", new int[]{0, 340, 1000, 380}});
        UiTree.Element radio = el("Standard", "click", "checked"); radio.kind = "Radio"; radio.b = new int[]{0, 300, 1000, 400};
        check("Android 17: unlabeled switch on the 'Use dark theme' row", Settings2.darkSwitch(screen(standard, row, bare)) == bare);
        check("Android 17: never the Standard option", Settings2.darkSwitch(screen(standard, radio)) == null);
        UiTree.Element radioDark = el("Dark theme", "click", "unchecked"); radioDark.kind = "Radio";
        check("a radio option named Dark theme isn't the switch", Settings2.darkSwitch(screen(radioDark)) == null);
        UiTree.Element lone = el("", "click", "unchecked"); lone.b = new int[]{850, 520, 950, 580};
        check("unlabeled switch on another row: not it", Settings2.darkSwitch(screen(row, lone)) == null);
        UiTree.Element samsung = el("Dark mode", "click", "checked");
        check("Samsung's 'Dark mode'", Settings2.darkSwitch(screen(el("Light mode", "click", "unchecked"), samsung)) == samsung);

        // Codes hidden in notifications.
        List<Map<String, Object>> hidden = new ArrayList<>();
        hidden.add(notif("Messages", "Sensitive notification content hidden"));
        String plusNote = Tools.otpNote(hidden, 37, true);
        check("Plus: points to the texts", plusNote.contains("phone_data kind=sms") && plusNote.contains("fill_masked"));
        String freeNote = Tools.otpNote(hidden, 37, false);
        check("without Plus: texts app, no Plus tool or upsell", freeNote.contains("texts app") && !freeNote.contains("phone_data")
                && !freeNote.toLowerCase().contains("plus"));
        List<Map<String, Object>> plain = new ArrayList<>();
        plain.add(notif("Sara", "Dinner at 7?"));
        check("no note when nothing is hidden", Tools.otpNote(plain, 37, true).isEmpty());
        check("no note before Android 15", Tools.otpNote(hidden, 34, true).isEmpty());

        System.out.println("DeviceFixesTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
