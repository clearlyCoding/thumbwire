package dev.phonebridge.app;

/**
 * Free or Plus, as the screens show it. The plan itself lives in one place, bridge.Plan (b.tools.plan), which also
 * decides which tools Claude gets, so the screens and the tools can't disagree. The relay decides which plan an
 * account has; until sign-in or the relay sets it, every phone is on Free.
 */
final class Plan {
    static final int FREE = dev.phonebridge.app.bridge.Plan.FREE, PLUS = dev.phonebridge.app.bridge.Plan.PLUS,
            ENDED = dev.phonebridge.app.bridge.Plan.ENDED;
    static final String MONTHLY = "$4.99", YEARLY = "$39.99";
    /** What Free covers, in the words the screens use. */
    static final String[] FREE_ITEMS = {"Read and answer notifications that have a Reply button", "Play, pause and skip music",
            "Look up your contacts", "Open your apps", "Check battery, Wi-Fi and volume"};
    /** What Plus adds on top of Free. */
    static final String[] PLUS_ITEMS = {"Start with a wake word, no tap needed", "Control any app you can use by touch", "Read what's on your screen",
            "Tap, type, swipe and scroll, zoom", "Copy and paste between apps", "Answer any message, handle any notification",
            "Change any system setting you can get to with taps"};

    private Plan() {}

    /** Thumbwire Lite, the Google Play build. */
    static boolean liteBuild(android.content.Context c) {
        return dev.phonebridge.app.bridge.Plan.isLiteBuild(c);
    }

    static int state(Bridge b) {
        return b.tools.plan.state();
    }

    static boolean yearly(Bridge b) {
        return b.tools.plan.yearly();
    }
}
