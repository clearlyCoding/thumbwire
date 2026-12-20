package dev.phonebridge.app.bridge;

import java.util.regex.Pattern;

/** Shell commands that cut Claude off from the phone, or destroy data, need allow_risky=true. */
public final class Safety {
    static final Object[][] CUTS = {
            {"\\bsvc\\s+wifi\\s+disable\\b", "turns Wi-Fi off"},
            {"\\bcmd\\s+wifi\\s+set-wifi-enabled\\s+disabled\\b", "turns Wi-Fi off"},
            {"\\bairplane[-_]mode\\s+enable\\b|airplane_mode_on\\s+1\\b", "turns airplane mode on (drops Wi-Fi)"},
            {"\\badb_wifi_enabled\\s+0\\b", "turns Wireless debugging off"},
            {"\\badb_enabled\\s+0\\b", "turns USB/ADB debugging off"},
            {"\\bdevelopment_settings_enabled\\s+0\\b", "turns Developer options off"},
            {"(?:^|[;&|(]\\s*)(?:reboot|shutdown)(?:\\s|$|;|&|\\|)|\\bsvc\\s+power\\s+(?:reboot|shutdown)\\b|\\bsetprop\\s+sys\\.powerctl\\b",
                    "restarts or shuts down the phone"},
            {"\\b(am\\s+force-stop|am\\s+kill|pm\\s+(clear|disable(-user)?|uninstall|suspend|hide))\\s+(--user\\s+\\d+\\s+)?dev\\.phonebridge",
                    "stops or removes Thumbwire itself"},
            {"\\bservice\\.adb\\.tcp\\.port\\b|\\badb\\s+usb\\b", "restarts adbd and drops the connection"},
            {"\\bkill(all)?\\b.*\\badbd\\b|\\bstop\\s+adbd\\b", "kills adbd"},
    };
    static final Object[][] DESTRUCTIVE = {
            {"\\brm\\s+(-[a-zA-Z]*[rRf][a-zA-Z]*\\s+)", "deletes files recursively/forcibly"},
            {"\\bpm\\s+(uninstall|clear|reset-permissions|revoke|disable(-user)?|suspend|hide)\\b", "uninstalls an app, wipes its data, or removes permissions"},
            {"\\bcmd\\s+package\\s+(uninstall|clear|suspend|hide)\\b", "uninstalls/wipes an app"},
            {"\\b(locksettings|cmd\\s+lock_settings)\\s+(set|clear|set-pin|set-password|set-pattern|set-disabled)", "changes the lock screen credential"},
            {"MASTER_CLEAR|FACTORY_RESET|\\bwipe\\b", "factory-resets the phone"},
            {"\\b(dd|mkfs\\w*|sm\\s+(format|partition))\\b", "formats or overwrites storage"},
            {"\\bcontent\\s+(delete|update)\\b", "deletes or edits contacts, messages or other provider data"},
            {"\\bsettings\\s+delete\\b", "deletes a system setting"},
            {"\\bcmd\\s+account\\b", "changes accounts"},
    };

    /** {level, reason}: level is "cuts_access", "destructive" or "ok". */
    public static String[] classify(String command) {
        String c = command.trim().replaceAll("\\s+", " ");
        for (Object[] r : CUTS) if (Pattern.compile((String) r[0]).matcher(c).find()) return new String[]{"cuts_access", (String) r[1]};
        for (Object[] r : DESTRUCTIVE) if (Pattern.compile((String) r[0]).matcher(c).find()) return new String[]{"destructive", (String) r[1]};
        return new String[]{"ok", ""};
    }

    public static String refusal(String level, String why) {
        if (level.equals("cuts_access"))
            return "Blocked: this " + why + ". That would cut Claude off from the phone until the user fixes it by hand. Only do it if "
                    + "the user explicitly asked for exactly this after being told that consequence; then call again with allow_risky=true.";
        return "Blocked: this " + why + ", which cannot be undone. Confirm with the user first (say exactly what will be deleted or "
                + "changed), then call again with allow_risky=true.";
    }
}
