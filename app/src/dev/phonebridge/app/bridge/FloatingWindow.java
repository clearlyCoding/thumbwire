package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Other apps' small floating windows (Maps while navigating, a video) over the spot Claude wants to
 * tap. Android gives such a touch to the floating window, so the button under it never gets it.
 * Thumbwire taps a part of the button that isn't covered, or moves the window aside first. It never
 * closes the window. Floating still checks the spot right before the touch, and refuses for windows this
 * can't move (pop-up windows). Claude's own call card is CallCard's job.
 */
final class FloatingWindow {
    /** A floating window also takes touches just outside its edge (that is where it is resized). */
    static final int EDGE = 30;
    /** The smallest uncovered part worth aiming at. */
    static final int MIN = 24;
    static long settleMs = 1500;

    static final class Win {
        final String pkg;
        final int[] b;

        Win(String pkg, int[] b) {
            this.pkg = pkg;
            this.b = b;
        }
    }

    private FloatingWindow() {}

    /** The picture-in-picture windows in a /windows answer, but not Claude's call card. */
    static List<Win> in(JSONObject data) {
        JSONArray s = data.optJSONArray("size"), ws = data.optJSONArray("windows");
        int[] screen = {0, 0, s == null ? 1080 : s.optInt(0, 1080), s == null ? 2400 : s.optInt(1, 2400)};
        List<Win> out = new ArrayList<>();
        for (int i = 0; ws != null && i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            if (w == null || !w.optBoolean("pip")) continue;
            JSONObject root = w.optJSONObject("root");
            String pkg = root != null ? root.optString("package") : w.optString("package");
            int[] b = UiTree.parseBounds(w.optString("bounds"));
            if (b != null) b = UiTree.intersect(b, screen);
            if (b != null && !CallCard.CALL_APPS.contains(pkg)) out.add(new Win(pkg, b));
        }
        return out;
    }

    static boolean covered(int x, int y, List<Win> wins) {
        for (Win w : wins)
            if (x >= w.b[0] - EDGE && x < w.b[2] + EDGE && y >= w.b[1] - EDGE && y < w.b[3] + EDGE) return true;
        return false;
    }

    /** Where to touch the target: its middle if nothing covers it, else its largest open part, else null. */
    static int[] spot(int[] t, List<Win> wins) {
        int cx = (t[0] + t[2]) / 2, cy = (t[1] + t[3]) / 2;
        if (!covered(cx, cy, wins)) return new int[]{cx, cy};
        TreeSet<Integer> xs = new TreeSet<>(), ys = new TreeSet<>();
        xs.add(t[0]);
        xs.add(t[2]);
        ys.add(t[1]);
        ys.add(t[3]);
        for (Win w : wins) {
            for (int x : new int[]{w.b[0] - EDGE, w.b[2] + EDGE}) if (x > t[0] && x < t[2]) xs.add(x);
            for (int y : new int[]{w.b[1] - EDGE, w.b[3] + EDGE}) if (y > t[1] && y < t[3]) ys.add(y);
        }
        Integer[] x = xs.toArray(new Integer[0]), y = ys.toArray(new Integer[0]);
        int[] best = null;
        long bestArea = 0;
        for (int i = 0; i + 1 < x.length; i++)
            for (int j = 0; j + 1 < y.length; j++) {
                int w = x[i + 1] - x[i], h = y[j + 1] - y[j], mx = (x[i] + x[i + 1]) / 2, my = (y[j] + y[j + 1]) / 2;
                if (w < MIN || h < MIN || covered(mx, my, wins) || (long) w * h <= bestArea) continue;
                best = new int[]{mx, my};
                bestArea = (long) w * h;
            }
        return best;
    }

    /**
     * x1, y1, x2, y2, ms of the drag that takes the window to the other half of the screen. Straight up
     * or down at its own side, and never low: Android closes a floating window let go at the bottom.
     */
    static int[] drag(Win w, int[] target, int screenW, int screenH) {
        int cx = (w.b[0] + w.b[2]) / 2, cy = (w.b[1] + w.b[3]) / 2;
        boolean up = (target[1] + target[3]) / 2 > screenH / 2;
        int side = cx < screenW / 2 ? screenW / 5 : screenW * 4 / 5;
        return new int[]{cx, cy, side, up ? screenH / 5 : screenH * 3 / 5, 600};
    }
}
