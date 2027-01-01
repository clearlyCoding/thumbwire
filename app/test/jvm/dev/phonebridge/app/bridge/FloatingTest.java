package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Buttons under another app's floating window (GitHub issue 2: Maps' small window over a dialer's
 * call button took the tap, and Thumbwire reported a tap on the button).
 */
public final class FloatingTest {
    static int pass, fail;
    static final String DIALER = "com.google.android.dialer", MAPS = "com.google.android.apps.maps", FULL = "[0,0][1080,2400]", CORNER = "[600,1700][1040,1950]";

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static JSONObject button(String pkg, String t, String bounds) throws Exception {
        return new JSONObject().put("class", "android.widget.Button").put("package", pkg).put("text", t)
                .put("clickable", true).put("enabled", true).put("bounds", bounds);
    }

    static JSONObject win(String title, String pkg, String type, String bounds, int layer, boolean focused, JSONObject... kids) throws Exception {
        JSONArray k = new JSONArray();
        for (JSONObject x : kids) k.put(x);
        return new JSONObject().put("title", title).put("type", type).put("bounds", bounds).put("active", focused).put("focused", focused)
                .put("layer", layer).put("package", pkg)
                .put("root", new JSONObject().put("class", "android.widget.FrameLayout").put("package", pkg).put("bounds", bounds).put("children", k));
    }

    static JSONObject dialer() throws Exception {
        return win("Phone", DIALER, "TYPE_APPLICATION", FULL, 1, true, button(DIALER, "Call", "[700,1750][900,1900]"), button(DIALER, "Contacts", "[40,2200][300,2350]"));
    }

    static JSONObject maps() throws Exception {
        return win("Maps", MAPS, "TYPE_APPLICATION", CORNER, 5, false, button(MAPS, "Expand", "[620,1720][720,1800]")).put("pip", true);
    }

    static JSONObject data(JSONObject... wins) throws Exception {
        JSONArray a = new JSONArray();
        for (JSONObject w : wins) a.put(w);
        return new JSONObject().put("ok", true).put("windows", a).put("size", new JSONArray().put(1080).put(2400));
    }

    static UiTree.Element el(UiTree.Screen s, String text) {
        for (UiTree.Element e : s.elements) if (e.text.equals(text)) return e;
        throw new IllegalStateException("no " + text);
    }

    /** A phone that lists the given windows. */
    static Floating on(JSONObject[] now) {
        return new Floating(new Device(null, new A11yApi() {
            @Override public boolean available() { return true; }
            @Override public void forget() {}
            @Override public Raw raw(String m, String p, JSONObject b, int t) throws java.io.IOException { throw new java.io.IOException("no"); }
            @Override public JSONObject req(String m, String path, JSONObject b, int t) throws java.io.IOException {
                if (now[0] == null || !path.equals("/windows")) throw new java.io.IOException("no such endpoint");
                return now[0];
            }
        }));
    }

    static String refusal(Floating f, int x, int y, boolean position) {
        try {
            if (position) f.notUnderUnlessMeant(x, y); else f.notUnder(x, y);
            return "";
        } catch (Tools.Bad e) {
            return e.getMessage();
        }
    }

