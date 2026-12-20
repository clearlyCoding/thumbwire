package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.util.Locale;
import java.util.Map;

import dev.phonebridge.app.adb.AdbConnection;

/** The device_setting tool (ported from the Python bridge). */
final class Settings2 {
    static boolean onoff(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (s.matches("on|true|1|yes|enable|enabled")) return true;
        if (s.matches("off|false|0|no|disable|disabled")) return false;
        throw new IllegalArgumentException("expected on/off, got " + v);
    }

    static JSONObject run(Tools t, JSONObject a) throws Exception {
        Device dev = t.dev;
        String s = a.getString("setting");
        Object value = a.isNull("value") ? null : a.get("value");
        boolean risky = Tools.bool(a, "allow_risky", false);
        switch (s) {
            case "volume_call": case "volume_ring": case "volume_media": case "volume_alarm": case "volume_notification": {
                int stream = s.equals("volume_call") ? 0 : s.equals("volume_ring") ? 2 : s.equals("volume_media") ? 3 : s.equals("volume_alarm") ? 4 : 5;
                String name = s.substring(7).equals("call") ? "call" : s.substring(7);
                if (value != null) {
                    String v = String.valueOf(value).toLowerCase(Locale.ROOT);
                    if (v.matches("up|down|raise|lower"))
                        dev.sh("cmd media_session volume --stream " + stream + " --adj " + (v.equals("up") || v.equals("raise") ? "raise" : "lower"), 15000);
                    else dev.sh("cmd media_session volume --stream " + stream + " --set " + Integer.parseInt(v), 15000);
                }
                Map<String, int[]> vols = Parse.volumes(dev.out("dumpsys audio | grep -E -A7 '^- STREAM_'"));
                int[] cur = vols.get(name);
                return Tools.ok(s + ": " + (cur == null ? "?" : cur[0] + " of " + cur[1]));
            }
            case "ringer": {
                if (value == null) return Tools.ok("ringer: " + Parse.ringer(dev.out("dumpsys audio | grep -E 'mode \\(external\\)'")));
                String mode = String.valueOf(value).toUpperCase(Locale.ROOT);
                if (!mode.matches("NORMAL|VIBRATE|SILENT")) return Tools.fail("ringer must be normal, vibrate or silent");
                AdbConnection.ShellResult r = dev.sh("cmd audio set-ringer-mode " + mode, 15000);
                if (r.code != 0 || r.text().contains("Unknown") || r.text().contains("No shell command")) {
                    if (mode.equals("SILENT")) {
                        dev.sh("cmd notification set_dnd priority", 10000);
                        return Tools.ok("This Android version can't set silent mode from adb; turned on Do Not Disturb (priority only) instead. Tell the user.");
                    }
                    return Tools.fail("This Android version can't set the ringer from adb. Open the sound settings (open_intent action=android.settings.SOUND_SETTINGS) or use the volume keys.");
                }
                return Tools.ok("ringer set to " + mode.toLowerCase(Locale.ROOT));
            }
            case "do_not_disturb": {
                if (value == null) {
                    String z = dev.out("settings get global zen_mode").trim();
                    return Tools.ok("do_not_disturb: " + (z.matches("[0-3]") ? Parse.ZEN[Integer.parseInt(z)] : z));
                }
                String v = String.valueOf(value).toLowerCase(Locale.ROOT);
                String arg = v.matches("off|false") ? "off" : v.matches("priority|on|true") ? "priority" : v.equals("alarms") ? "alarms"
                        : v.matches("total|silence|none") ? "none" : null;
                if (arg == null) return Tools.fail("do_not_disturb must be off, priority, alarms or total");
                return Tools.ok("Do Not Disturb -> " + v + ". " + dev.sh("cmd notification set_dnd " + arg, 10000).text().trim());
            }
            case "brightness": {
                if (value == null) {
                    String lv = dev.out("settings get system screen_brightness").trim();
                    return Tools.ok("brightness: " + lv + "/255" + (lv.matches("\\d+") ? " (" + Math.round(Integer.parseInt(lv) / 2.55) + "%)" : ""));
                }
                int pct = Math.max(0, Math.min(100, Integer.parseInt(String.valueOf(value).replace("%", "").trim())));
                dev.sh("settings put system screen_brightness_mode 0; settings put system screen_brightness " + Math.round(pct * 2.55), 10000);
                return Tools.ok("brightness set to " + pct + "% (auto-brightness off)");
            }
            case "auto_brightness": case "auto_rotate": {
                String key = s.equals("auto_brightness") ? "screen_brightness_mode" : "accelerometer_rotation";
                if (value == null) return Tools.ok(s + ": " + ("1".equals(dev.out("settings get system " + key).trim()) ? "on" : "off"));
                dev.sh("settings put system " + key + " " + (onoff(value) ? 1 : 0), 10000);
                return Tools.ok(s + " " + (onoff(value) ? "on" : "off"));
            }
            case "wifi": {
                if (value == null) return Tools.ok(Parse.wifi(dev.out("cmd wifi status 2>/dev/null | head -4")).toString());
                boolean on = onoff(value);
                if (!on && !risky) return Tools.fail(Safety.refusal("cuts_access", "turns Wi-Fi off"));
                return Tools.ok("Wi-Fi " + (on ? "on" : "off") + ". " + dev.sh("cmd wifi set-wifi-enabled " + (on ? "enabled" : "disabled") + " 2>&1 || svc wifi " + (on ? "enable" : "disable"), 15000).text().trim());
            }
            case "airplane_mode": {
                if (value == null) return Tools.ok("airplane_mode: " + ("1".equals(dev.out("settings get global airplane_mode_on").trim()) ? "on" : "off"));
                boolean on = onoff(value);
                if (on && !risky) return Tools.fail(Safety.refusal("cuts_access", "turns airplane mode on (Wi-Fi goes off with it)"));
                return Tools.ok("airplane mode " + (on ? "on" : "off") + ". " + dev.sh("cmd connectivity airplane-mode " + (on ? "enable" : "disable"), 15000).text().trim());
            }
            case "bluetooth": {
                if (value == null) return Tools.ok("bluetooth: " + ("1".equals(dev.out("settings get global bluetooth_on").trim()) ? "on" : "off"));
                boolean on = onoff(value);
                return Tools.ok("Bluetooth " + (on ? "on" : "off") + ". " + dev.sh("cmd bluetooth_manager " + (on ? "enable" : "disable") + " 2>&1 || svc bluetooth " + (on ? "enable" : "disable"), 15000).text().trim());
            }
            case "mobile_data": {
                if (value == null) return Tools.ok("mobile_data: " + ("1".equals(dev.out("settings get global mobile_data").trim()) ? "on" : "off"));
                boolean on = onoff(value);
                return Tools.ok("mobile data " + (on ? "on" : "off") + ". " + dev.sh("svc data " + (on ? "enable" : "disable"), 15000).text().trim());
            }
            case "location": {
                if (value == null) return Tools.ok("location: " + dev.out("cmd location is-location-enabled 2>/dev/null || settings get secure location_mode").trim());
                boolean on = onoff(value);
                return Tools.ok("location " + (on ? "on" : "off") + ". " + dev.sh("cmd location set-location-enabled " + on + " 2>&1 || settings put secure location_mode " + (on ? 3 : 0), 15000).text().trim());
            }
            case "dark_mode": {
                if (value == null) return Tools.ok(dev.sh("cmd uimode night", 10000).text().trim());
                String v = String.valueOf(value).toLowerCase(Locale.ROOT);
                String arg = v.equals("auto") ? "auto" : (onoff(v) ? "yes" : "no");
                String o = dev.sh("cmd uimode night " + arg, 10000).text().trim();
                return Tools.ok(o.isEmpty() ? "dark mode " + arg : o);
            }
            case "rotation": {
                if (value == null) return Tools.ok("rotation: " + dev.out("settings get system user_rotation").trim() + " (x90°)");
                int deg = Integer.parseInt(String.valueOf(value));
                if (deg != 0 && deg != 90 && deg != 180 && deg != 270) return Tools.fail("rotation must be 0, 90, 180 or 270");
                dev.sh("settings put system accelerometer_rotation 0; settings put system user_rotation " + deg / 90, 10000);
                return Tools.ok("rotation locked at " + deg + "°");
            }
            case "screen_timeout": {
                if (value == null) {
                    String ms = dev.out("settings get system screen_off_timeout").trim();
                    return Tools.ok("screen_timeout: " + (ms.matches("\\d+") ? Long.parseLong(ms) / 1000 + " s" : ms));
                }
                dev.sh("settings put system screen_off_timeout " + (long) (Double.parseDouble(String.valueOf(value)) * 1000), 10000);
                return Tools.ok("screen timeout set to " + value + " s");
            }
            case "battery_saver": {
                if (value == null) return Tools.ok("battery_saver: " + ("1".equals(dev.out("settings get global low_power").trim()) ? "on" : "off"));
                boolean on = onoff(value);
                return Tools.ok("battery saver " + (on ? "on" : "off") + ". " + dev.sh("cmd power set-mode " + (on ? 1 : 0) + " 2>&1 || settings put global low_power " + (on ? 1 : 0), 15000).text().trim());
            }
            case "nfc": {
                if (value == null) return Tools.ok(dev.sh("dumpsys nfc 2>/dev/null | grep -m1 -i 'mState='", 10000).text().trim());
                boolean on = onoff(value);
                return Tools.ok("NFC " + (on ? "on" : "off") + ". " + dev.sh("svc nfc " + (on ? "enable" : "disable"), 10000).text().trim());
            }
            case "stay_awake_charging": {
                if (value == null) return Tools.ok("stay_awake_charging: " + dev.out("settings get global stay_on_while_plugged_in").trim());
                dev.sh("svc power stayon " + onoff(value), 10000);
                return Tools.ok("stay awake while charging " + (onoff(value) ? "on" : "off"));
            }
            case "animations": {
                String[] keys = {"window_animation_scale", "transition_animation_scale", "animator_duration_scale"};
                if (value == null) return Tools.ok(dev.out("settings get global window_animation_scale").trim());
                int v = onoff(value) ? 1 : 0;
                StringBuilder c = new StringBuilder();
                for (String k : keys) c.append("settings put global ").append(k).append(' ').append(v).append("; ");
                dev.sh(c.toString(), 10000);
                return Tools.ok("animations " + (v == 1 ? "on" : "off"));
            }
            case "font_scale": {
                if (value == null) return Tools.ok("font_scale: " + dev.out("settings get system font_scale").trim());
                double f = Double.parseDouble(String.valueOf(value));
                if (f < 0.5 || f > 2.0) return Tools.fail("font_scale must be between 0.5 and 2.0");
                dev.sh("settings put system font_scale " + f, 10000);
                return Tools.ok("font scale " + f);
            }
            case "keyboard": {
                if (value == null) return Tools.ok("current: " + dev.out("settings get secure default_input_method").trim() + "\ninstalled:\n" + dev.out("ime list -s").trim());
                return Tools.ok(dev.sh("ime enable " + Sh.q(value) + " >/dev/null 2>&1; ime set " + Sh.q(value), 10000).text().trim());
            }
            case "flashlight": {
                Boolean on = value == null ? null : onoff(value);
                if (dev.useCompanion()) {
                    JSONObject r = dev.companion.req("POST", "/torch", on == null ? new JSONObject() : new JSONObject().put("on", on), 8000);
                    if (r.optBoolean("ok")) return Tools.ok("flashlight " + (r.optBoolean("on") ? "on" : "off"));
                }
                return Tools.fail("The flashlight needs the companion app; or open quick settings (press_key key=quick_settings) and tap the Flashlight tile.");
            }
            default:
                return Tools.fail("unknown setting " + s);
        }
    }
}
