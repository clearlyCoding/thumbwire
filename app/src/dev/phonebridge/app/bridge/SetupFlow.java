package dev.phonebridge.app.bridge;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.function.Function;

/**
 * The full app's first setup: which screen comes next, what the app may open by itself on the way, and
 * the words that change with the phone. MainActivity draws it. Plain Java, for tests.
 *
 * Day one needs two of Android's approvals, the switch and the battery question. Each is the person's
 * own tap; Thumbwire only opens the question and comes back afterwards. Notifications wait until
 * something works. Thumbwire Lite has a setup of its own, in MainActivity.
 */
public final class SetupFlow {
    public enum Screen {
        /** Before the switch is on: what the phone asks next, and one button. */
        START,
        /** The switch is still off after a try, on a phone that may have blocked it. */
        BLOCKED,
        /** Android's battery question. */
        KEEP_RUNNING,
        /** Giving Claude (or ChatGPT) the link. */
        CONNECT,
        /** Connected; Claude still asks before every tap until its tools are set to Always allow. */
        ALWAYS_ALLOW,
        /** Everything is set: ask for one thing. */
        TRY,
        /** The one thing happened. */
        WORKS,
        HOME
    }

    /** The first request, to see it work ("proof" in the app's settings). Phones set up before this existed have NONE. */
    public static final String NONE = "", WAITING = "waiting", DONE = "done";

    /** What decides the next screen. */
    public static final class State {
        public int sdk = 34;
        /** Thumbwire's switch is on; Android runs it without battery limits. */
        public boolean on, battery;
        public boolean skipBattery;
        /** Setup reached the link once, so a later look at the app doesn't go back to the first screens. */
        public boolean setupDone;
        public boolean connected, allowPending;
        public boolean chatGpt;
        /** How often the person was sent to Accessibility. */
        public int tries;
        /** Android's Advanced Protection keeps the switch off, and no unlocking helps. */
        public boolean advancedProtection;
        /** NONE, WAITING, or DONE while "It works" still shows. */
        public String proof = NONE;
    }

    private SetupFlow() {}

    public static Screen next(State s) {
        if (!s.setupDone) {
            if (!s.on) return s.tries > 0 && s.sdk >= 33 && !s.advancedProtection ? Screen.BLOCKED : Screen.START;
            if (!s.battery && !s.skipBattery) return Screen.KEEP_RUNNING;
            return Screen.CONNECT;
        }
        if (!s.connected) return Screen.CONNECT;
        // ChatGPT has no such setting: that step only says how to start, so a first request answers it.
        if (s.allowPending && !(s.chatGpt && s.proof.equals(DONE))) return Screen.ALWAYS_ALLOW;
        if (s.proof.equals(WAITING)) return Screen.TRY;
        if (s.proof.equals(DONE)) return Screen.WORKS;
        return Screen.HOME;
    }

    /** Which step of three a screen belongs to, or 0. */
    public static int step(Screen s) {
        switch (s) {
            case START: case BLOCKED: return 1;
            case KEEP_RUNNING: return 2;
            case CONNECT: case ALWAYS_ALLOW: return 3;
            default: return 0;
        }
    }

    // ------------------------------------------------------------------ what opens by itself

    /** What the app opens by itself when its screen comes up, each at most once per press of its own button. */
    public enum Auto { NOTHING, BATTERY_QUESTION, SWITCH_AGAIN }

    /**
     * @param batteryAsked  the battery question already opened by itself once
     * @param unlocking     the person was sent to App info by "Unlock it" and has just come back
     */
    public static Auto auto(Screen now, boolean batteryAsked, boolean unlocking) {
        if (now == Screen.KEEP_RUNNING && !batteryAsked) return Auto.BATTERY_QUESTION;
        if (now == Screen.BLOCKED && unlocking) return Auto.SWITCH_AGAIN;
        return Auto.NOTHING;
    }

    /** How long after its own button Thumbwire still brings itself back when the switch goes on. */
    static final long COME_BACK_MS = 15 * 60_000;

    /** The switch has just gone on: bring Thumbwire back, but only for someone its own button sent there. */
    public static boolean comeBack(long sentAt, long now) {
        return sentAt > 0 && now >= sentAt && now - sentAt < COME_BACK_MS;
    }

    // ------------------------------------------------------------------ words over Android's own screens

    /** Where the button landed: Thumbwire's own switch, the list with it, or the page before that list. */
    public enum Landed { OWN_SWITCH, LIST, ACCESSIBILITY }

    /** The short message over Android's settings, where nothing of Thumbwire's can float yet. */
    public static String switchHint(Landed where, boolean samsung) {
        if (where == Landed.OWN_SWITCH) return "Turn the switch on";
        if (where == Landed.ACCESSIBILITY && samsung) return "Tap Installed apps, then Thumbwire";
        return "Tap Thumbwire, then the switch";
    }

    public static final String UNLOCK_HINT = "Three dots, then Allow restricted settings";

    // ------------------------------------------------------------------ "It works"

    /**
     * What the assistant did first, as "opened Maps", or null while nothing has worked yet.
     * @param newestFirst  lines of the action log (Audit.tail)
     * @param since        only actions after this time count
     * @param app          an app's name from its package
     */
    public static String firstAction(List<String> newestFirst, long since, Function<String, String> app) {
        String best = null;
        int rank = 0;
        for (String line : newestFirst) {
            try {
                JSONObject j = new JSONObject(line);
                if (j.optLong("t") < since || !j.optString("status").startsWith("ok")) continue;
                String tool = j.optString("tool");
                JSONObject args = j.optJSONObject("args");
                int r = rank(tool);
                // The oldest of the most telling ones: that is what they asked for first.
                if (r < rank) continue;
                rank = r;
                best = did(tool, args == null ? new JSONObject() : args, app);
            } catch (JSONException ignored) { // a line cut off by a restart
            }
        }
        return best;
    }

    /** An opened app says more than a tap, and a tap more than a look. */
    private static int rank(String tool) {
        switch (tool) {
            case "open_app": return 3;
            case "phone_status": case "screen": case "wait": case "list_apps": return 1;
            default: return 2;
        }
    }

    private static String did(String tool, JSONObject a, Function<String, String> app) {
        switch (tool) {
            case "open_app": {
                String line = NowLine.plain(tool, a, false, null, app);
                return line.equals("Opening an app") ? "opened an app" : "opened " + line.substring("Opening ".length());
            }
            case "phone_status": case "screen": case "wait": case "list_apps": return "reached your phone";
            case "media": return "controlled your music";
            case "timer": return "set a timer";
            case "device_setting": return "checked a setting";
            case "notifications": return "checked your notifications";
            default: return "used your phone";
        }
    }
}
