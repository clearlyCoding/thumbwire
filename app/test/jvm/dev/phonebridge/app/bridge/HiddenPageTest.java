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
        UiTree.Screen hidden = read(win("Internet", "TYPE_APPLICATION", true, full, null),
                win("Status bar", "TYPE_SYSTEM", false, "[0,0][1080,80]", text("com.android.systemui", "10:54")));
        check("hidden page is named", hidden.hiddenWindow.equals("Internet"));
        String shown = hidden.format(150, null);
        check("says the page hides its content and to use a screenshot",
                shown.contains("\"Internet\" hides its content") && shown.contains("mode=screenshot"));
        check("not the generic 'no accessible elements' note", !shown.contains("no accessible elements"));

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

        System.out.println("HiddenPageTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static UiTree.Win winObj(String title, String type, String bounds) {
        UiTree.Win w = new UiTree.Win();
        w.title = title; w.type = type; w.bounds = UiTree.parseBounds(bounds); w.focused = true; w.active = true;
        return w;
    }
}
