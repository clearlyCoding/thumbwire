package dev.phonebridge.app.bridge;

import java.util.function.BooleanSupplier;

/**
 * One thing handed to Android: a touch, a text, a key, an app being opened. Kept so that a pause can say
 * in Android's own log when the last one was handed over, and so whether what lands on the screen a moment
 * later was already with Android by then. A kind and times only, never what was typed or where.
 */
public final class Step {
    private static final String TAG = "Thumbwire";
    /** The newest one, whichever thread it is on. */
    private static volatile Step last;

    private final String what;
    private final long handed = System.currentTimeMillis();
    private final BooleanSupplier paused;
    private volatile long answered;
    private volatile boolean dropped;

    private Step(String what, BooleanSupplier paused) {
        this.what = what;
        this.paused = paused;
    }

    /** Right before a step: throws {@link Device.Stopped} when the user has paused Thumbwire since this call began. */
    public static Step begin(String what) {
        Step s = new Step(what, Device.pauseCheck());
        last = s; // first, so that a pause from here on either sees it or stops it
        try {
            Device.mayGoOn();
        } catch (Device.Stopped e) {
            s.drop();
            throw e;
        }
        return s;
    }

    /** The same for a step done on another thread, with the pauseCheck of the call it is for: null when it mustn't be done. */
    public static Step begin(String what, BooleanSupplier paused) {
        Step s = new Step(what, paused);
        last = s;
        if (!paused.getAsBoolean()) return s;
        s.drop();
        return null;
    }

    private void drop() {
        dropped = true;
        log("pause: a step (" + what + ") was stopped at " + System.currentTimeMillis() + ", never handed to Android");
    }

    /** Android has answered. */
    public void done() {
        answered = System.currentTimeMillis();
        if (paused.getAsBoolean()) log("pause: a step was under way (" + what + "), handed to Android at " + handed + ", answered at " + answered);
    }

    /** What a pause writes, after it has taken hold: the last step before it. */
    static String atPause(long now) {
        Step s = last;
        if (s == null) return "pause: at " + now + ", no step before it";
        return "pause: at " + now + ", last step (" + s.what + ") " + (s.dropped ? "stopped, never handed to Android"
                : "handed to Android at " + s.handed + (s.answered == 0 ? ", not answered yet" : ", answered at " + s.answered));
    }

    /** A pause has ended a touch that was still being made. */
    public static void logCut(boolean asked) {
        log("pause: the touch under way was " + (asked ? "cut short" : "NOT cut short") + " at " + System.currentTimeMillis());
    }

    static void logPause() {
        log(atPause(System.currentTimeMillis()));
    }

    private static void log(String line) {
        android.util.Log.i(TAG, line);
    }
}
