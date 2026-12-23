package dev.phonebridge.app;

/**
 * Free or Plus. The relay decides which plan an account has; until that check lands this reads what was last
 * stored in prefs ("plan_state", "plan_yearly"), so every phone shows Free for now.
 */
final class Plan {
    static final int FREE = 0, PLUS = 1, ENDED = 2;
    static final String MONTHLY = "$4.99", YEARLY = "$39.99";
    /** What Free covers, in the words the screens use. */
    static final String[] FREE_ITEMS = {"Read and answer notifications that have a Reply button", "Play, pause and skip music",
            "Look up your contacts", "Open your apps", "Check battery, Wi-Fi and volume"};
    /** What Plus adds on top of Free. */
    static final String[] PLUS_ITEMS = {"Start with a wake word, no tap needed", "Control any app you can use by touch", "Read what's on your screen",
            "Tap, type, swipe and scroll, zoom", "Copy and paste between apps", "Answer any message, handle any notification",
            "Change any system setting you can get to with taps"};

    private Plan() {}

    static int state(Bridge b) {
        return b.prefs.getInt("plan_state", FREE);
    }

    static boolean yearly(Bridge b) {
        return b.prefs.getBoolean("plan_yearly", false);
    }
}