    public static void main(String[] args) throws Exception {
        // The screen read says which buttons are under it.
        UiTree.Screen s = UiTree.fromCompanion(data(dialer(), maps()), false);
        check("the button under Maps' floating window is marked", el(s, "Call").underFloating && el(s, "Call").line().contains("covered by floating window Maps"));
        check("a button beside it isn't", el(s, "Contacts").hiddenBy.isEmpty());
        check("the floating window's own button isn't", el(s, "Expand").hiddenBy.isEmpty() && el(s, "Expand").inFloating);
        check("a copy keeps the mark", el(s, "Call").copy().underFloating);
        s = UiTree.fromCompanion(data(dialer().put("focused", false).put("active", false), maps().put("focused", true).put("active", true)), false);
        check("also while the floating window has the focus", el(s, "Call").underFloating);
        s = UiTree.fromCompanion(data(win("Maps", MAPS, "TYPE_APPLICATION", FULL, 1, true, button(MAPS, "Go", "[700,1750][900,1900]")), maps()), false);
        check("also over its own app's full window, with the same name", el(s, "Go").underFloating && el(s, "Expand").hiddenBy.isEmpty());
        s = UiTree.fromCompanion(data(dialer().put("layer", 9), maps()), false);
        check("a floating window behind the app covers nothing", el(s, "Call").hiddenBy.isEmpty());

        // Other windows.
        s = UiTree.fromCompanion(data(dialer(), win("Chat", "org.chat", "TYPE_APPLICATION", CORNER, 5, false)), false);
        check("another app's pop-up window counts", el(s, "Call").underFloating);
        s = UiTree.fromCompanion(data(dialer(), win("Chat", "org.chat", "TYPE_APPLICATION", FULL, 5, false)), false);
        check("a full-screen window doesn't count as floating", !el(s, "Call").underFloating);
        s = UiTree.fromCompanion(data(dialer(), win("Menu", DIALER, "TYPE_APPLICATION", CORNER, 5, false)), false);
        check("nor does the app's own menu (as before)", !el(s, "Call").underFloating);
        s = UiTree.fromCompanion(data(win("Phone", DIALER, "TYPE_APPLICATION", "[0,0][1080,1190]", 1, true, button(DIALER, "Call", "[700,900][900,1100]")),
                win("Chat", "org.chat", "TYPE_APPLICATION", "[0,1210][1080,2400]", 5, false)), false);
        check("split screen: the other half covers nothing", el(s, "Call").hiddenBy.isEmpty());

        // Right before the touch: also a window that appeared after the screen was read.
        JSONObject[] now = {data(dialer())};
        Floating f = on(now);
        check("nothing floating: goes ahead", refusal(f, 800, 1825, false).isEmpty() && refusal(f, 800, 1825, true).isEmpty());
        now[0] = data(dialer(), maps());
        String why = refusal(f, 800, 1825, false);
        check("a floating window that has just appeared: refused, named, with what to do",
                why.contains("Maps") && why.contains("touched nothing") && why.contains("Move the floating window"));
        check("and refused each time for a button", !refusal(f, 800, 1825, false).isEmpty());
        check("beside it: goes ahead", refusal(f, 200, 2300, false).isEmpty());
        why = refusal(f, 800, 1825, true);
        check("a position: refused first, and says how to mean the window itself", why.contains("send the same tap again"));
        check("the same tap again reaches the floating window", refusal(f, 805, 1830, true).isEmpty());
        check("only once", !refusal(f, 800, 1825, true).isEmpty());
        check("a different spot on it is asked about again", !refusal(f, 620, 1720, true).isEmpty());
        now[0] = data(dialer(), win("Voice", "com.anthropic.claude", "TYPE_APPLICATION", CORNER, 9, false));
        why = refusal(f, 800, 1825, true);
        check("the voice call's own window: refused, with no way through to its end button",
                why.contains("touched nothing") && !why.contains("same tap again") && !refusal(f, 800, 1825, true).isEmpty());
        now[0] = data(dialer(), maps(), win("Notification shade", "com.android.systemui", "TYPE_SYSTEM", FULL, 20, true));
        check("the open notification shade is on top of it: goes ahead", refusal(f, 800, 1825, false).isEmpty());
        now[0] = data(dialer(), maps(), win("Status bar", "com.android.systemui", "TYPE_SYSTEM", "[0,0][1080,90]", 20, false));
        check("the status bar changes nothing", !refusal(f, 800, 1825, false).isEmpty());
        now[0] = data(dialer(), win("Allow?", "com.google.android.permissioncontroller", "TYPE_APPLICATION", CORNER, 5, true));
        check("a question in front with the focus can be tapped by position", refusal(f, 800, 1825, true).isEmpty());
        now[0] = null;
        check("1.0's helper can't list windows: works as before", refusal(f, 800, 1825, false).isEmpty());

        System.out.println("FloatingTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
