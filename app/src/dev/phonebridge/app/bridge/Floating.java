package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Other apps' floating windows (a map or video in picture-in-picture, a pop-up window). Android
 * gives a touch to the window on top, so a tap meant for a button under one lands on the floating
 * window and the button never hears of it. Every touch is checked here first, against the windows
 * as they are at that moment: the screen may have been read before the window appeared.
 * A control that is only partly covered is touched on its free part; a picture-in-picture window
 * over all of it is dragged to another part of the screen first. Anything else is refused, with the
 * reason. (Claude's own call card is CallCard's job: that one is swiped aside.)
 */
final class Floating {
    /** How long "send the same tap again" counts as meaning the floating window itself. */
    static final long AGAIN_MS = 90_000;

    static final class Over {
        final String title, pkg;
        final int[] b;
        /** Picture-in-picture: Android lets it be dragged by any part of it. Other floating windows have a title bar or none. */
        final boolean pip;

        Over(String title, String pkg, int[] b, boolean pip) {
            this.title = title;
            this.pkg = pkg;
            this.b = b;
            this.pip = pip;
        }
    }

    private final Device dev;
    private int[] refusedAt;
    private String refusedPkg = "";
    private long refusedTime;

    /** False for apps the user blocked in Thumbwire's privacy settings: their window isn't moved either. */
    private final Predicate<String> mayMove;
    /** The windows this tool call moved, for its reply. */
    private final ThreadLocal<List<String>> moved = ThreadLocal.withInitial(ArrayList::new);
    /** How long to watch a window settle after dragging it. */
    static long settleMs = 1500;

    Floating(Device dev) { this(dev, p -> true); }

    Floating(Device dev, Predicate<String> mayMove) {
        this.dev = dev;
        this.mayMove = mayMove;
    }

    /** A picture-in-picture window also takes touches just outside its edge, where it is resized: this far, on a 1080 wide screen. */
    static final int RIM = 30;

    private static int rim(int[] size) { return RIM * Math.min(size[0], size[1]) / 1080; }

    /** Where a floating window takes touches. */
    private static int[] takes(UiTree.Win w, int[] size) {
        if (!w.pip || w.bounds == null) return w.bounds;
        int r = rim(size);
        return new int[]{w.bounds[0] - r, w.bounds[1] - r, w.bounds[2] + r, w.bounds[3] + r};
    }

    /** The floating window that would get a touch at x,y in a /windows or /tree answer, or null. */
    static Over at(JSONObject data, int x, int y) {
        List<UiTree.Win> wins = UiTree.windows(data);
        int[] size = UiTree.size(data), screen = {0, 0, size[0], size[1]};
        UiTree.Win under = UiTree.front(wins), top = null;
        for (UiTree.Win w : wins)
            if (UiTree.floatsOver(w, under, screen) && UiTree.inside(x, y, takes(w, size)) && (top == null || w.layer > top.layer)) top = w;
        if (top == null) return null;
        // The open notification shade or the keyboard, over both, gets the touch: not the floating window.
        for (UiTree.Win w : wins)
            if (w.bounds != null && w.layer > top.layer && UiTree.inside(x, y, w.bounds)
                    && (w.type.equals("TYPE_INPUT_METHOD") || w.type.equals("TYPE_SYSTEM") && (w.focused || w.active))) return null;
        return new Over(top.title, top.pkg, top.bounds, top.pip);
    }

    /** Before touching a control of the app underneath: refuses when a floating window would get the touch instead. */
    void notUnder(int x, int y) throws Tools.Bad {
        Over o = look(x, y);
        if (o != null) throw new Tools.Bad(message(o, x, y, false));
    }

    /**
     * For a spot given as a position, which can also mean the floating window itself: the first tap
     * is refused with the reason, and the same tap sent again goes through to the floating window (true).
     */
    boolean notUnderUnlessMeant(int x, int y) throws Tools.Bad {
        Over o = look(x, y);
        if (o == null) return false;
        // The voice call's own window has a button that ends the call: a second tap doesn't get through to that one.
        if (CallCard.CALL_APPS.contains(o.pkg)) throw new Tools.Bad(message(o, x, y, false));
        synchronized (this) {
            long now = System.currentTimeMillis();
            boolean again = refusedAt != null && now - refusedTime < AGAIN_MS && refusedPkg.equals(o.pkg)
                    && Math.abs(refusedAt[0] - x) <= 40 && Math.abs(refusedAt[1] - y) <= 40;
            refusedAt = again ? null : new int[]{x, y};
            refusedPkg = o.pkg;
            refusedTime = now;
            if (again) return true;
        }
        throw new Tools.Bad(message(o, x, y, true));
    }

