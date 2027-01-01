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
        // M04: the Clock app's expired timer over the lock screen.
        JSONObject covered = new JSONObject().put("ok", false).put("pressed", 0).put("occluded", true)
                .put("error", "another app is showing over the lock screen (com.google.android.deskclock)");
        check("app over the lock screen: retry", Device.safeToRetry(covered));
        check("app over the lock screen: bring up the PIN screen", Device.coveredLockScreen(covered));
        check("no keypad yet: no PIN screen request", !Device.coveredLockScreen(new JSONObject().put("ok", false).put("pressed", 0).put("error", "no PIN keypad or password field on screen")));
        check("keys pressed: never a PIN screen request", !Device.coveredLockScreen(new JSONObject().put("ok", false).put("pressed", 2).put("occluded", true)));
        check("Clock over the lock screen counts", dev.phonebridge.app.a11y.LockScreen.covered("com.google.android.deskclock", "dev.phonebridge.app"));
        check("the lock screen itself doesn't", !dev.phonebridge.app.a11y.LockScreen.covered("com.android.systemui", "dev.phonebridge.app"));
        check("Thumbwire's own wake screen doesn't", !dev.phonebridge.app.a11y.LockScreen.covered("dev.phonebridge.app", "dev.phonebridge.app"));
        check("unknown app doesn't", !dev.phonebridge.app.a11y.LockScreen.covered(null, "dev.phonebridge.app"));
        // A covering app with its own number pad (a call's keypad): only the system UI's PIN screen counts.
        check("app with a number pad in front, no PIN screen yet: press nothing, occluded",
                dev.phonebridge.app.a11y.LockScreen.next(true, false) == dev.phonebridge.app.a11y.LockScreen.Step.OCCLUDED);
        check("app in front, Android's PIN screen up over it: enter the PIN there",
                dev.phonebridge.app.a11y.LockScreen.next(true, true) == dev.phonebridge.app.a11y.LockScreen.Step.ENTER);
        check("stale active window (no window of that app listed): not covered",
                !dev.phonebridge.app.a11y.LockScreen.covered("com.google.android.deskclock", "dev.phonebridge.app", false));
        check("app window listed: covered",
                dev.phonebridge.app.a11y.LockScreen.covered("com.google.android.deskclock", "dev.phonebridge.app", true));
        check("nothing in front: look for the PIN screen as usual",
                dev.phonebridge.app.a11y.LockScreen.next(false, false) == dev.phonebridge.app.a11y.LockScreen.Step.FIND);

        // M14: Android's "Viewing full screen" tip (a system window) is active over the Clock app.
        java.util.List<String> shown = java.util.Arrays.asList("com.google.android.deskclock");
        String me = "dev.phonebridge.app";
        check("tip active over the Clock: the listed Clock window still counts as covering",
                "com.google.android.deskclock".equals(dev.phonebridge.app.a11y.LockScreen.coveringApp("android", false, shown, me)));
        check("Clock active: it covers",
                "com.google.android.deskclock".equals(dev.phonebridge.app.a11y.LockScreen.coveringApp("com.google.android.deskclock", true, shown, me)));
        check("plain lock screen, no app window listed: nothing covers",
                dev.phonebridge.app.a11y.LockScreen.coveringApp("com.android.systemui", false, java.util.Collections.<String>emptyList(), me) == null);
        check("only the lock screen's and Thumbwire's own windows listed: nothing covers",
                dev.phonebridge.app.a11y.LockScreen.coveringApp("com.android.systemui", false, java.util.Arrays.asList("com.android.systemui", me), me) == null);
        check("stale active window, nothing listed: nothing covers (as before)",
                dev.phonebridge.app.a11y.LockScreen.coveringApp("com.google.android.deskclock", false, java.util.Collections.<String>emptyList(), me) == null);
        check("no list at all: nothing covers",
                dev.phonebridge.app.a11y.LockScreen.coveringApp(null, false, null, me) == null);

        // open_app on an app that isn't running: the home screen's window goes blank as the app starts.
        String launcher = "com.google.android.apps.nexuslauncher", clock = "com.google.android.deskclock";
        check("home screen still in front, read from its content: no launch yet",
                !Device.launchShows(clock, launcher, false, me, new JSONObject().put("package", launcher)));
        check("home screen's window blank (app only remembered): the launch shows",
                Device.launchShows(clock, launcher, false, me, new JSONObject().put("package", launcher).put("package_remembered", true)));
        check("the app is in front: the launch shows",
                Device.launchShows(clock, launcher, false, me, new JSONObject().put("package", clock)));
        check("the app in front, only remembered (a page that hides its content): the launch shows",
                Device.launchShows(clock, launcher, false, me, new JSONObject().put("package", clock).put("package_remembered", true)));
        check("Thumbwire's own window in front: no launch yet",
                !Device.launchShows(clock, launcher, false, me, new JSONObject().put("package", me)));
        check("nothing readable before or now: no launch yet",
                !Device.launchShows(clock, "", false, me, new JSONObject()));
        String hiddenPage = "com.android.settings";
        check("hidden page in front before the launch (already remembered), still remembered: no launch yet",
                !Device.launchShows(clock, hiddenPage, true, me, new JSONObject().put("package", hiddenPage).put("package_remembered", true)));
        check("hidden page in front before, the app now in front: the launch shows",
                Device.launchShows(clock, hiddenPage, true, me, new JSONObject().put("package", clock)));
        check("hidden page in front before, home screen came up: the launch shows",
                Device.launchShows(clock, hiddenPage, true, me, new JSONObject().put("package", launcher)));
        check("another app came up: the launch shows",
                Device.launchShows(clock, launcher, false, me, new JSONObject().put("package", "com.android.settings")));

        // Cold starts: Android can take 1.3 to 2.1 s, so the wait for a sign of the launch is longer.
        check("open_app waits at least 2.5 s for a launch before the home screen route", Device.LAUNCH_MOTION_MS >= 2500);
        check("open_app waits at most 5 s, so a blocked launch still moves soon", Device.LAUNCH_MOTION_MS <= 5000);
        String direct = Tools.openMessage("Clock", "com.google.android.deskclock", true, "launch", false, null, "com.google.android.deskclock");
        check("opened directly: plain line", direct.equals("Opened Clock (com.google.android.deskclock)."));
        String icon = Tools.openMessage("Clock", "com.google.android.deskclock", true, "home screen", true, null, "com.google.android.deskclock");
        check("opened by its icon: says so, with the real wait", icon.contains("within 3 seconds") && icon.contains("tapped its icon on the home screen")
                && !icon.contains("half a second"));
        String again = Tools.openMessage("Clock", "com.google.android.deskclock", true, "launch", true, "tapping its icon on the app drawer didn't open it", "x");
        check("home screen route failed, Android asked again: says both", again.contains("went to the home screen") && again.contains("asked Android again")
                && again.contains("didn't open it"));
        String notOpened = Tools.openMessage("Clock", "com.google.android.deskclock", false, "launch", true, null, "com.android.settings");
        check("not opened: names what's in front, never claims it opened", notOpened.startsWith("NOT OPENED YET: Thumbwire asked Android to open") && notOpened.contains("com.android.settings"));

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
        String fullNote = Tools.otpNote(hidden, 37, true);
        check("full app: points to the texts", fullNote.contains("phone_data kind=sms") && fullNote.contains("fill_masked"));
        String liteNote = Tools.otpNote(hidden, 37, false);
        check("Lite: texts app, no tool it lacks, no offer", liteNote.contains("texts app") && !liteNote.contains("phone_data")
                && !liteNote.toLowerCase().contains("plus"));
        List<Map<String, Object>> plain = new ArrayList<>();
        plain.add(notif("Sara", "Dinner at 7?"));
        check("no note when nothing is hidden", Tools.otpNote(plain, 37, true).isEmpty());
        check("no note before Android 15", Tools.otpNote(hidden, 34, true).isEmpty());

        System.out.println("DeviceFixesTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
