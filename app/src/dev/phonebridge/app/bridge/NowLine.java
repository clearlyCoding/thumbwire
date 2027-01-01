package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The line at the top of the phone that says what Claude is doing ("Opening Sam's chat to get the
 * address"). Claude may send the words with any call, in {@link #ARG}; without them Thumbwire writes
 * a plain line itself ("Opening Maps"). This class picks the words and when the line goes;
 * a11y.NowStrip draws it. Plain Java apart from org.json, so its test runs on a computer.
 *
 * What never gets into it: codes, card and account numbers and anything else Thumbwire hides, long
 * numbers of any kind, the PIN given to unlock, and typed text that looks like a password. On a
 * locked phone it's only ever Thumbwire's own plain line, which names no app, person or place.
 *
 * Between two calls the line stays for as long as the person is on the screen Claude left them on,
 * and says what is going on: Claude is thinking, a video or a call has the sound so Claude's voice
 * is muted, the voice chat ended, or, once Claude has gone quiet, who opened this screen. It goes
 * when Claude's app is back in front, the person goes somewhere else, or the screen goes off.
 */
public final class NowLine {
    /** The argument every tool takes on top of its own. */
    public static final String ARG = "doing";
    /** Longer lines are cut at a word (the strip also cuts to the screen's width). */
    static final int MAX = 90;
    /** How long the line outlives the last call on a locked phone, where nothing is said between steps. */
    static final long LINGER_MS = 10_000;
    /** The last step's own words stay this long before the line says Claude is thinking. */
    static final long STEP_MS = 3_000;
    /** No call for this long: Claude is most likely done, so the line no longer says it's thinking. */
    static final long THINK_MS = 45_000;
    /** An app that Claude opens may pass the screen on to another one this long after the call. */
    static final long SETTLE_MS = 4_000;
    /** The voice chat's signs have to be gone this long before the line says it ended. */
    static final long ENDED_MS = 6_000;
    /** How often to look between calls. */
    static final long TICK_MS = 1_000;
    /** After going back to Claude there's nothing left to watch. */
    static final long BACK_IN_CLAUDE_MS = 2_000;

    /** Where the line is shown. */
    public interface Strip {
        /** Shows this line with a button at its end that only the person can press. */
        default void show(String text, String button, Runnable tapped) { show(text); }

        /** Shows this line; null keeps the one that's there. Either way it stays until hideAfter. */
        void show(String text);

        boolean showing();

        /** Takes the line away after this long, unless something is shown before that. */
        void hideAfter(long ms);

        /** Whether the wire runs (Claude is at work) or stands still (it's waiting, or done). */
        default void working(boolean on) {}
    }

    /** How long the line says what Unmute did. */
    static final long SAID_MS = 4000;

    /** What has the phone's sound, when it isn't Claude. */
    static final class Sound {
        enum Kind { CALL, VIDEO, MUSIC, OTHER }
        final Kind kind;
        /** The app's name, or null when it mustn't be named. */
        final String app;
        /** The package Unmute can pause, or null when nothing can (a call). Never shown. */
        final String pkg;

        Sound(Kind kind, String app) { this(kind, app, null); }

        Sound(Kind kind, String app, String pkg) {
            this.kind = kind;
            this.app = app;
            this.pkg = kind == Kind.CALL ? null : pkg;
        }
    }

    /** The phone as it is now. Every answer may be null or false when Thumbwire can't tell. */
    interface World {
        boolean locked();

        /** The package in front, or null. */
        String front();

        boolean isHome(String pkg);

        /** One of the assistant's own apps. */
        boolean isAssistant(String pkg);

        /** What the assistant is called: "Claude" or "ChatGPT". */
        String assistant();

        /** A voice chat with the assistant is going on. */
        boolean voice();

        /** A call, video or music that is playing in another app. */
        Sound sound();

        /** Pauses that app's player and says whether it stopped. May take a few seconds. */
        default boolean pause(String pkg) { return false; }
    }

    private final Strip strip;
    private final Predicate<String> secret;
    private int running;
    /** The line on the screen is Claude's own words. */
    private boolean claudes;

    // Between calls (see tick). A job is a run of calls; it's over when the line goes.
    private boolean job, opened, voice;
    private long endedAt, voiceGoneAt;
    /** The person tapped Unmute: what that came to, said until then. */
    private boolean pausing;
    private String pauseSaid;
    private long pauseSaidUntil;
    /** Where pausing runs: it waits for the player, and the tap comes on the main thread. */
    java.util.function.Consumer<Runnable> aside = r -> new Thread(r, "unmute").start();
    /** The app in front when the job began, and the one Claude left the person on. */
    private String began, left;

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
        if (!job) {
            job = true;
            opened = voice = false;
            began = pauseSaid = null;
        }
        left = null;
        opened |= opens(tool, args);
        strip.working(true);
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

    /** That call is over. */
    public synchronized void end(boolean backInClaude) { end(backInClaude, false, System.currentTimeMillis()); }

    synchronized void end(boolean backInClaude, boolean locked, long at) {
        if (running > 0) running--;
        endedAt = at;
        voiceGoneAt = 0;
        if (running > 0) return;
        if (backInClaude || locked) over(backInClaude ? BACK_IN_CLAUDE_MS : LINGER_MS);
    }

    /** Whether there is anything to look after between calls. */
    synchronized boolean busy() { return job; }

    private void over(long hideMs) {
        job = false;
        strip.hideAfter(hideMs);
    }

    /** Looks at the phone between calls and keeps the line true. Called about every {@link #TICK_MS} while {@link #busy}. */
    void tick(World w, long at) {
        synchronized (this) {
            if (!job) return;
            if (!strip.showing()) { // the screen went off, or nothing can draw it
                job = false;
                return;
            }
        }
        boolean locked = w.locked();
        String front = locked ? null : w.front();
        boolean talking = w.voice();
        Sound sound = locked ? null : w.sound();
        synchronized (this) {
            if (!job) return;
            if (began == null) began = front;
            voice |= talking;
            if (running > 0 || !strip.showing()) return;
            if (locked) {
                over(LINGER_MS);
                return;
            }
            long quiet = at - endedAt;
            if (front != null) {
                if (w.isAssistant(front)) {
                    over(BACK_IN_CLAUDE_MS);
                    return;
                }
                if (left == null || quiet < SETTLE_MS) left = front;
                else if (!front.equals(left)) { // the person went somewhere else
                    over(0);
                    return;
                }
            }
            if (talking) voiceGoneAt = 0;
            else if (voiceGoneAt == 0) voiceGoneAt = at;
            boolean claudesScreen = left != null && !w.isHome(left) && (opened || !left.equals(began));
            if (pausing) return;
            if (pauseSaid != null && at < pauseSaidUntil) say(pauseSaid, false);
            else if (voice && sound != null) {
                claudes = false;
                strip.working(false);
                if (sound.pkg == null) strip.show(muted(sound));
                else strip.show(muted(sound), UNMUTE, () -> unmute(w, sound));
            }
            else if (voice && !talking && at - voiceGoneAt >= ENDED_MS) say("The voice chat ended. Open " + w.assistant() + " to go on", false);
            else if (quiet < STEP_MS) return;
            else if (quiet < THINK_MS) say("Thinking about the next step", true);
            else if (claudesScreen) say("Opened by " + w.assistant(), false);
            else over(0);
        }
    }

    private void say(String line, boolean working) {
        claudes = false;
        strip.working(working);
        strip.show(line);
    }

    static final String UNMUTE = "Unmute";

    /**
     * The person tapped Unmute. Android gives the microphone and the sound to one app at a time, so
     * what has them is paused, and the assistant's voice chat can have them back. Never for a call.
     */
    void unmute(World w, Sound s) {
        synchronized (this) {
            if (pausing || s.pkg == null) return;
            pausing = true;
            if (running == 0 && strip.showing()) say("Pausing it so " + w.assistant() + " can hear you", true);
        }
        aside.accept(() -> {
            boolean done = false;
            try {
                done = w.pause(s.pkg);
            } finally {
                synchronized (this) {
                    pausing = false;
                    pauseSaid = done ? paused(s) : "Couldn't pause it. Use its own pause button";
                    pauseSaidUntil = System.currentTimeMillis() + SAID_MS;
                    if (running == 0 && job && strip.showing()) say(pauseSaid, false);
                }
            }
        });
    }

    private static String paused(Sound s) {
        return s.kind == Sound.Kind.VIDEO ? "Your video is paused" : s.app != null ? s.app + " is paused" : "The sound is paused";
    }

    /** Why Claude's voice went quiet, for the person who is watching or on the phone. */
    static String muted(Sound s) {
        switch (s.kind) {
            case CALL: return "Muted for your call";
            case VIDEO: return "Muted so you can watch your video";
            case MUSIC: return s.app == null ? "Muted so you can listen" : "Muted so you can listen to " + s.app;
            default: return s.app == null ? "Muted so you can listen" : "Muted so you can hear " + s.app;
        }
    }

    /** Whether this call brings up a screen of its own. */
    private static boolean opens(String tool, JSONObject a) {
        return tool.equals("open_app") || tool.equals("open_intent") || tool.equals("notifications") && a.optString("action").equals("open");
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
                    case "close_floating": case "close_pip": case "close_floating_window": return "Closing the floating window";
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