    private Over look(int x, int y) {
        JSONObject d = windows();
        return d == null ? null : at(d, x, y); // can't tell (1.0's helper has no /windows): go on as before
    }

    private String message(Over o, int x, int y, boolean position) {
        return "A floating window (" + name(o) + ", at [" + o.b[0] + "," + o.b[1] + "][" + o.b[2] + "," + o.b[3] + "]) is over (" + x + "," + y
                + "), so the touch would have gone to it. Thumbwire touched nothing. " + HOW
                + (position ? " If you meant the floating window itself, send the same tap again." : "");
    }

    private String name(Over o) { return !o.title.isEmpty() ? o.title : o.pkg.isEmpty() ? "another app" : dev.label(o.pkg); }

    // ------------------------------------------------------------------ getting past one

    /** Starts a tool call: forgets what the last one on this thread moved. */
    void begin() { moved.get().clear(); }

    /** What this tool call moved, for its reply, or null. */
    String note() {
        List<String> m = moved.get();
        return m.isEmpty() ? null : "(Moved the floating window " + String.join(", ", m) + " out of the way first.)";
    }

    /** Where a finger can come down: x,y, else another place along the same line, else x,y after moving the window. */
    int[] start(int x, int y, int[] region, boolean alongX) throws Tools.Bad {
        JSONObject data = windows();
        if (data == null || at(data, x, y) == null) return new int[]{x, y};
        for (int eighths : new int[]{2, 6, 1, 7}) {
            int px = alongX ? region[0] + (region[2] - region[0]) * eighths / 8 : x, py = alongX ? y : region[1] + (region[3] - region[1]) * eighths / 8;
            if (at(data, px, py) == null) return new int[]{px, py};
        }
        return reach(new int[]{x - 20, y - 20, x + 20, y + 20}, x, y, true, new ArrayList<>());
    }

    /**
     * Where to touch the control b, meant to be touched at x,y: there when nothing floats over it,
     * else a free part of it, else there after moving the window. covered: the screen read said a
     * floating window is over it. others: the other controls on the screen, whose spots aren't free
     * (a row's own menu button). Throws when the touch can't reach it; nothing was touched then.
     */
    int[] reach(int[] b, int x, int y, boolean covered, List<int[]> others) throws Tools.Bad {
        for (int tries = 0; ; tries++) {
            JSONObject data = windows();
            if (data == null) {
                if (!covered) return new int[]{x, y}; // can't tell (1.0's helper has no /windows): go on as before
                throw new Tools.Bad("A floating window is over (" + x + "," + y + "), so the touch would have gone to it. Thumbwire touched nothing. " + HOW);
            }
            Over o = at(data, x, y);
            if (o == null) return new int[]{x, y};
            int[] free = freeSpot(data, b, others);
            if (free != null) return free;
            int[] g = tries < 2 && o.pip && !o.pkg.isEmpty() && mayMove.test(o.pkg) ? drag(o.b, b, UiTree.size(data)) : null;
            if (g == null) throw new Tools.Bad(message(o, x, y, false));
            move(o, g, x, y);
        }
    }

    /** Smallest free part that is worth touching, and how far from its edges to stay, in pixels of a 1080 wide screen. */
    private static final int MIN_FREE = 48, EDGE = 12;

    /** The middle of the largest part of b that nothing floats over and no other control has, or null. */
    static int[] freeSpot(JSONObject data, int[] b, List<int[]> others) {
        int[] size = UiTree.size(data), vis = UiTree.intersect(b, new int[]{0, 0, size[0], size[1]});
        if (vis == null) return null;
        List<int[]> taken = new ArrayList<>();
        for (int[] o : others) {
            // Around it (the list it is in, its own row) isn't in the way; inside it or across it is.
            if (o != b && !(o[0] <= b[0] && o[1] <= b[1] && o[2] >= b[2] && o[3] >= b[3])) taken.add(o);
        }
        List<UiTree.Win> wins = UiTree.windows(data);
        UiTree.Win under = UiTree.front(wins);
        for (UiTree.Win w : wins) {
            if (w.bounds == null || w == under) continue;
            if (UiTree.floatsOver(w, under, new int[]{0, 0, size[0], size[1]}) || w.type.equals("TYPE_INPUT_METHOD")
                    || w.type.equals("TYPE_SYSTEM") && UiTree.area(w.bounds) * 10L < (long) size[0] * size[1] * 9L) taken.add(takes(w, size));
        }
        int min = MIN_FREE * Math.min(size[0], size[1]) / 1080, edge = EDGE * Math.min(size[0], size[1]) / 1080;
        List<int[]> parts = new ArrayList<>();
        parts.add(vis);
        for (int[] t : taken) {
            List<int[]> next = new ArrayList<>();
            for (int[] p : parts) {
                int[] c = UiTree.intersect(p, t);
                if (c == null) { next.add(p); continue; }
                // The four strips around the covered part; they may overlap, which is fine.
                for (int[] s : new int[][]{{p[0], p[1], p[2], c[1]}, {p[0], c[3], p[2], p[3]}, {p[0], p[1], c[0], p[3]}, {c[2], p[1], p[2], p[3]}})
                    if (s[2] - s[0] >= min && s[3] - s[1] >= min) next.add(s);
            }
            parts = next;
            if (parts.size() > 200) return null; // a page full of overlapping controls: not worth it
        }
        int[] best = null;
        for (int[] p : parts)
            if (p[2] - p[0] >= min + edge && p[3] - p[1] >= min && (best == null || UiTree.area(p) > UiTree.area(best))) best = p;
        return best == null ? null : new int[]{(best[0] + best[2]) / 2, (best[1] + best[3]) / 2};
    }

