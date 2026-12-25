package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.util.List;

/**
 * Other apps' floating windows (a map or video in picture-in-picture, a pop-up window). Android
 * gives a touch to the window on top, so a tap meant for a button under one lands on the floating
 * window and the button never hears of it. Every touch is checked here first, against the windows
 * as they are at that moment: the screen may have been read before the window appeared.
 * (Claude's own call card is CallCard's job: that one is swiped aside.)
 */
final class Floating {
    /** How long "send the same tap again" counts as meaning the floating window itself. */
    static final long AGAIN_MS = 90_000;

    static final class Over {
        final String title, pkg;
        final int[] b;

        Over(String title, String pkg, int[] b) {
            this.title = title;
            this.pkg = pkg;
            this.b = b;
        }
    }

    private final Device dev;
    private int[] refusedAt;
    private String refusedPkg = "";
    private long refusedTime;

    Floating(Device dev) { this.dev = dev; }

    /** The floating window that would get a touch at x,y in a /windows or /tree answer, or null. */
    static Over at(JSONObject data, int x, int y) {
        List<UiTree.Win> wins = UiTree.windows(data);
        int[] size = UiTree.size(data), screen = {0, 0, size[0], size[1]};
        UiTree.Win under = UiTree.front(wins), top = null;
        for (UiTree.Win w : wins)
            if (UiTree.floatsOver(w, under, screen) && UiTree.inside(x, y, w.bounds) && (top == null || w.layer > top.layer)) top = w;
        if (top == null) return null;
        // The open notification shade or the keyboard, over both, gets the touch: not the floating window.
        for (UiTree.Win w : wins)
            if (w.bounds != null && w.layer > top.layer && UiTree.inside(x, y, w.bounds)
                    && (w.type.equals("TYPE_INPUT_METHOD") || w.type.equals("TYPE_SYSTEM") && (w.focused || w.active))) return null;
        return new Over(top.title, top.pkg, top.bounds);
    }

    /** Before touching a control of the app underneath: refuses when a floating window would get the touch instead. */
    void notUnder(int x, int y) throws Tools.Bad {
        Over o = look(x, y);
        if (o != null) throw new Tools.Bad(message(o, x, y, false));
    }

    /**
     * For a spot given as a position, which can also mean the floating window itself: the first tap
     * is refused with the reason, and the same tap sent again goes through to the floating window.
     */
    void notUnderUnlessMeant(int x, int y) throws Tools.Bad {
        Over o = look(x, y);
        if (o == null) return;
        synchronized (this) {
            long now = System.currentTimeMillis();
            boolean again = refusedAt != null && now - refusedTime < AGAIN_MS && refusedPkg.equals(o.pkg)
                    && Math.abs(refusedAt[0] - x) <= 40 && Math.abs(refusedAt[1] - y) <= 40;
            refusedAt = again ? null : new int[]{x, y};
            refusedPkg = o.pkg;
            refusedTime = now;
            if (again) return;
        }
        throw new Tools.Bad(message(o, x, y, true));
    }

    private Over look(int x, int y) {
        if (!dev.useCompanion()) return null;
        try {
            return at(dev.companion.req("GET", "/windows", null, 3000), x, y);
        } catch (Exception e) {
            return null; // can't tell (1.0's helper has no /windows): go on as before
        }
    }

    private String message(Over o, int x, int y, boolean position) {
        String name = !o.title.isEmpty() ? o.title : o.pkg.isEmpty() ? "another app" : dev.label(o.pkg);
        return "A floating window (" + name + ", at [" + o.b[0] + "," + o.b[1] + "][" + o.b[2] + "," + o.b[3] + "]) is over (" + x + "," + y
                + "), so the touch would have gone to it. Thumbwire touched nothing. " + HOW
                + (position ? " If you meant the floating window itself, send the same tap again." : "");
    }

    static final String HOW = "Move the floating window first (swipe it to another part of the screen) or scroll until the target is clear of it, then try again.";
}
