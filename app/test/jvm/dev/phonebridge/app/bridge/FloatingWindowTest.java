package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/** Other apps' floating windows over a button: tapped where it's open, or the window is moved, never tapped through. */
public final class FloatingWindowTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static JSONObject data(String pkg, String bounds, boolean pip) throws Exception {
        return new JSONObject().put("size", new JSONArray().put(1248).put(1972)).put("windows", new JSONArray()
                .put(new JSONObject().put("package", "com.whatsapp").put("bounds", "[0,0][1248,1972]").put("focused", true))
                .put(new JSONObject().put("package", pkg).put("bounds", bounds).put("pip", pip)));
    }

    public static void main(String[] args) throws Exception {
        String maps = "com.google.android.apps.maps", box = "[744,1188][1206,1804]";
        List<FloatingWindow.Win> w = FloatingWindow.in(data(maps, box, true));
        check("Maps' floating window is seen", w.size() == 1 && w.get(0).pkg.equals(maps));
        check("an ordinary window isn't one", FloatingWindow.in(data(maps, box, false)).isEmpty());
        check("Claude's call card is CallCard's job", FloatingWindow.in(data("com.anthropic.claude", box, true)).isEmpty());

        // Seen on a phone: WhatsApp's Send button half under Maps' floating window; the tap went to Maps.
        int[] send = {1097, 1706, 1223, 1832};
        check("the middle of Send is covered", FloatingWindow.covered(1160, 1769, w));
        int[] p = FloatingWindow.spot(send, w);
        check("no open part of Send is big enough to aim at", p == null);
        int[] g = FloatingWindow.drag(w.get(0), send, 1248, 1972);
        check("Maps is dragged up, starting on it", UiTree.inside(g[0], g[1], w.get(0).b) && g[3] < 1972 / 3);
        int hw = (1206 - 744) / 2, hh = (1804 - 1188) / 2;
        List<FloatingWindow.Win> after = FloatingWindow.in(data(maps,
                "[" + (g[2] - hw) + "," + (g[3] - hh) + "][" + (g[2] + hw) + "," + (g[3] + hh) + "]", true));
        p = FloatingWindow.spot(send, after);
        check("then Send is tapped in its middle", p != null && p[0] == 1160 && p[1] == 1769);

        int[] row = {0, 1200, 1248, 1400};
        p = FloatingWindow.spot(row, FloatingWindow.in(data(maps, "[500,1100][1206,1804]", true)));
        check("a wide row is tapped in its open part", p != null && p[0] < 470 && p[1] > 1200 && p[1] < 1400);
        check("nothing in the way: the middle", FloatingWindow.spot(row, List.of())[0] == 624);

        int[] top = {1097, 100, 1223, 226};
        g = FloatingWindow.drag(FloatingWindow.in(data(maps, "[744,60][1206,676]", true)).get(0), top, 1248, 1972);
        check("dragged down, but not to where Android closes it", g[3] > 1000 && g[3] < 1972 * 2 / 3 && g[2] != 624);

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