    /**
     * x1, y1, x2, y2 of the drag that takes a picture-in-picture window at w off the control b, or
     * null when no place fits. Android lets it rest at the left or right edge at any height, and
     * closes it when it is dropped at the bottom in the middle: it is never let go in the lowest
     * quarter of the screen.
     */
    static int[] drag(int[] w, int[] b, int[] size) {
        int ww = w[2] - w[0], wh = w[3] - w[1], gap = Math.max(size[0] / 40, rim(size) + 2);
        if (ww <= 0 || wh <= 0 || w[0] < 0 || w[2] > size[0] || w[1] < 0 || w[3] > size[1]) return null; // tucked away at the side
        boolean right = w[0] + w[2] > size[0];
        int sx = (w[0] + w[2]) / 2, sy = (w[1] + w[3]) / 2, low = size[1] * 3 / 4;
        int[] best = null;
        long bestFar = 0;
        for (boolean side : new boolean[]{right, !right}) {
            int x1 = side ? size[0] - gap - ww : gap;
            for (int y1 : new int[]{b[1] - gap - wh, b[3] + gap, size[1] / 10, low - wh}) {
                int[] at = {x1, y1, x1 + ww, y1 + wh};
                if (y1 < size[1] / 20 || y1 + wh > low || UiTree.intersect(at, new int[]{b[0] - gap / 2, b[1] - gap / 2, b[2] + gap / 2, b[3] + gap / 2}) != null) continue;
                int ex = x1 + ww / 2, ey = y1 + wh / 2;
                long far = Math.abs(ex - sx) + Math.abs(ey - sy);
                if (best == null || far < bestFar) { best = new int[]{sx, sy, ex, ey}; bestFar = far; }
            }
        }
        return best;
    }

    /** Drags it and waits until it stands still. Holding it still before letting go keeps Android from throwing it further. */
    private void move(Over o, int[] g, int x, int y) {
        try {
            dragAndHold(g);
            Over last = null;
            long end = System.currentTimeMillis() + settleMs;
            while (System.currentTimeMillis() < end) {
                Device.sleep(150);
                JSONObject d = windows();
                Over now = d == null ? null : at(d, x, y);
                if (now == null || last != null && java.util.Arrays.equals(last.b, now.b) && !java.util.Arrays.equals(o.b, now.b)) break;
                last = now;
            }
            Device.sleep(Math.min(250, settleMs)); // the last bit of its glide to the edge
            JSONObject d = windows();
            Over now = d == null ? null : at(d, x, y);
            if (now == null || !now.pkg.equals(o.pkg)) moved.get().add(name(o));
        } catch (Exception ignored) {
            // the drag didn't reach the screen: counts as a try
        }
        dev.takeTouchNote(); // about this drag, not the touch asked for; the check above settles it
    }

    private void dragAndHold(int[] g) throws java.io.IOException {
        JSONArray pts = new JSONArray().put(new JSONArray().put(g[0]).put(g[1])).put(new JSONArray().put(g[2]).put(g[3]));
        int way = Math.abs(g[2] - g[0]) + Math.abs(g[3] - g[1]), hold = Math.max(20, way / 10);
        for (int i = 0; i < hold; i++) pts.put(new JSONArray().put(g[2] + (i % 2 == 0 ? 3 : 0)).put(g[3]));
        dev.stroke(pts, 1000);
    }

    // ------------------------------------------------------------------ closing one

    /** What press_key takes for closing the floating window. */
    static final java.util.Set<String> CLOSE = new java.util.HashSet<>(java.util.Arrays.asList("close_floating", "close_floating_window",
            "close_pip", "close_picture_in_picture", "dismiss_floating", "dismiss_floating_window", "dismiss_pip"));

