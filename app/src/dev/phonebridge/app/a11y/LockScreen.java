package dev.phonebridge.app.a11y;

/** What is showing over the lock screen, for the unlock tool. */
public final class LockScreen {
    private LockScreen() {}

    /** What the unlock step does next. */
    public enum Step {
        /** Enter the PIN on the system UI's PIN screen. */
        ENTER,
        /** Bring up the PIN screen from the lock screen (lock icon, then a swipe). */
        FIND,
        /** Press nothing: another app is in front; the caller asks Android for the PIN screen. */
        OCCLUDED
    }

    /**
     * Whether another app's screen is showing over the lock screen (an alarm or an expired timer in
     * the Clock app, an incoming call): the lock screen has no lock icon to tap then, and a swipe
     * would land on that app (it could stop or snooze the alarm).
     */
    public static boolean covered(String activePkg, String ownPkg) {
        return covered(activePkg, ownPkg, true);
    }

    /**
     * As above, but only when Android lists a window of that app right now ({@code appWindowShown}):
     * just after waking, the active window can still name the app that was open before the lock.
     */
    public static boolean covered(String activePkg, String ownPkg, boolean appWindowShown) {
        return appWindowShown && activePkg != null && !activePkg.isEmpty() && !"com.android.systemui".equals(activePkg)
                && !activePkg.equals(ownPkg);
    }

    /**
     * The next step. With another app in front, only the system UI's PIN screen counts (a keypad
     * in that app never does) and nothing is swiped; without it, the lock screen is searched as usual.
     */
    public static Step next(boolean covered, boolean systemUiPinScreen) {
        if (covered) return systemUiPinScreen ? Step.ENTER : Step.OCCLUDED;
        return systemUiPinScreen ? Step.ENTER : Step.FIND;
    }
}
