package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The line at the top of the phone that says what Claude is doing ("Opening Amna's chat to get the
 * address"). Claude may send the words with any call, in {@link #ARG}; without them Thumbwire writes
 * a plain line itself ("Opening Maps"). This class picks the words and when the line goes;
 * a11y.NowStrip draws it. Plain Java apart from org.json, so its test runs on a computer.
 *
 * What never gets into it: codes, card and account numbers and anything else Thumbwire hides, long
 * numbers of any kind, the PIN given to unlock, and typed text that looks like a password. On a
 * locked phone it's only ever Thumbwire's own plain line, which names no app, person or place.
 */
public final class NowLine {
    /** The argument every tool takes on top of its own. */
    public static final String ARG = "doing";
    /** Longer lines are cut at a word (the strip also cuts to the screen's width). */
    static final int MAX = 90;
    /** How long the line outlives the last call: Claude thinks for a few seconds between steps. */
    static final long LINGER_MS = 10_000;
    /** After going back to Claude there's nothing left to watch. */
    static final long BACK_IN_CLAUDE_MS = 2_000;

    /** Where the line is shown. */
    public interface Strip {
        /** Shows this line; null keeps the one that's there. Either way it stays until hideAfter. */
        void show(String text);

        boolean showing();

        /** Takes the line away after this long, unless something is shown before that. */
        void hideAfter(long ms);
    }

    private final Strip strip;
    private final Predicate<String> secret;
    private int running;
    /** The line on the screen is Claude's own words. */
    private boolean claudes;

    /** secret: whether a text holds something Thumbwire hides (Redactor.hasSecret). */
    public NowLine(Strip strip, Predicate<String> secret) {
        this.strip = strip;
        this.secret = secret;
    }

    /** Takes the words out of a call's arguments, so the tools and the log never see them. Null when there are none. */
    public static String take(JSONObject args) {
        Object v = args == null ? null : args.remove(ARG);
        return v instanceof String ? (String) v : null;
    }

    /** Offers the argument on every tool of a listing (in place). */
    public static JSONArray offer(JSONArray listing, JSONObject spec) throws JSONException {
        if (spec == null) return listing;
        for (int i = 0; i < listing.length(); i++) {
            JSONObject schema = listing.getJSONObject(i).getJSONObject("inputSchema");
            JSONObject props = schema.optJSONObject("properties");
            if (props == null) schema.put("properties", props = new JSONObject());
            props.put(ARG, new JSONObject(spec.toString()));
        }
        return listing;
    }

    /** A call is about to run. inFront: the name of the app in front, or null; app: an app's name from its package. */
    public synchronized void start(String tool, JSONObject args, String doing, boolean locked, String inFront, Function<String, String> app) {
        running++;
        String said = locked || tool.equals("unlock") ? null : clean(doing, tool, args);
        if (said != null) {
            claudes = true;
            strip.show(said);
            return;
        }
        // A look at the screen or a wait between two steps: Claude's own line still says it better.
        if (claudes && !locked && strip.showing() && (tool.equals("screen") || tool.equals("wait") || tool.equals("phone_status"))) {
            strip.show(null);
            return;
        }
        claudes = false;
        strip.show(plain(tool, args, locked, inFront, app));
    }

    /** Whether open_app is going back to a Claude app, by name or package. */
    static boolean isClaude(String app) {
        String a = app.toLowerCase(java.util.Locale.ROOT);
        return a.contains("claude") || a.startsWith("com.anthropic.");
    }

    /** That call is over. */
    public synchronized void end(boolean backInClaude) {
        if (running > 0) running--;
        if (running == 0) strip.hideAfter(backInClaude ? BACK_IN_CLAUDE_MS : LINGER_MS);
    }

    // ------------------------------------------------------------------ Claude's words

    private static final Pattern PLACEHOLDER = Pattern.compile("\\[?\\b(?:code|card|iban|account|id|email|phone)[·.][a-z]\\d+\\b\\]?");
    /** Six digits or more, spaced or not: a code, a card, a phone number. A house number or a year stays. */
    private static final Pattern LONG_NUMBER = Pattern.compile("\\+?\\d(?:[ .()-]{0,2}\\d){5,}");
    /** One word with a digit or a symbol in it. */
    private static final Pattern PASSWORDISH = Pattern.compile("(?=\\S*[^\\p{L}\\s])\\S+");
    static final String HIDDEN = "•••";

    /** Claude's words made fit to show, or null when there are none or they hold something private. */
    String clean(String s, String tool, JSONObject args) {
        if (s == null) return null;
        // One line; no control, zero-width or direction-changing characters.
        String t = s.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").replaceAll("[\\p{Cf}&&[^\\u200c\\u200d]]", "").replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) return null;
        if (secret.test(t)) return null;
        if (tool.equals("type_text") && args != null) {
            String typed = args.optString("text").trim();
            if (typed.length() >= 4 && PASSWORDISH.matcher(typed).matches() && t.contains(typed)) return null;
        }
        t = PLACEHOLDER.matcher(t).replaceAll(HIDDEN);
        t = LONG_NUMBER.matcher(t).replaceAll(HIDDEN);
        t = t.replaceAll("[.…]+$", "").trim();
        return t.isEmpty() ? null : cut(t);
    }

    static String cut(String t) {
        if (t.codePointCount(0, t.length()) <= MAX) return t;
        int end = t.offsetByCodePoints(0, MAX - 1), sp = t.lastIndexOf(' ', end);
        return t.substring(0, sp > end / 2 ? sp : end).trim() + "…";
    }

    // ------------------------------------------------------------------ Thumbwire's own words

    /** A plain line for a call Claude said nothing about. Never holds what is typed, searched for or read. */
    static String plain(String tool, JSONObject a, boolean locked, String inFront, Function<String, String> app) {
        String in = locked || inFront == null || inFront.isEmpty() ? "" : " in " + inFront;
        String action = a.optString("action", "");
        switch (tool) {
            case "phone_status": return "Checking the phone";
            case "screen": return "Looking at the screen";
            case "tap": return "Tapping" + in;
            case "type_text": return "Typing" + in;
            case "fill_masked": return "Filling in a hidden code" + in;
            case "reveal_masked": return "Asking to see a hidden code";
            case "scroll": return "Scrolling" + in;
            case "swipe": return "Swiping" + in;
            case "press_key":
                switch (a.optString("key", "").toLowerCase(java.util.Locale.ROOT)) {
                    case "home": return "Going to the home screen";
                    case "back": return "Going back";
                    case "recents": return "Looking at recent apps";
                    case "all_apps": return "Opening the app list";
                    default: return "Pressing a button";
                }
            case "unlock": return "Unlocking the phone";
            case "open_app": return locked ? "Opening an app" : named("Opening ", a.optString("app", ""), app, "Opening an app");
            case "list_apps": return "Looking for an app";
            case "open_intent": return locked || a.isNull("package") ? "Opening a page" : named("Opening ", a.optString("package"), app, "Opening a page");
            case "notifications":
                switch (action) {
                    case "open": return "Opening a notification";
                    case "open_shade": return "Opening the notifications";
                    case "reply": return "Replying to a notification";
                    case "dismiss": case "snooze": return "Clearing a notification";
                    case "press": return "Answering a notification";
                    default: return "Checking notifications";
                }
            case "device_setting": return a.isNull("value") ? "Checking a setting" : "Changing a setting";
            case "media":
                switch (action) {
                    case "status": return "Checking what's playing";
                    case "pause": case "stop": return "Pausing the music";
                    case "next": return "Skipping ahead";
                    case "previous": return "Going back a track";
                    default: return "Playing music";
                }
            case "files":
                switch (action) {
                    case "write": case "mkdir": return "Saving a file";
                    case "delete": return "Deleting a file";
                    default: return "Looking through files";
                }
            case "phone_data":
                switch (a.optString("kind", "")) {
                    case "sms": return "Checking texts";
                    case "calls": return "Checking recent calls";
                    case "calendar": return "Checking the calendar";
                    default: return "Looking up a contact";
                }
            case "clipboard": return action.equals("set") ? "Copying some text" : "Checking the clipboard";
            case "wait": return "Waiting for the phone";
            case "call": return action.equals("answer") ? "Answering the call" : action.equals("end") ? "Ending the call" : "Opening the emergency dialer";
            case "timer": return action.equals("set_alarm") ? "Setting an alarm" : "Setting a timer";
            default: return "Using the phone";
        }
    }

    /** "Opening Maps", from the app's name as Claude wrote it or from its package. */
    private static String named(String verb, String want, Function<String, String> app, String otherwise) {
        String n = want.trim();
        if (n.indexOf('.') > 0 && n.indexOf(' ') < 0) {
            String label = app == null ? null : app.apply(n);
            n = label == null ? "" : label;
        }
        n = n.replaceAll("[\\p{C}\\s]+", " ").trim();
        if (n.isEmpty() || n.length() > 40 || LONG_NUMBER.matcher(n).find()) return otherwise;
        return verb + Character.toUpperCase(n.charAt(0)) + n.substring(1);
    }
}
