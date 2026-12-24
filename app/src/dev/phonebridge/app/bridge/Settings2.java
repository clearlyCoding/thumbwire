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
        return standard(t, s, value, risky);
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
                    + "data=package:" + ctx.getPackageName() + " opens it).");
    }

    /** Radios and modes Android doesn't let apps switch: guidance for doing it on screen. */
    static JSONObject onScreen(Tools t, String name, boolean on, String tile, String panel) throws Exception {
        String how = "Thumbwire can't switch " + name + " " + (on ? "on" : "off") + " directly (Android doesn't let apps do that). "
                + "Do it on screen: open quick settings (press_key key=quick_settings), read the screen, tap the " + tile
                + ", then read it back to confirm." + (panel == null ? "" : " Or open its panel: open_intent action=" + panel + ".");
        return Tools.fail(how);
    }

    static boolean night(UiModeManager um) { return um.getNightMode() == UiModeManager.MODE_NIGHT_YES; }

    /**
     * Dark mode: Android lets only system apps switch it directly, so Thumbwire opens Settings'
     * Dark theme page, taps its switch, and checks that dark mode really changed. It taps at most
     * once, and only when the switch shows the opposite of what was asked.
     */
    static JSONObject darkMode(Tools t, UiModeManager um, boolean want) throws Exception {
        String w = want ? "on" : "off";
        if (night(um) == want && um.getNightMode() != UiModeManager.MODE_NIGHT_AUTO) return Tools.ok("dark_mode: already " + w);
        Device dev = t.dev;
        dev.ensureReady(false);
        dev.startActivity(new JSONObject().put("action", "android.settings.DARK_THEME_SETTINGS"), "the Dark theme page");
        String manual = "Read the screen, tap the Dark theme switch, then check with device_setting setting=dark_mode.";
        for (int attempt = 0; attempt < 4; attempt++) {
            Device.sleep(attempt == 0 ? 1200 : 700);
            UiTree.Screen scr;
            try {
                scr = dev.dumpUi(false);
            } catch (java.io.IOException e) {
                continue;
            }
            UiTree.Element sw = darkSwitch(scr);
            if (sw == null) continue;
            if (sw.flags.contains("checked") == want)
                return Tools.fail("Settings' Dark theme switch is already " + w + ", but dark mode reads "
                        + (night(um) ? "on" : "off") + " (a schedule may be set). The Dark theme page is open. " + manual);
            t.callCard.clear();
            t.callCard.notUnder(sw.cx(), sw.cy());
            dev.tap(sw.cx(), sw.cy());
            for (int i = 0; i < 20 && night(um) != want; i++) Device.sleep(150);
            if (night(um) == want) return Tools.ok("dark_mode: " + w + " (switched on Settings' Dark theme page, which is still open)");
            return Tools.fail("Tapped the Dark theme switch, but dark mode still reads " + (night(um) ? "on" : "off") + ". " + manual);
        }
        return Tools.fail("Opened Settings' Dark theme page but couldn't find its switch. " + manual);
    }

    /**
     * The Dark theme page's on/off switch. A switch or checkable item counts when its own text names
     * dark theme or dark mode (not its schedule), or, for a switch with no text of its own (Android
     * 17's main switch bar), when the row it sits on says so. Radio options such as "Standard" are
     * never it, and neither is an item that only mentions dark theme in its description.
     */
    static UiTree.Element darkSwitch(UiTree.Screen scr) {
        UiTree.Element named = null, onRow = null;
        for (UiTree.Element e : scr.elements) {
            if (!e.flags.contains("checked") && !e.flags.contains("unchecked")) continue;
            if (e.flags.contains("disabled")) continue;
            if ("Radio".equals(e.kind) || "Option".equals(e.kind)) continue;
            String own = (e.text == null || e.text.isEmpty() ? (e.desc == null ? "" : e.desc) : e.text).toLowerCase(Locale.ROOT);
            if (!own.isEmpty()) {
                if (darkWords(own) && named == null) named = e;
                continue;
            }
            boolean sw = "Switch".equals(e.kind) || "Toggle".equals(e.kind);
            if (sw && onRow == null && rowSaysDark(scr, e)) onRow = e;
        }
        return named != null ? named : onRow;
    }

    static boolean darkWords(String l) {
        return !l.contains("schedule") && (l.contains("use dark") || l.contains("dark theme") || l.contains("dark mode"));
    }

    /** Some text on the same row as switch sw (vertical overlap with its centre) names dark theme. */
    static boolean rowSaysDark(UiTree.Screen scr, UiTree.Element sw) {
        int cy = sw.cy();
        for (UiTree.Element o : scr.elements) {
            if (o == sw || o.b == null) continue;
            if ("Radio".equals(o.kind) || "Option".equals(o.kind)) continue;
            if (o.b[1] <= cy && cy <= o.b[3] && o.b[0] < sw.b[0]) {
                String t = (o.text == null || o.text.isEmpty() ? (o.desc == null ? "" : o.desc) : o.text).toLowerCase(Locale.ROOT);
                if (darkWords(t)) return true;
                for (Object[] p : o.parts) {
                    int[] pb = (int[]) p[1];
                    if (pb != null && pb[1] <= cy && cy <= pb[3] && darkWords(((String) p[0]).toLowerCase(Locale.ROOT))) return true;
                }
            }
        }
        for (Object[] p : sw.parts) if (darkWords(((String) p[0]).toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    /** device_setting through platform APIs, or guidance to do it on screen where Android allows apps no direct route. */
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
                    return Tools.fail("Android didn't let Thumbwire change the font size. Do it on screen: Settings › Display › Font size.");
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
                if (v.equals("auto")) return onScreen(t, "dark mode", true, "Dark mode (or Dark theme) tile", null);
                return darkMode(t, (UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE), onoff(v));
            }
            case "stay_awake_charging": {
                if (value == null) return Tools.ok("stay_awake_charging: " + Settings.Global.getInt(cr, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0));
                return Tools.fail("Android doesn't let apps change this. It's in Developer options › Stay awake; ask the user.");
            }
            case "animations": {
                if (value == null) return Tools.ok(String.valueOf(Settings.Global.getFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 1f)));
                return Tools.fail("Android doesn't let apps change animation speed. It's in Settings › Accessibility (Remove animations); "
                        + "do it on screen or ask the user.");
            }
            case "keyboard": {
                if (value == null) {
                    InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                    List<String> ids = new ArrayList<>();
                    for (InputMethodInfo i : imm.getEnabledInputMethodList()) ids.add(i.getId());
                    return Tools.ok("current: " + Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD) + "\ninstalled:\n" + String.join("\n", ids));
                }
                return Tools.fail("Android doesn't let apps switch the keyboard. Do it on screen: tap a text field, then the keyboard "
                        + "switcher, or Settings › General management › Keyboard (it differs by phone).");
            }
            default:
                return Tools.fail("unknown setting " + s);
        }
    }
}
