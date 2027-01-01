package dev.phonebridge.app.bridge;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Whether the person's own finger is on a control in Thumbwire. Showing an assistant more (hidden
 * values, a private or blocked app) is the user's to decide, so those switches take a real touch
 * only: a message that fools Claude can't have it switch the hiding off. Hiding more stays open to
 * all. Android marks touches made through accessibility, Thumbwire's among them, as no finger's.
 *
 * With a screen reader on, a press shows no finger: the person's double tap reaches the app as the
 * screen reader's own press. But the screen reader also answers to a double tap that Thumbwire makes, so
 * a press counts as the person's only when Thumbwire itself has pressed nothing for {@link #ALONE_MS}.
 */
public final class OwnHand {
    /** A click comes right after the finger lifts. */
    static final long FRESH_MS = 800;
    /** With a screen reader on: how long after Thumbwire's own last press one can still come of it, on a slow phone too. */
    static final long ALONE_MS = 5000;
    /** Thumbwire's presses under way, and when the last one ended. */
    private static final java.util.concurrent.atomic.AtomicInteger pressing = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long pressedAt = Long.MIN_VALUE;
    /** When a press was last refused, so that the answer to that tap can say so. */
    private static volatile long refusedAt = Long.MIN_VALUE;
    private long liftedAt = Long.MIN_VALUE;

    /** A touch that came from a finger or a pen. */
    public static boolean byHand(int toolType) {
        return toolType == MotionEvent.TOOL_TYPE_FINGER || toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_MOUSE;
    }

    /** The one clock for all of this. */
    public static long clock() { return System.nanoTime() / 1_000_000; }

    /** Every touch on the screen or question that holds the switch. Only a finger that was just lifted counts: one resting or scrolling presses nothing. */
    public void touched(int action, int toolType, long now) {
        liftedAt = action == MotionEvent.ACTION_UP && byHand(toolType) ? now : Long.MIN_VALUE;
    }

    /** Thumbwire starts to touch, type or press something for an assistant; {@link #pressed} says that it's over. */
    static void pressing() { pressing.incrementAndGet(); }

    static void pressed(long now) {
        pressedAt = now;
        pressing.decrementAndGet();
    }

    /** Whether a screen reader's press now could come of something Thumbwire did. */
    static boolean thumbwireBusy(long now) {
        return pressing.get() > 0 || (pressedAt != Long.MIN_VALUE && now - pressedAt <= ALONE_MS);
    }

    /**
     * Asked when a switch is pressed. One lift of the finger is good for one press. helped: a screen reader or the like
     * presses for the person, so there is no finger to see; then Thumbwire must have left the screen alone for a while.
     */
    public boolean now(long now, boolean helped) {
        boolean mine = (helped && !thumbwireBusy(now)) || (liftedAt != Long.MIN_VALUE && now - liftedAt <= FRESH_MS);
        liftedAt = Long.MIN_VALUE;
        if (!mine) refusedAt = now;
        return mine;
    }

    /** For the assistant whose tap this was, or nothing. */
    static String refusedSince(long start) {
        return refusedAt < start ? "" : "NOT DONE: only the user's own finger can make Thumbwire show more or switch on \"Finish what I ask\". "
                + "Don't try it another way. If the user asked for it, tell them to tap it themselves.\n";
    }

    /** Of the packages whose accessibility service is on: one that presses for people who can't (TalkBack, Switch Access, Voice Access). */
    static boolean helps(List<String> packages) {
        for (String p : packages) if (!p.startsWith("dev.phonebridge") && (p.contains("talkback") || p.contains("accessibility"))) return true;
        return false;
    }

    public static boolean helped(Context ctx) {
        AccessibilityManager am = (AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
        if (am == null) return false;
        List<String> on = new ArrayList<>();
        for (AccessibilityServiceInfo i : am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK))
            if (i.getId() != null) on.add(i.getId().split("/")[0]);
        return helps(on);
    }

    /** Whether going from one level to the other shows an assistant more of an app. */
    public static boolean showsMore(AppPolicy.Level from, AppPolicy.Level to) { return to.ordinal() < from.ordinal(); }
}
