package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Locked-phone mode (LockedMode): while the phone is securely locked, only the harmless list goes
 * through, every other tool and action is refused, and the call and timer tools behave.
 * Run: app/test/jvm/run.sh. Runs from app/.
 */
public class LockedModeTest {
    static int fails = 0, passes = 0;

    static void check(boolean ok, String what) {
        if (ok) passes++;
        else { fails++; System.out.println("FAIL " + what); }
    }

    static JSONObject args(String... kv) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
        return o;
    }

    static void allowed(String tool, JSONObject a) {
        check(LockedMode.refusal(tool, a) == null, tool + " " + a + " should work while locked");
    }

    static void refused(String tool, JSONObject a) {
        String r = LockedMode.refusal(tool, a);
        check(r != null && r.contains("The phone is locked") && r.contains("unlock"), tool + " " + a + " should be refused while locked, got " + r);
    }

    public static void main(String[] x) throws Exception {
        JSONObject d = new JSONObject(new String(Files.readAllBytes(new File("assets/tools.json").toPath()), StandardCharsets.UTF_8));
        JSONArray specs = d.getJSONArray("tools");

        // What the agreed scope allows (Dec 23): media, battery and time, timers and alarms, calls, notification app names.
        allowed("phone_status", new JSONObject());
        for (String act : new String[]{"status", "play", "pause", "toggle", "next", "previous", "stop", "PAUSE"})
            allowed("media", args("action", act));
        for (String act : new String[]{"list", "new", "history"}) allowed("notifications", args("action", act));
        allowed("notifications", new JSONObject()); // default action is list
        for (String k : new String[]{"play_pause", "next", "previous", "volume_up", "volume_down", "mute", "wake", "sleep", "lock"})
            allowed("press_key", args("key", k));
        for (String s : new String[]{"volume_media", "volume_ring", "volume_alarm", "volume_notification", "volume_call", "ringer",
                "do_not_disturb", "flashlight"})
            allowed("device_setting", args("setting", s, "value", "up"));
        allowed("timer", args("action", "set_timer", "seconds", "600"));
        allowed("timer", args("action", "set_alarm", "hour", "7", "minute", "0"));
        allowed("call", args("action", "answer"));
        allowed("call", args("action", "end"));
        allowed("call", args("action", "emergency"));
        allowed("unlock", args("pin", "1234")); // the way out; the PIN is the owner's

        // Everything personal waits for an unlock.
        refused("media", args("action", "play_search", "query", "Discover Weekly"));
        for (String act : new String[]{"open", "dismiss", "reply", "press", "snooze", "open_shade"})
            refused("notifications", args("action", act, "key", "k"));
        for (String k : new String[]{"home", "back", "recents", "notifications", "quick_settings", "screenshot", "power_menu", "enter", "paste"})
            refused("press_key", args("key", k));
        for (String s : new String[]{"wifi", "bluetooth", "airplane_mode", "location", "mobile_data", "brightness", "keyboard", "screen_timeout"})
            refused("device_setting", args("setting", s, "value", "on"));
        for (String t : new String[]{"screen", "tap", "type_text", "fill_masked", "reveal_masked", "scroll", "swipe", "open_app", "list_apps",
                "open_intent", "files", "phone_data", "clipboard", "wait", "some_new_tool"})
            refused(t, new JSONObject());
        refused("phone_data", args("kind", "contacts"));
        refused("device_setting", new JSONObject());
        refused("press_key", new JSONObject());

        // Every tool in tools.json has a deliberate answer: allowed whole, allowed for some actions, or refused.
        Set<String> partly = new HashSet<>(Arrays.asList("media", "notifications", "press_key", "device_setting"));
        for (String name : Tiers.names(specs)) {
            boolean whole = LockedMode.TOOLS.contains(name);
            check(!(whole && partly.contains(name)), name + " is both whole and partly allowed");
        }
        check(new HashSet<>(Tiers.names(specs)).containsAll(LockedMode.TOOLS), "every whole-allowed tool exists in tools.json");
        check(LockedMode.namesOnly("notifications"), "notifications are names only while locked");

        // The new tools are Plus (the relay's freeTools stays as decided) and documented.
        check(Tiers.TIER.get("call") == Tiers.Tier.PLUS && Tiers.TIER.get("timer") == Tiers.Tier.PLUS, "call and timer are Plus");
        check(d.getString("instructions").contains("Locked-phone mode"), "instructions explain locked-phone mode");
        check(!d.getString("instructions_lite").contains("timer"), "Lite instructions don't offer the Plus timer tool");

        // call: which notification button answers or ends a call.
        List<String> ringing = Arrays.asList("Decline", "Answer");
        check(CallsAndTimers.pickButton(ringing, true) == 1, "Answer button");
        check(CallsAndTimers.pickButton(ringing, false) == 0, "Decline button");
        check(CallsAndTimers.pickButton(Arrays.asList("Speaker", "Mute", "Hang up"), false) == 2, "Hang up button");
        check(CallsAndTimers.pickButton(Arrays.asList("Speaker", "Mute", "Hang up"), true) == -1, "no Answer on an ongoing call");
        check(CallsAndTimers.pickButton(Arrays.asList("Answer call", "Decline call"), true) == 0, "Answer call");
        check(CallsAndTimers.pickButton(Collections.emptyList(), true) == -1, "no buttons");
        check(CallsAndTimers.pickButton(null, true) == -1, "null buttons");
        check(CallsAndTimers.pickButton(Arrays.asList("Endless", "Reply"), false) == -1, "a word that only starts like End isn't End");

        // emergency numbers by country; only short emergency numbers are accepted.
        check(CallsAndTimers.emergencyNumber("US").equals("911") && CallsAndTimers.emergencyNumber("ca").equals("911"), "US/CA 911");
        check(CallsAndTimers.emergencyNumber("gb").equals("999") && CallsAndTimers.emergencyNumber("au").equals("000"), "GB 999, AU 000");
        check(CallsAndTimers.emergencyNumber("de").equals("112") && CallsAndTimers.emergencyNumber("").equals("112")
                && CallsAndTimers.emergencyNumber(null).equals("112"), "112 elsewhere");
        check(CallsAndTimers.isEmergencyNumber(null, "911") && CallsAndTimers.isEmergencyNumber(null, "112"), "911/112 accepted");
        check(!CallsAndTimers.isEmergencyNumber(null, "5551234") && !CallsAndTimers.isEmergencyNumber(null, "+1911")
                && !CallsAndTimers.isEmergencyNumber(null, "tel:911") && !CallsAndTimers.isEmergencyNumber(null, ""), "other numbers refused");

        check(CallsAndTimers.duration(600).equals("10 minutes"), "10 minutes");
        check(CallsAndTimers.duration(3661).equals("1 hour 1 minute 1 second"), "1 hour 1 minute 1 second");

        System.out.println(fails == 0 ? "ALL PASS (" + passes + " checks)" : fails + " FAILED, " + passes + " passed");
        if (fails > 0) System.exit(1);
    }
}
