package dev.phonebridge.app.bridge;

import android.Manifest;
import android.content.Context;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The call and timer tools: answering or ending a ringing call, emergency calls, timers and
 * alarms. All of them work while the phone is locked (see LockedMode), so a user can say "Hey
 * Thumbwire, pick up" or "set a ten minute timer" without unlocking.
 */
final class CallsAndTimers {
    private CallsAndTimers() {}

    // ------------------------------------------------------------------ call

    static JSONObject call(Tools t, JSONObject a) throws Exception {
        String action = a.optString("action", "").trim().toLowerCase(Locale.ROOT);
        switch (action) {
            case "answer":
            case "end":
                return answerOrEnd(t, action.equals("answer"));
            case "emergency":
                return emergency(t, a.optString("number", "").trim());
            default:
                return Tools.fail("action must be answer, end or emergency.");
        }
    }

    /**
     * Answers or ends the call through Android's call service when Thumbwire has the "answer phone
     * calls" permission, otherwise presses the Answer or Decline/Hang up button on the call's
     * notification (Thumbwire's notification access).
     */
    @SuppressWarnings({"deprecation", "MissingPermission"})
    static JSONObject answerOrEnd(Tools t, boolean answer) throws Exception {
        Context ctx = t.ctx;
        Map<String, Object> callNote = callNotification(t);
        if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
            if (tm != null) {
                if (answer) {
                    if (callNote == null && !ringing(ctx)) return Tools.fail("No call is ringing.");
                    tm.acceptRingingCall();
                    return Tools.ok("Answered the call.");
                }
                boolean ended = tm.endCall();
                return ended ? Tools.ok("Ended the call.") : Tools.fail("There's no call to end.");
            }
        }
        if (callNote == null)
            return Tools.fail(answer ? "No ringing call found. (If one is ringing, Thumbwire needs the Phone permission "
                    + "\"answer phone calls\" or its notification access to pick it up.)" : "No call found to end.");
        @SuppressWarnings("unchecked")
        List<String> buttons = (List<String>) callNote.get("actions");
        int idx = pickButton(buttons, answer);
        if (idx < 0) return Tools.fail("The call's notification has no " + (answer ? "Answer" : "Decline or Hang up") + " button "
                + "(buttons: " + buttons + "). Ask the user to do it on the phone.");
        if (!t.dev.companion.notificationsAvailable()) return Tools.fail("Answering or ending calls needs Thumbwire's notification access, "
                + "or the Phone permission \"answer phone calls\". " + Device.NOTIF_OFF);
        JSONObject r = t.dev.companion.notif("POST", "/notification", new JSONObject().put("key", callNote.get("key"))
                .put("action", "press").put("index", idx), 15000);
        if (!r.optBoolean("ok")) return Tools.fail("Couldn't press \"" + buttons.get(idx) + "\": " + r.optString("error"));
        return Tools.ok("Pressed \"" + buttons.get(idx) + "\" on the call.");
    }

    /** The newest notification in Android's "call" category (a ringing or ongoing call). */
    static Map<String, Object> callNotification(Tools t) throws java.io.IOException {
        t.notifs.poll();
        Map<String, Object> best = null;
        for (Map<String, Object> n : t.notifs.current.values())
            if ("call".equals(n.get("category")) && (best == null || Tools.t(n) > Tools.t(best))) best = n;
        return best;
    }

    private static boolean ringing(Context ctx) {
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            //noinspection deprecation
            return tm != null && tm.getCallState() == TelephonyManager.CALL_STATE_RINGING;
        } catch (SecurityException e) {
            return true; // can't tell without READ_PHONE_STATE: let acceptRingingCall try
        }
    }

    static final List<String> ANSWER_WORDS = Arrays.asList("answer", "accept", "pick up");
    static final List<String> END_WORDS = Arrays.asList("hang up", "end call", "end", "decline", "reject");

    /** Which button on a call notification answers (or ends) it, or -1. */
    static int pickButton(List<String> buttons, boolean answer) {
        if (buttons == null) return -1;
        for (String w : answer ? ANSWER_WORDS : END_WORDS)
            for (int i = 0; i < buttons.size(); i++) {
                String b = buttons.get(i) == null ? "" : buttons.get(i).trim().toLowerCase(Locale.ROOT);
                if (b.equals(w) || b.startsWith(w + " ")) return i;
            }
        return -1;
    }

    /**
     * Opens the phone's emergency dialer with the number filled in. Thumbwire never places the
     * call itself: the user presses call, so a misheard wake word can't dial emergency services.
     */
    static JSONObject emergency(Tools t, String number) throws Exception {
        String country = "";
        try {
            TelephonyManager tm = (TelephonyManager) t.ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) country = tm.getNetworkCountryIso();
            if ((country == null || country.isEmpty()) && tm != null) country = tm.getSimCountryIso();
        } catch (RuntimeException ignored) {
        }
        if (number.isEmpty()) number = emergencyNumber(country);
        if (!isEmergencyNumber(t.ctx, number))
            return Tools.fail(number + " isn't an emergency number. This tool only opens the emergency dialer (for example 911, 112, 999).");
        JSONObject spec = new JSONObject().put("action", "com.android.phone.EmergencyDialer.DIAL").put("data", "tel:" + number);
        try {
            t.dev.startActivity(spec, "the emergency dialer");
        } catch (java.io.IOException e) {
            t.dev.startActivity(new JSONObject().put("action", "android.intent.action.DIAL").put("data", "tel:" + number), "the dialer");
        }
        return Tools.ok("Opened the emergency dialer with " + number + " filled in. The call starts when the user presses the call button; "
                + "Thumbwire doesn't place emergency calls itself. Tell the user to press call now.");
    }

    /** The usual emergency number for a country (ISO code, lower or upper case); 112 where unknown. */
    static String emergencyNumber(String country) {
        switch (country == null ? "" : country.toLowerCase(Locale.ROOT)) {
            case "us": case "ca": case "mx": case "pr": case "gu": case "vi": case "as": case "mp": case "ph": return "911";
            case "gb": case "ie": case "hk": case "my": case "sg": case "mo": return "999";
            case "au": return "000";
            case "nz": return "111";
            case "jp": case "kr": case "tw": return "119";
            case "cn": return "110";
            case "in": case "sa": case "ae": return "112";
            default: return "112";
        }
    }

    static final Set<String> KNOWN = new HashSet<>(Arrays.asList("911", "112", "999", "000", "111", "110", "119", "100", "101",
            "102", "108", "997", "998", "08", "118", "122", "123", "190", "193", "15", "17", "18"));

    @SuppressWarnings("deprecation")
    static boolean isEmergencyNumber(Context ctx, String number) {
        if (!number.matches("[0-9]{2,3}")) return false;
        if (KNOWN.contains(number)) return true;
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            return tm != null && tm.isEmergencyNumber(number);
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ timer

    static JSONObject timer(Tools t, JSONObject a) throws Exception {
        String action = a.optString("action", "").trim().toLowerCase(Locale.ROOT);
        String label = a.optString("label", "").trim();
        JSONObject extras = new JSONObject().put("android.intent.extra.alarm.SKIP_UI", true);
        if (!label.isEmpty()) extras.put("android.intent.extra.alarm.MESSAGE", label);
        String what;
        switch (action) {
            case "set_timer": {
                if (a.isNull("seconds")) return Tools.fail("Give seconds for the timer.");
                int s = a.getInt("seconds");
                if (s < 1 || s > 86400) return Tools.fail("seconds must be from 1 to 86400 (24 hours).");
                extras.put("android.intent.extra.alarm.LENGTH", s);
                what = "a " + duration(s) + " timer";
                return start(t, "android.intent.action.SET_TIMER", extras, what, label);
            }
            case "set_alarm": {
                if (a.isNull("hour") || a.isNull("minute")) return Tools.fail("Give hour (0-23) and minute (0-59) for the alarm.");
                int h = a.getInt("hour"), m = a.getInt("minute");
                if (h < 0 || h > 23 || m < 0 || m > 59) return Tools.fail("hour must be 0-23 and minute 0-59.");
                extras.put("android.intent.extra.alarm.HOUR", h).put("android.intent.extra.alarm.MINUTES", m);
                what = String.format(Locale.US, "an alarm for %02d:%02d", h, m);
                return start(t, "android.intent.action.SET_ALARM", extras, what, label);
            }
            default:
                return Tools.fail("action must be set_timer or set_alarm.");
        }
    }

    private static JSONObject start(Tools t, String action, JSONObject extras, String what, String label) throws Exception {
        try {
            t.dev.startActivity(new JSONObject().put("action", action).put("extras", extras), "the clock app");
        } catch (java.io.IOException e) {
            return Tools.fail("Couldn't set " + what + ": " + e.getMessage());
        }
        return Tools.ok("Asked the clock app to set " + what + (label.isEmpty() ? "" : " (\"" + label + "\")")
                + ". If the user wants to be sure, they can see it in the Clock app.");
    }

    /** 90 -> "1 minute 30 second", for the reply. */
    static String duration(int s) {
        int h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        StringBuilder b = new StringBuilder();
        if (h > 0) b.append(h).append(h == 1 ? " hour" : " hours");
        if (m > 0) b.append(b.length() > 0 ? " " : "").append(m).append(m == 1 ? " minute" : " minutes");
        if (sec > 0) b.append(b.length() > 0 ? " " : "").append(sec).append(sec == 1 ? " second" : " seconds");
        return b.toString();
    }
}