    /** The picture-in-picture window in a /windows or /tree answer (Android shows one at a time), or null. calls: count an assistant's own call too. */
    static Over pip(List<UiTree.Win> wins, boolean calls) {
        UiTree.Win top = null;
        for (UiTree.Win w : wins)
            if (w.pip && w.bounds != null && (calls || !CallCard.CALL_APPS.contains(w.pkg)) && (top == null || w.layer > top.layer)) top = w;
        return top == null ? null : new Over(top.title, top.pkg, top.bounds, true);
    }

    /** The app of the floating video or map on the screen, or null. */
    String app() {
        JSONObject d = windows();
        Over o = d == null ? null : pip(UiTree.windows(d), false);
        return o == null ? null : o.pkg;
    }

    /** Whether x,y is on a picture-in-picture window now. */
    boolean isPip(int x, int y) {
        JSONObject d = windows();
        Over o = d == null ? null : at(d, x, y);
        return o != null && o.pip;
    }

    /** Where the floating window is, to tell afterwards whether it moved or closed; null when there is none. */
    int[] where() {
        JSONObject d = windows();
        Over o = d == null ? null : pip(UiTree.windows(d), true);
        return o == null ? null : o.b;
    }

    /**
     * Where Android's own X for a dragged picture-in-picture window is: in the middle at the
     * bottom, about 100 to 150 dp up, and it pulls the window in from some way off. x1, y1, x2, y2;
     * lower: a second try nearer the edge, for phones that draw it further down.
     */
    static int[] closing(int[] w, int[] size, boolean lower) {
        int[] on = UiTree.intersect(w, new int[]{0, 0, size[0], size[1]}); // tucked away at the side, only a strip shows
        if (on == null) return null;
        int dp100 = Math.min(size[0], size[1]) / 4; // about 100 dp on a phone, whatever its resolution
        return new int[]{(on[0] + on[2]) / 2, (on[1] + on[3]) / 2, size[0] / 2, size[1] - dp100 * (lower ? 7 : 12) / 10};
    }

    /** Drags the floating window onto Android's X and checks that it went. media: to quieten an app that plays on. */
    String close(Media media) throws Tools.Bad {
        JSONObject d = windows();
        if (d == null) throw new Tools.Bad("Thumbwire can't see the windows on the screen right now, so it closed nothing. Try again in a moment.");
        Over o = pip(UiTree.windows(d), false);
        if (o == null) {
            Over call = pip(UiTree.windows(d), true);
            return call == null ? "There is no floating window on the screen, so there is nothing to close."
                    : "The only floating window is the voice call with " + name(call) + " itself. Closing it could end the call, so Thumbwire left it.";
        }
        if (!mayMove.test(o.pkg)) throw new Tools.Bad("The floating window belongs to an app that is blocked in Thumbwire's privacy settings, so Thumbwire left it. "
                + "The user can change that in Thumbwire › Privacy, or drag it to the X at the bottom themselves.");
        String name = name(o), app = o.pkg.isEmpty() ? null : o.pkg;
        boolean played = app != null && media.playing(app);
        for (int tries = 0; tries < 2; tries++) {
            int[] g = closing(o.b, UiTree.size(d), tries > 0);
            if (g == null) break;
            try {
                dragAndHold(g);
            } catch (java.io.IOException ignored) {
                // it may have reached the screen all the same: the check below settles it
            }
            dev.takeTouchNote();
            long end = System.currentTimeMillis() + settleMs;
            boolean gone;
            do {
                Device.sleep(150);
                JSONObject now = windows();
                if (now != null) d = now;
                Over left = pip(UiTree.windows(d), false);
                gone = now != null && (left == null || !left.pkg.equals(o.pkg));
                if (left != null && !gone) o = left;
            } while (!gone && System.currentTimeMillis() < end);
            if (gone) return "Closed the floating window " + name + "." + (!played ? "" : app != null && media.quiet(app)
                    ? " It was still playing, so Thumbwire paused it too." : media.playing(app) ? " Its sound is still playing: use media stop." : "");
        }
        return "NOT CLOSED: the floating window " + name + " is still on the screen, at [" + o.b[0] + "," + o.b[1] + "][" + o.b[2] + "," + o.b[3]
                + "], after Thumbwire dragged it to the X at the bottom twice. Tap it once, look with screen mode=screenshot and tap the X on it.";
    }

    private JSONObject windows() {
        if (!dev.useCompanion()) return null;
        try {
            return dev.companion.req("GET", "/windows", null, 3000);
        } catch (Exception e) {
            return null;
        }
    }

    static final String HOW = "Move the floating window first (swipe it to another part of the screen), or scroll until the target is clear of it, then try again. If the user is done with it, press_key key=close_floating closes it.";
}
