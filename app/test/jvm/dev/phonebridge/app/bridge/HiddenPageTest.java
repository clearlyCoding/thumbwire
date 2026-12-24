package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pages that hide their content from Thumbwire (Android 14 and later; Settings' Internet page on
 * Android 17): Thumbwire names the page, says to use a screenshot, and stops waiting for content
 * that never comes.
 */
public final class HiddenPageTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static JSONObject win(String title, String type, boolean focused, String bounds, JSONObject root) throws Exception {
        JSONObject w = new JSONObject().put("title", title).put("type", type).put("bounds", bounds)
                .put("active", focused).put("focused", focused).put("layer", focused ? 2 : 1);
        if (root != null) w.put("root", root);
        return w;
    }

    static JSONObject text(String pkg, String t) throws Exception {
        return new JSONObject().put("class", "android.widget.TextView").put("package", pkg).put("text", t)
                .put("bounds", "[0,300][1080,400]").put("visible-to-user", true);
    }

    static UiTree.Screen read(JSONObject... wins) throws Exception {
        JSONArray a = new JSONArray();
        for (JSONObject w : wins) a.put(w);
        return UiTree.fromCompanion(new JSONObject().put("windows", a).put("size", new JSONArray().put(1080).put(2400)), false);
    }

    public static void main(String[] args) throws Exception {
        String full = "[0,0][1080,2400]";
        // The Internet page: Android lists the window but gives no content for it.
        UiTree.Screen hidden = read(win("Internet", "TYPE_APPLICATION", true, full, null).put("package", "com.android.settings"),
                win("Status bar", "TYPE_SYSTEM", false, "[0,0][1080,80]", text("com.android.systemui", "10:54")));
        check("hidden page is named", hidden.hiddenWindow.equals("Internet"));
        String shown = hidden.format(150, null);
        check("says the page hides its content and to use a screenshot",
                shown.contains("\"Internet\" hides its content") && shown.contains("mode=screenshot"));
        check("not the generic 'no accessible elements' note", !shown.contains("no accessible elements"));

        check("hidden page's app comes from the companion's window entry", hidden.focusPkg.equals("com.android.settings"));

        // A hidden page whose app Thumbwire couldn't tell: no screenshot suggested.
        UiTree.Screen orphan = read(win("Internet", "TYPE_APPLICATION", true, full, null));
        String orphanText = orphan.format(150, null);
        check("unknown app: named as hidden", orphan.hiddenWindow.equals("Internet") && orphan.focusPkg.isEmpty());
        check("unknown app: doesn't suggest a screenshot", !orphanText.contains("mode=screenshot") && orphanText.contains("can't tell which app"));

        // Who owns a window that hides its content.
        dev.phonebridge.app.a11y.WindowOwners o = new dev.phonebridge.app.a11y.WindowOwners();
        o.seen(7, "com.android.settings");
        check("owner from the window's own events", "com.android.settings".equals(o.owner(7, 0)));
        check("no owner for an unknown window", o.owner(8, 0) == null);
        o.launched("com.android.chrome", "com.android.settings", java.util.Collections.<Integer>emptyList(), 500);
        check("new window after Thumbwire opens another app: unknown (it may hand over to a hidden app)", o.owner(41, 900) == null);
        o.launched("com.android.settings", "com.android.settings", java.util.Arrays.asList(1, 2, 7), 1000);
        check("new window right after Thumbwire starts an app: that app's", "com.android.settings".equals(o.owner(42, 3000)));
        check("and it stays that app's", "com.android.settings".equals(o.owner(42, 60000)));
        check("a window that was already open isn't the launched app's", o.owner(2, 3000) == null);
        check("a new window long after the launch: unknown", o.owner(43, 1000 + 11_000) == null);
        o.launched(null, "com.android.settings", java.util.Collections.<Integer>emptyList(), 70000);
        check("start Android couldn't resolve: no guess", o.owner(44, 70500) == null);
        o.seen(9, "null");
        o.launched("com.samsung.android.settings", "com.samsung.android.settings", java.util.Collections.<Integer>emptyList(), 80000);
        check("a phone maker's own Settings app counts as Settings", "com.samsung.android.settings".equals(o.owner(45, 80500)));
        o.launched("com.android.settings", null, java.util.Collections.<Integer>emptyList(), 90000);
        check("Settings app Android couldn't name: no guess", o.owner(46, 90500) == null);
        check("a missing package isn't recorded", o.owner(9, 0) == null);

        // An ordinary page with content: nothing is hidden.
        UiTree.Screen normal = read(win("Display", "TYPE_APPLICATION", true, full, text("com.android.settings", "Brightness")));
        check("page with content: not hidden", normal.hiddenWindow.isEmpty() && !normal.elements.isEmpty());

        // Mid-transition: Android lists no windows at all. That is loading, not hiding.
        check("no windows at all: not hidden", read().hiddenWindow.isEmpty());

        // The keyboard or an overlay with no content doesn't make the page hidden.
        check("keyboard: not a hidden page", UiTree.hiddenTitle(winObj("Gboard", "TYPE_INPUT_METHOD", full)).isEmpty());
        check("overlay: not a hidden page", UiTree.hiddenTitle(winObj("", "TYPE_ACCESSIBILITY_OVERLAY", full)).isEmpty());
        check("window with no area: not a hidden page", UiTree.hiddenTitle(winObj("Internet", "TYPE_APPLICATION", "[0,0][0,0]")).isEmpty());
        check("untitled hidden window still named", UiTree.hiddenTitle(winObj("", "TYPE_APPLICATION", full)).equals("the window in front"));
        check("no window in front: not hidden", UiTree.hiddenTitle(null).isEmpty());

        // Waiting: a page counts as hidden only after showing no content for a while, so an app
        // that is slow to open isn't taken for one; then the waiting ends.
        check("hidden for 1.5 s: confirmed", Device.hiddenConfirmed(1000, 2500));
        check("hidden for 0.5 s (a slow start): not yet", !Device.hiddenConfirmed(1000, 1500));
        check("never seen hidden: not confirmed", !Device.hiddenConfirmed(-1, 99999));
        check("confirmed well before the old 12 s wait", Device.HIDDEN_CONFIRM_MS <= 2000 && Device.HIDDEN_RECHECK_MS <= 500);

        // The screen tool: a screenshot right away, but not of an off screen or an unknown app.
        check("hidden page, app known, screen on: screenshot", Tools.hiddenPageStep("Internet", "com.android.settings", true).equals("shot"));
        check("screen off: no screenshot (the wake note answers)", Tools.hiddenPageStep("Internet", "com.android.settings", false).isEmpty());
        String unknown = Tools.hiddenPageStep("Internet", "", true);
        check("app unknown: no screenshot, says why", !unknown.equals("shot") && unknown.contains("privacy setting"));
        check("app unknown (null): no screenshot", Tools.hiddenPageStep("Internet", null, true).equals(Tools.UNKNOWN_APP_NOTE));
        check("page not hidden: nothing changes", Tools.hiddenPageStep("", "com.android.settings", true).isEmpty());

        // Masking: a picture of a page Thumbwire can't read says nothing on it could be blacked out.
        check("hidden page picture: says nothing could be masked", Tools.unmaskedNote(hidden).contains("couldn't read this page"));
        check("no element list at all: same note", !Tools.unmaskedNote(null).isEmpty());
        check("readable page: no note", Tools.unmaskedNote(normal).isEmpty());

        // The line after an action on a page that hides its content.
        check("hidden page: no 'unchanged' claim", !Tools.afterActionNote(true, true).contains("unchanged"));
        check("hidden page: says it can't be read", Tools.afterActionNote(true, true).contains("can't read it"));
        check("hidden page, different reading: same note", Tools.afterActionNote(false, true).equals(Tools.afterActionNote(true, true)));
        check("normal page, same reading: unchanged", Tools.afterActionNote(true, false).contains("looks unchanged"));
        check("normal page, changed: no note", Tools.afterActionNote(false, false).isEmpty());
        System.out.println("HiddenPageTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static UiTree.Win winObj(String title, String type, String bounds) {
        UiTree.Win w = new UiTree.Win();
        w.title = title; w.type = type; w.bounds = UiTree.parseBounds(bounds); w.focused = true; w.active = true;
        return w;
    }
}
