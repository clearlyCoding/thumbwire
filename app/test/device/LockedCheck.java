import org.json.JSONObject;

/**
 * Locked-phone mode on a test phone or emulator, over its MCP address (run by locked-e2e.sh, which
 * sets a test PIN and locks the screen first):
 *   java LockedCheck <mcp-url> <test-pin>
 *
 * While the phone is locked with a PIN: the harmless list works (status, media, volume keys,
 * timers, calls, notification app names), everything personal is refused with the locked-phone
 * message, and notifications say which apps have them but not what they say. Then unlock with the
 * test PIN and check that the screen can be read again. Changes on the phone: the volume goes up
 * one step and back down; nothing else (the timer and call requests use values that are refused).
 */
public class LockedCheck {
    public static void main(String[] a) throws Exception {
        if (a.length != 2) {
            System.err.println("usage: LockedCheck <mcp-url> <test-pin>");
            System.exit(2);
        }
        TierCheck.url = a[0];
        JSONObject init = TierCheck.rpc("initialize", new JSONObject().put("protocolVersion", "2025-06-18")
                .put("capabilities", new JSONObject()).put("clientInfo", new JSONObject().put("name", "locked-check").put("version", "1")));
        TierCheck.check("initialize answers", init.has("result"), init.toString());

        String st = TierCheck.text(TierCheck.call("phone_status", new JSONObject()));
        TierCheck.check("phone_status works and says locked", st.toLowerCase().contains("locked"), st);

        allowed("media status", "media", new JSONObject().put("action", "status"));
        allowed("press_key volume_up", "press_key", new JSONObject().put("key", "volume_up"));
        allowed("press_key volume_down", "press_key", new JSONObject().put("key", "volume_down"));
        allowed("device_setting volume_media (read)", "device_setting", new JSONObject().put("setting", "volume_media"));
        allowed("timer (bad seconds, refused by the tool, not the lock)", "timer", new JSONObject().put("action", "set_timer").put("seconds", 0));
        allowed("call answer (nothing ringing)", "call", new JSONObject().put("action", "answer"));
        allowed("call emergency with a non-emergency number (refused by the tool)", "call",
                new JSONObject().put("action", "emergency").put("number", "5551234"));

        String n = TierCheck.text(TierCheck.call("notifications", new JSONObject().put("action", "list")));
        // Its note "The phone is locked, so this lists only which apps..." is not a refusal.
        TierCheck.check("notifications list works while locked", !n.contains("locked-phone mode"), n);
        TierCheck.check("notifications list names apps only (no keys, senders or text)", !n.contains("key=")
                && (n.startsWith("Notifications from:") || n.startsWith("No notifications")), n);
        String h = TierCheck.text(TierCheck.call("notifications", new JSONObject().put("action", "history").put("since_minutes", 600)));
        TierCheck.check("notification history names apps only", !h.contains("key=") && !h.contains(" posted: "), h);

        refused("screen", new JSONObject());
        refused("open_app", new JSONObject().put("app", "Clock"));
        refused("list_apps", new JSONObject());
        refused("phone_data", new JSONObject().put("kind", "contacts").put("limit", 1));
        refused("press_key", new JSONObject().put("key", "home"));
        refused("notifications", new JSONObject().put("action", "open_shade"));
        refused("wait", new JSONObject().put("seconds", 0.2));
        refused("media", new JSONObject().put("action", "play_search").put("query", "zz tier check"));
        refused("device_setting", new JSONObject().put("setting", "wifi"));
        refused("clipboard", new JSONObject().put("action", "get"));

        String u = TierCheck.text(TierCheck.call("unlock", new JSONObject().put("pin", a[1])));
        TierCheck.check("unlock with the test PIN works while locked", !locked(u), u);
        Thread.sleep(1500);
        String sc = TierCheck.text(TierCheck.call("screen", new JSONObject()));
        TierCheck.check("after unlocking, the screen can be read again", !locked(sc), sc);

        System.out.println("== locked: " + TierCheck.pass + " passed, " + TierCheck.fail + " failed");
        for (String f : TierCheck.failures) System.out.println("FAILED " + f);
        System.out.println(TierCheck.fail == 0 ? "ALL PASS" : "SOME FAILED");
        System.exit(TierCheck.fail == 0 ? 0 : 1);
    }

    static boolean locked(String t) {
        return t.contains("locked-phone mode") || t.contains("The phone is locked");
    }

    static void allowed(String what, String tool, JSONObject args) throws Exception {
        String t = TierCheck.text(TierCheck.call(tool, args));
        TierCheck.check("works while locked: " + what, !locked(t) && !t.contains("needs Thumbwire Plus"), t);
    }

    static void refused(String tool, JSONObject args) throws Exception {
        JSONObject r = TierCheck.call(tool, args);
        String t = TierCheck.text(r);
        TierCheck.check("refused while locked: " + tool + " " + args, r.optBoolean("isError") && t.contains("locked-phone mode"), t);
    }
}
