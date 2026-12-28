package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Locked-phone mode: what Claude may do while the phone is securely locked (PIN, pattern or
 * password; a swipe-only lock doesn't count, since anyone can open it anyway).
 *
 * Whoever is talking to Claude may not be the phone's owner (anyone can say "Hey Thumbwire" to a
 * phone on a table), so while the lock is on Claude only does harmless things: media and volume,
 * battery and time, timers and alarms, answering or ending a ringing call, emergency calls, and
 * saying which apps have notifications without reading them. Everything personal (messages,
 * contacts, the screen, apps, files) waits until the phone is unlocked.
 *
 * Pure logic, so the JVM test LockedModeTest can pin it. Tools.run asks {@link #refusal} right
 * after the Lite check; notifications use {@link #namesOnly} to leave out what they say.
 * Fails closed like Tiers: a tool that isn't listed here is refused while the phone is locked.
 */
public final class LockedMode {
    private LockedMode() {}

    /** Tools allowed whole while locked. */
    static final Set<String> TOOLS = set("phone_status", "timer", "call", "unlock");

    /** Tools allowed only for some actions or values while locked: tool -> argument -> allowed values. */
    static final Set<String> MEDIA_ACTIONS = set("status", "play", "pause", "toggle", "next", "previous", "stop");
    static final Set<String> NOTIFICATION_ACTIONS = set("list", "new", "history");
    static final Set<String> KEYS = set("play_pause", "play", "pause", "stop", "next", "previous",
            "volume_up", "volume_down", "mute", "wake", "sleep", "lock");
    static final Set<String> SETTINGS = set("volume_media", "volume_ring", "volume_alarm", "volume_notification", "volume_call",
            "ringer", "do_not_disturb", "flashlight");

    /** What locked-phone mode allows, in words, for refusals and the tool descriptions. */
    public static final String ALLOWED = "media and volume, battery and time (phone_status), timers and alarms (timer), "
            + "answering or ending a ringing call and emergency calls (call), and which apps have notifications (names only)";

    /**
     * Null when the call is allowed while the phone is locked, otherwise the message to return.
     * unlock stays allowed: with a PIN only the owner knows, it is the way out of this mode.
     */
    public static String refusal(String tool, JSONObject a) {
        if (allowed(tool, a)) return null;
        return "The phone is locked, so Thumbwire is in locked-phone mode: while it's locked " + Assistant.now().title + " can only do " + ALLOWED
                + ". Ask the user to unlock the phone for this, then try again.";
    }

    static boolean allowed(String tool, JSONObject a) {
        if (a == null) a = new JSONObject();
        if (TOOLS.contains(tool)) return true;
        switch (tool) {
            case "media": return MEDIA_ACTIONS.contains(lower(a.optString("action", "status")));
            case "notifications": return NOTIFICATION_ACTIONS.contains(lower(a.optString("action", "list")));
            case "press_key": return KEYS.contains(lower(a.optString("key", "")));
            case "device_setting": return SETTINGS.contains(lower(a.optString("setting", "")));
            default: return false;
        }
    }

    /** While locked, notifications say which apps have them and how many, never what they say. */
    public static boolean namesOnly(String tool) {
        return tool.equals("notifications");
    }

    /** The note added to a names-only notification list. */
    public static final String NAMES_NOTE = "The phone is locked, so this lists only which apps have notifications. "
            + "To read them, ask the user to unlock the phone.";

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static Set<String> set(String... s) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(s)));
    }
}
