package dev.phonebridge.app.bridge;

import android.app.NotificationManager;
import android.app.UiModeManager;
import android.content.ContentResolver;
import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.nfc.NfcAdapter;
import android.os.PowerManager;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.phonebridge.app.a11y.InAppA11y;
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
        if (!dev.adbReady()) return standard(t, s, value, risky);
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
            case "flashlight":
                return flashlight(t, value);
            default:
                return Tools.fail("unknown setting " + s);
        }
    }

    static JSONObject flashlight(Tools t, Object value) throws Exception {
        Boolean on = value == null ? null : onoff(value);
        if (t.dev.useCompanion()) {
            JSONObject r = t.dev.companion.req("POST", "/torch", on == null ? new JSONObject() : new JSONObject().put("on", on), 8000);
            if (r.optBoolean("ok") && (on != null || !r.isNull("on"))) return Tools.ok("flashlight " + (r.optBoolean("on") ? "on" : "off"));
        }
        if (on != null) {
            CameraManager cm = (CameraManager) t.ctx.getSystemService(Context.CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics c = cm.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)) && facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cm.setTorchMode(id, on);
                    return Tools.ok("flashlight " + (on ? "on" : "off"));
                }
            }
            return Tools.fail("This phone has no flashlight Thumbwire can reach.");
        }
        return Tools.ok("flashlight: unknown (Thumbwire only knows once it has switched it; open quick settings to see)");
    }

    static final String[] RINGER = {"silent", "vibrate", "normal"};

    /** Changing a Settings.System value needs "Modify system settings" (a one-time grant). */
    static void requireWrite(Context ctx, String what) throws Tools.Bad {
        if (!Settings.System.canWrite(ctx))
            throw new Tools.Bad("Changing " + what + " needs Thumbwire's 'Modify system settings' permission. Ask the user to allow it: "
                    + "Settings › Apps › Thumbwire › Modify system settings (open_intent action=android.settings.action.MANAGE_WRITE_SETTINGS "
                    + "data=package:" + ctx.getPackageName() + " opens it). Or use Power mode.");
    }

    /** Radios and modes Android doesn't let apps switch: guidance for doing it on screen. */
    static JSONObject onScreen(Tools t, String name, boolean on, String tile, String panel) throws Exception {
        String how = "Without Power mode, Thumbwire can't switch " + name + " " + (on ? "on" : "off") + " directly (Android doesn't let apps "
                + "do that). Do it on screen: open quick settings (press_key key=quick_settings), read the screen, tap the " + tile
                + ", then read it back to confirm." + (panel == null ? "" : " Or open its panel: open_intent action=" + panel + ".");
        if (t.dev.powerMode()) how += " (Power mode could switch it directly once its adb link is back.)";
        return Tools.fail(how);
    }

    /** device_setting without adb (Standard mode, or Power mode while its link is down). */
    static JSONObject standard(Tools t, String s, Object value, boolean risky) throws Exception {
        Context ctx = t.ctx;
        ContentResolver cr = ctx.getContentResolver();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        switch (s) {
            case "volume_call": case "volume_ring": case "volume_media": case "volume_alarm": case "volume_notification": {
                int stream = s.equals("volume_call") ? 0 : s.equals("volume_ring") ? 2 : s.equals("volume_media") ? 3 : s.equals("volume_alarm") ? 4 : 5;
                if (value != null) {
                    String v = String.valueOf(value).toLowerCase(Locale.ROOT);
                    try {
                        if (v.matches("up|down|raise|lower"))
                            am.adjustStreamVolume(stream, v.equals("up") || v.equals("raise") ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                                    AudioManager.FLAG_SHOW_UI);
                        else am.setStreamVolume(stream, Math.max(0, Math.min(Integer.parseInt(v), am.getStreamMaxVolume(stream))), AudioManager.FLAG_SHOW_UI);
                    } catch (SecurityException e) {
                        return Tools.fail("Android blocked that volume change (Do Not Disturb may be on). Turn Do Not Disturb off first, or ask the user.");
                    }
                }
                return Tools.ok(s + ": " + am.getStreamVolume(stream) + " of " + am.getStreamMaxVolume(stream));
            }
            case "ringer": {
                if (value == null) return Tools.ok("ringer: " + RINGER[Math.max(0, Math.min(2, am.getRingerMode()))]);
                String mode = String.valueOf(value).toUpperCase(Locale.ROOT);
                if (!mode.matches("NORMAL|VIBRATE|SILENT")) return Tools.fail("ringer must be normal, vibrate or silent");
                try {
                    am.setRingerMode(mode.equals("NORMAL") ? AudioManager.RINGER_MODE_NORMAL : mode.equals("VIBRATE")
                            ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_SILENT);
                } catch (SecurityException e) {
                    if (mode.equals("SILENT") && InAppA11y.requestInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY))
                        return Tools.ok("Android doesn't let Thumbwire set silent mode directly; turned on Do Not Disturb (priority only) instead. Tell the user.");
                    return Tools.fail("Android blocked the ringer change: " + e.getMessage());
                }
                Device.sleep(300);
                return Tools.ok("ringer set to " + RINGER[Math.max(0, Math.min(2, am.getRingerMode()))]);
            }
            case "do_not_disturb": {
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (value == null) {
                    int f = nm.getCurrentInterruptionFilter();
                    return Tools.ok("do_not_disturb: " + (f >= 1 && f <= 4 ? Parse.ZEN[f - 1] : "unknown"));
                }
                String v = String.valueOf(value).toLowerCase(Locale.ROOT);
                int filter = v.matches("off|false") ? NotificationManager.INTERRUPTION_FILTER_ALL
                        : v.matches("priority|on|true") ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : v.equals("alarms") ? NotificationManager.INTERRUPTION_FILTER_ALARMS
                        : v.matches("total|silence|none") ? NotificationManager.INTERRUPTION_FILTER_NONE : -1;
                if (filter < 0) return Tools.fail("do_not_disturb must be off, priority, alarms or total");
                if (!InAppA11y.requestInterruptionFilter(filter)) {
                    if (!nm.isNotificationPolicyAccessGranted())
                        return Tools.fail("Changing Do Not Disturb needs Thumbwire's notification access. " + Device.NOTIF_OFF);
                    nm.setInterruptionFilter(filter);
                }
                Device.sleep(500);
                int f = nm.getCurrentInterruptionFilter();
                return Tools.ok("Do Not Disturb now: " + (f >= 1 && f <= 4 ? Parse.ZEN[f - 1] : "unknown") + ".");
            }
            case "brightness": {
                if (value == null) {
                    int lv = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1);
                    return Tools.ok("brightness: " + lv + "/255" + (lv >= 0 ? " (" + Math.round(lv / 2.55) + "%)" : ""));
                }
                requireWrite(ctx, "the brightness");
                int pct = Math.max(0, Math.min(100, Integer.parseInt(String.valueOf(value).replace("%", "").trim())));
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (int) Math.round(pct * 2.55));
                return Tools.ok("brightness set to " + pct + "% (auto-brightness off)");
            }
            case "auto_brightness": case "auto_rotate": {
                String key = s.equals("auto_brightness") ? Settings.System.SCREEN_BRIGHTNESS_MODE : Settings.System.ACCELEROMETER_ROTATION;
                if (value == null) return Tools.ok(s + ": " + (Settings.System.getInt(cr, key, 0) == 1 ? "on" : "off"));
                requireWrite(ctx, s.replace('_', ' '));
                Settings.System.putInt(cr, key, onoff(value) ? 1 : 0);
                return Tools.ok(s + " " + (onoff(value) ? "on" : "off"));
            }
            case "rotation": {
                if (value == null) return Tools.ok("rotation: " + Settings.System.getInt(cr, Settings.System.USER_ROTATION, 0) + " (x90°)");
                int deg = Integer.parseInt(String.valueOf(value));
                if (deg != 0 && deg != 90 && deg != 180 && deg != 270) return Tools.fail("rotation must be 0, 90, 180 or 270");
                requireWrite(ctx, "the rotation");
                Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0);
                Settings.System.putInt(cr, Settings.System.USER_ROTATION, deg / 90);
                return Tools.ok("rotation locked at " + deg + "°");
            }
            case "screen_timeout": {
                if (value == null) {
                    long ms = Settings.System.getLong(cr, Settings.System.SCREEN_OFF_TIMEOUT, -1);
                    return Tools.ok("screen_timeout: " + (ms >= 0 ? ms / 1000 + " s" : "unknown"));
                }
                requireWrite(ctx, "the screen timeout");
                Settings.System.putInt(cr, Settings.System.SCREEN_OFF_TIMEOUT, (int) (Double.parseDouble(String.valueOf(value)) * 1000));
                return Tools.ok("screen timeout set to " + value + " s");
            }
            case "font_scale": {
                if (value == null) return Tools.ok("font_scale: " + Settings.System.getFloat(cr, Settings.System.FONT_SCALE, 1f));
                double f = Double.parseDouble(String.valueOf(value));
                if (f < 0.5 || f > 2.0) return Tools.fail("font_scale must be between 0.5 and 2.0");
                requireWrite(ctx, "the font size");
                try {
                    Settings.System.putFloat(cr, Settings.System.FONT_SCALE, (float) f);
                } catch (IllegalArgumentException | SecurityException e) {
                    throw new Device.NeedsPower("Changing the font size");
                }
                return Tools.ok("font scale " + f);
            }
            case "flashlight":
                return flashlight(t, value);
            case "wifi": {
                if (value == null) {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    return Tools.ok("wifi: " + (wm != null && wm.isWifiEnabled() ? "on" : "off") + "; internet via " + t.internetVia());
                }
                boolean on = onoff(value);
                if (!on && !risky) return Tools.fail(Safety.refusal("cuts_access", "turns Wi-Fi off (without mobile data, the phone goes offline)"));
                return onScreen(t, "Wi-Fi", on, "Wi-Fi (or Internet) tile", "android.settings.panel.action.WIFI");
            }
            case "airplane_mode": {
                if (value == null) return Tools.ok("airplane_mode: " + (Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 ? "on" : "off"));
                boolean on = onoff(value);
                if (on && !risky) return Tools.fail(Safety.refusal("cuts_access", "turns airplane mode on (the phone goes offline)"));
                return onScreen(t, "airplane mode", on, "Airplane mode tile", null);
            }
            case "bluetooth": {
                if (value == null) return Tools.ok("bluetooth: " + (Settings.Global.getInt(cr, Settings.Global.BLUETOOTH_ON, 0) == 1 ? "on" : "off"));
                return onScreen(t, "Bluetooth", onoff(value), "Bluetooth tile", null);
            }
            case "mobile_data": {
                if (value == null) {
                    String st;
                    try {
                        st = ((TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE)).isDataEnabled() ? "on" : "off";
                    } catch (Exception e) {
                        st = "unknown";
                    }
                    return Tools.ok("mobile_data: " + st);
                }
                return onScreen(t, "mobile data", onoff(value), "Mobile data tile", "android.settings.panel.action.INTERNET_CONNECTIVITY");
            }
            case "location": {
                if (value == null) return Tools.ok("location: " + (((LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE)).isLocationEnabled() ? "on" : "off"));
                return onScreen(t, "location", onoff(value), "Location tile", null);
            }
            case "battery_saver": {
                if (value == null) return Tools.ok("battery_saver: " + (((PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).isPowerSaveMode() ? "on" : "off"));
                return onScreen(t, "battery saver", onoff(value), "Battery Saver (Samsung: Power saving) tile", null);
            }
            case "nfc": {
                NfcAdapter nfc = NfcAdapter.getDefaultAdapter(ctx);
                if (value == null) return Tools.ok("nfc: " + (nfc == null ? "this phone has no NFC" : nfc.isEnabled() ? "on" : "off"));
                if (nfc == null) return Tools.fail("This phone has no NFC.");
                return onScreen(t, "NFC", onoff(value), "NFC tile", "android.settings.panel.action.NFC");
            }
            case "dark_mode": {
                if (value == null) {
                    int m = ((UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE)).getNightMode();
                    return Tools.ok("dark_mode: " + (m == UiModeManager.MODE_NIGHT_YES ? "on" : m == UiModeManager.MODE_NIGHT_NO ? "off" : "auto"));
                }
                String v = String.valueOf(value).toLowerCase(Locale.ROOT);
                return onScreen(t, "dark mode", v.equals("auto") || onoff(v), "Dark mode (or Dark theme) tile", null);
            }
            case "stay_awake_charging": {
                if (value == null) return Tools.ok("stay_awake_charging: " + Settings.Global.getInt(cr, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0));
                throw new Device.NeedsPower("Changing stay-awake-while-charging");
            }
            case "animations": {
                if (value == null) return Tools.ok(String.valueOf(Settings.Global.getFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 1f)));
                throw new Device.NeedsPower("Changing animations");
            }
            case "keyboard": {
                if (value == null) {
                    InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                    List<String> ids = new ArrayList<>();
                    for (InputMethodInfo i : imm.getEnabledInputMethodList()) ids.add(i.getId());
                    return Tools.ok("current: " + Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD) + "\ninstalled:\n" + String.join("\n", ids));
                }
                throw new Device.NeedsPower("Switching the keyboard");
            }
            default:
                return Tools.fail("unknown setting " + s);
        }
    }
}
