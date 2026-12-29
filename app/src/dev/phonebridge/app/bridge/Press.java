package dev.phonebridge.app.bridge;

import java.io.IOException;

/**
 * Taps that reach the screen but that the app ignores.
 *
 * Android marks every touch an accessibility service makes as coming from an "unknown tool", not from
 * a finger, and a service can't change that. Most apps don't care. Lists built on Android's own
 * selection library do: Android's file picker only listens to a finger or a pen, so its rows ignore
 * Thumbwire's touches while its buttons work. Such rows offer the click as an accessibility action
 * instead (it is what a screen reader uses), and that works.
 *
 * So a control that offers the click or the hold only as an action is pressed that way from the start.
 * Any other control gets a touch, as always. When a touch changed nothing and Claude, having looked, sends the
 * same tap again, the second one goes the other way. One tap call never presses twice.
 */
final class Press {
    /** How long "the same tap again" counts as the same try. */
    static final long AGAIN_MS = 90_000;

    static final class Way {
        final UiTree.Element on;
        final String key;
        /** Press the control's own action; false: touch the screen. */
        boolean action;
        /** The other way was tried on it just before, and changed nothing. */
        final boolean second;

        Way(UiTree.Element on, String key, boolean action, boolean second) {
            this.on = on;
            this.key = key;
            this.action = action;
            this.second = second;
        }

        /** What to add to "nothing changed". */
        String advice() {
            if (second) return " A touch and the control's own click both changed nothing. Don't keep trying: use another route, or ask the user to tap it.";
            return " If the picture shows that it did nothing, send the same tap once more: Thumbwire then "
                    + (action ? "touches the screen instead of using the control's own click." : "uses the control's own click instead of a touch.");
        }
    }

    private final Device dev;
    /** The last tap that changed nothing: the control, the screen it was on, how it was pressed and when. */
    private String deadKey, deadScreen;
    private boolean deadAction;
    private long deadAt;

    Press(Device dev) { this.dev = dev; }

    /**
     * How to press what is at x,y; null when only a touch is possible. on: the element meant, or null for a
     * bare position. seen: the screen as read just now, or null when the call doesn't look.
     */
    Way choose(UiTree.Element on, int x, int y, boolean hold, UiTree.Screen seen) {
        UiTree.Screen scr = seen != null ? seen : dev.last;
        if (scr == null) return null;
        if (on != null && (Tools.ONE_SPOT.contains(on.kind) || on.flags.contains("edit") || on.flags.contains("disabled"))) return null;
        UiTree.Element e = on != null && offers(on, hold) ? same(scr, on) : at(scr, x, y);
        if (e == null || !offers(e, hold)) return null;
        String key = (hold ? "hold " : "tap ") + place(e);
        boolean first = hold ? e.holdOnly : e.pressOnly, action = first, second = false;
        synchronized (this) {
            if (seen != null && key.equals(deadKey) && System.currentTimeMillis() - deadAt < AGAIN_MS && seen.signature().equals(deadScreen)) {
                action = !deadAction;
                second = true;
            }
        }
        if (action && seen == null) {
            // The reading may be old: only press what is still there.
            try {
                e = same(dev.dumpUi(false), e);
            } catch (IOException ex) {
                return null;
            }
            if (e == null) return null;
        }
        return new Way(e, key, action, second);
    }

    /** Presses it through its action. False when nothing was pressed, so that a touch can still follow. */
    boolean did(Way w, boolean hold, String before) throws IOException {
        String was = before != null ? before : dev.last.signature(); // read just now, in choose()
        if (dev.press(w.on, hold)) return true;
        // The app said no. Should the screen have changed all the same, it did something: no touch on top of it.
        Device.sleep(400);
        return !dev.dumpUi(false).signature().equals(was);
    }

    /** What became of the tap, for the next one. */
    synchronized void result(Way w, String screen, boolean nothing) {
        if (w == null || !nothing || w.second) {
            deadKey = null;
            return;
        }
        deadKey = w.key;
        deadScreen = screen;
        deadAction = w.action;
        deadAt = System.currentTimeMillis();
    }

    private static boolean offers(UiTree.Element e, boolean hold) {
        return (hold ? e.canHold : e.canPress) && !e.nodeId.isEmpty() && !e.inFloating && e.hiddenBy.isEmpty()
                && !e.flags.contains("edit") && !e.flags.contains("disabled") && !Tools.ONE_SPOT.contains(e.kind);
    }

    private static String place(UiTree.Element e) {
        return e.nodeId + " " + e.cls + " " + java.util.Arrays.toString(e.b) + " " + e.label();
    }

    /** The very same control on another reading: same place in the app, same spot, same words. */
    private static UiTree.Element same(UiTree.Screen scr, UiTree.Element e) {
        for (UiTree.Element c : scr.elements) if (c.nodeId.equals(e.nodeId) && place(c).equals(place(e))) return c;
        return null;
    }

    /** The control a touch at x,y is for: the smallest one there, in the window in front. */
    private static UiTree.Element at(UiTree.Screen scr, int x, int y) {
        UiTree.Element best = null;
        for (UiTree.Element e : scr.elements) {
            if (!e.interactive || e.inFloating || e.window.endsWith(" (not focused)") || !UiTree.inside(x, y, e.b)) continue;
            // A row that only shows a tick isn't pressed itself: what counts is the control in it, or around it.
            if (!(e.flags.contains("click") || e.flags.contains("long") || e.flags.contains("edit") || Tools.ONE_SPOT.contains(e.kind))) continue;
            if (best == null || UiTree.area(e.b) <= UiTree.area(best.b)) best = e;
        }
        return best;
    }
}
