package dev.phonebridge.app.bridge;

import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.phonebridge.app.WakeActivity;
import dev.phonebridge.app.adb.AdbConnection;
import dev.phonebridge.app.adb.AdbManager;

/**
 * Phone operations used by the tools. Each picks a route: Thumbwire's accessibility service or a
 * platform API (Standard mode), or adb through Wireless debugging (Power mode). While Power mode's
 * link is up, operations keep 1.0's adb routes; otherwise they take Standard mode's, and what only
 * adb can do fails with {@link NeedsPower} or {@link AdbDown}.
 */
public final class Device {
    public static class Locked extends IOException { Locked(String m) { super(m); } }

    /** The operation needs Power mode (adb), which this phone isn't set up for. */
    public static class NeedsPower extends IOException {
        public NeedsPower(String what) {
            super((what == null ? "This" : what) + " needs Power mode (adb through Wireless debugging), which this phone doesn't use. "
                    + "The user can turn it on in Thumbwire › Options › Power mode.");
        }
    }

    /** Power mode is set up, but its adb link is down right now. */
    public static class AdbDown extends IOException {
        AdbDown(String m) { super(m); }
    }

    static final String NOTIF_OFF = "Thumbwire's notification access is off. The user can turn it on in Settings (search for "
            + "'Notification access') › Thumbwire.";

    final Context ctx;
    public final AdbManager adb;
    /** Accessibility: Thumbwire's own service, or the 1.0 helper (see {@link A11yRouter}). */
    public final A11yApi companion;
    public final Object uiLock = new Object();
    public volatile UiTree.Screen last;
    public volatile float shotScale = 1f;
    private int[] size;
    private long readyUntil;
    private final Map<String, String> labels = new HashMap<>();
    private long labelsAt;

    public Device(Context ctx, AdbManager adb, A11yApi companion) {
        this.ctx = ctx;
        this.adb = adb;
        this.companion = companion;
    }

    /** Power mode is set up (Wireless debugging was paired). */
    public boolean powerMode() { return adb.isPaired(); }

    /** Power mode's adb link is up right now, so 1.0's adb routes apply. */
    public boolean adbReady() { return adb.isPaired() && adb.state() == AdbManager.State.CONNECTED; }

    /** Thumbwire's accessibility service (or the 1.0 helper) is available. */
    public boolean useCompanion() { return companion != null && companion.available(); }

    static IOException io(Exception e) {
        if (e instanceof IOException) return (IOException) e;
        return new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
    }

    /** The error when the accessibility route failed (or is off) and there's no Power mode to fall back on. */
    static IOException noRoute(IOException a11yError) {
        return a11yError != null ? a11yError : new IOException(A11yRouter.OFF);
    }

    static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (JSONException ignored) {
        }
        return o;
    }

    /**
     * After the accessibility route failed (err) or isn't available (err == null): returns if the
     * caller should fall back to adb, else throws. A link that's down mustn't replace the real
     * accessibility error, so with an error the fallback runs only while the link is up. Without
     * accessibility at all, a paired phone still tries adb (it may reconnect).
     */
    private void adbFallbackOrThrow(IOException err) throws IOException {
        if (adbReady()) return;
        if (err != null || !powerMode()) throw noRoute(err);
    }

    private IOException down(IOException e) {
        if (e instanceof AdbDown || adb.state() == AdbManager.State.CONNECTED) return e;
        String m = e.getMessage() == null ? e.toString() : e.getMessage();
        String h = adb.hint();
        if (h != null) m = m.replace(h, "").trim(); // the state message, then the hint once
        return new AdbDown("Power mode's adb link is down right now (" + m + ")." + (h != null ? " " + h : ""));
    }

    /** adb shell (Power mode). Throws {@link NeedsPower} on a phone without it, {@link AdbDown} while its link is down. */
    public AdbConnection.ShellResult sh(String cmd, long timeoutMs) throws IOException {
        if (!adb.isPaired()) throw new NeedsPower(null);
        try {
            return adb.sh(cmd, timeoutMs);
        } catch (IOException e) {
            throw down(e);
        }
    }

    public String out(String cmd) throws IOException { return sh(cmd, 20000).out; }

    public byte[] exec(String cmd, long timeoutMs) throws IOException {
        if (!adb.isPaired()) throw new NeedsPower(null);
        try {
            return adb.exec(cmd, timeoutMs);
        } catch (IOException e) {
            throw down(e);
        }
    }

    public String execWithInput(String cmd, byte[] input, long timeoutMs) throws IOException {
        if (!adb.isPaired()) throw new NeedsPower(null);
        try {
            return adb.execWithInput(cmd, input, timeoutMs);
        } catch (IOException e) {
            throw down(e);
        }
    }

    /** Several commands in one adb round trip. */
    public Map<String, String> batch(LinkedHashMap<String, String> parts, long timeoutMs) throws IOException {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, String> e : parts.entrySet())
            s.append("echo '@@").append(e.getKey()).append("@@'; ( ").append(e.getValue()).append(" ) 2>&1; ");
        String o = sh(s.toString(), timeoutMs).out;
        Map<String, String> res = new HashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("@@(\\w+)@@\\n?(.*?)(?=@@\\w+@@|\\z)", java.util.regex.Pattern.DOTALL).matcher(o);
        while (m.find()) res.put(m.group(1), m.group(2));
        return res;
    }

    public int sdk() { return android.os.Build.VERSION.SDK_INT; }

    /** The display's size in its current orientation (follows folding and rotation). */
    @SuppressWarnings("deprecation")
    public int[] displaySize() throws IOException {
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d != null) {
            Point p = new Point();
            d.getRealSize(p);
            if (p.x > 0 && p.y > 0) return new int[]{p.x, p.y};
        }
        if (size == null) {
            int[] s = Parse.wmSize(out("wm size"));
            size = s != null ? s : new int[]{1080, 2400};
        }
        int rot = Parse.surfaceOrientation(out("dumpsys input | grep -m1 SurfaceOrientation"));
        return (rot == 1 || rot == 3) ? new int[]{size[1], size[0]} : size.clone();
    }

    // ------------------------------------------------------------------ state

    private boolean awake() { return ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).isInteractive(); }

    private boolean keyguard() { return ((KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE)).isKeyguardLocked(); }

    private boolean deviceLocked() { return ((KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE)).isDeviceLocked(); }

    private boolean dozing() {
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        int st = d == null ? Display.STATE_UNKNOWN : d.getState();
        return st == Display.STATE_DOZE || st == Display.STATE_DOZE_SUSPEND;
    }

    /** Screen on or off, the lock screen, and the app in front: PowerManager, KeyguardManager and accessibility. */
    public Map<String, Object> screenState() throws IOException {
        boolean on = awake(), kg = keyguard();
        Map<String, Object> st = new HashMap<>();
        st.put("awake", on);
        st.put("wakefulness", on ? "Awake" : dozing() ? "Dozing" : "Asleep");
        st.put("keyguard", kg);
        st.put("secure", kg && deviceLocked());
        Map<String, String> focus;
        try {
            focus = foreground();
        } catch (IOException e) {
            focus = new HashMap<>();
        }
        st.put("focus", focus);
        return st;
    }

    /** Starts one of Thumbwire's own screens; Android allows that from the background while its accessibility service is on. */
    void startOwn(Class<?> cls, boolean dismissKeyguard) {
        Intent i = new Intent(ctx, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (dismissKeyguard) i.putExtra(WakeActivity.EXTRA_DISMISS, true);
        try {
            ctx.startActivity(i);
        } catch (Exception e) {
            Log.w("Thumbwire", "start " + cls.getSimpleName() + ": " + e);
        }
    }

    /** Shows Android's prompt for runtime permissions (Standard mode asks when a tool first needs one). */
    public void askPermission(String... perms) {
        Intent i = new Intent(ctx, dev.phonebridge.app.PermissionActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(dev.phonebridge.app.PermissionActivity.EXTRA_PERMISSIONS, perms);
        try {
            ctx.startActivity(i);
        } catch (Exception e) {
            Log.w("Thumbwire", "permission prompt: " + e);
        }
    }

    /** Turns the screen on and keeps it on for up to ms (or until released). Allowed at targetSdk 33 without TURN_SCREEN_ON. */
    @SuppressWarnings("deprecation")
    private PowerManager.WakeLock screenOn(long ms) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP
                    | PowerManager.ON_AFTER_RELEASE, "Thumbwire:wake");
            wl.acquire(ms);
            return wl;
        } catch (Exception e) {
            Log.w("Thumbwire", "wake lock: " + e);
            return null;
        }
    }

    private static void release(PowerManager.WakeLock wl) {
        try {
            if (wl != null && wl.isHeld()) wl.release();
        } catch (Exception ignored) {
        }
    }

    /** Turns the screen on: adb's WAKEUP key in Power mode; otherwise a wake lock, then a brief wake screen. */
    @SuppressWarnings("deprecation")
    public void wake() throws IOException {
        if (awake()) return;
        if (adbReady()) {
            try {
                sh("input keyevent KEYCODE_WAKEUP", 10000);
            } catch (IOException ignored) {
            }
            for (int i = 0; i < 8 && !awake(); i++) sleep(100);
            if (awake()) return;
        }
        screenOn(8000); // long enough to get past the lock screen, which turns the screen off quickly
        for (int i = 0; i < 10 && !awake(); i++) sleep(100);
        if (!awake()) {
            startOwn(WakeActivity.class, false);
            for (int i = 0; i < 20 && !awake(); i++) sleep(100);
        }
        if (!awake()) throw new IOException("Couldn't turn the screen on. Ask the user to press the power button.");
    }

    private void swipeUp() throws IOException {
        int[] d = displaySize();
        swipe(d[0] / 2, (int) (d[1] * 0.85), d[0] / 2, (int) (d[1] * 0.3), 250);
    }

    /** Dismisses a lock screen that has no PIN, pattern or password. */
    private void dismissInsecureKeyguard() throws IOException {
        if (adbReady()) {
            try {
                sh("wm dismiss-keyguard", 10000);
                sleep(600);
                if (!keyguard()) return;
            } catch (IOException ignored) {
            }
        }
        if (!useCompanion()) return;
        startOwn(WakeActivity.class, true);
        for (int i = 0; i < 40 && keyguard(); i++) sleep(100);
        if (!keyguard()) return;
        try {
            swipeUp();
        } catch (IOException ignored) {
        }
        for (int i = 0; i < 20 && keyguard(); i++) sleep(100);
    }

    public void ensureReady(boolean allowLocked) throws IOException {
        if (System.currentTimeMillis() < readyUntil) return;
        if (!awake()) {
            wake();
            sleep(500);
        }
        if (keyguard() && !allowLocked) {
            if (!deviceLocked()) dismissInsecureKeyguard();
            if (keyguard())
                throw new Locked("The phone is locked (PIN/pattern/password). Ask the user to unlock it, or, only if they "
                        + "explicitly give you their PIN for this, call unlock with it.");
        }
        if (awake() && !keyguard()) readyUntil = System.currentTimeMillis() + 4000;
    }

    /** The app in front: accessibility's window list (cheap), else adb's dumpsys (Power mode). */
    public Map<String, String> foreground() throws IOException {
        IOException err = null;
        if (useCompanion()) {
            try {
                JSONObject st = companion.req("GET", "/state", null, 5000);
                Map<String, String> m = new HashMap<>();
                for (String k : new String[]{"package", "window", "system_window"})
                    if (!st.optString(k).isEmpty()) m.put(k, st.optString(k));
                return m;
            } catch (Exception e) {
                err = io(e); // the 1.0 helper has no /state
            }
        }
        adbFallbackOrThrow(err);
        return Parse.focus(out("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'"));
    }

    public String unlock(String pin) throws IOException {
        synchronized (uiLock) {
            readyUntil = 0;
            if (adbReady()) {
                if (!(Boolean) screenState().get("awake")) { sh("input keyevent KEYCODE_WAKEUP", 10000); sleep(700); }
                sh("wm dismiss-keyguard", 10000);
                sleep(800);
                if (!(Boolean) screenState().get("keyguard")) return "unlocked";
                if (pin == null || pin.isEmpty()) {
                    int[] d = displaySize();
                    sh("input swipe " + d[0] / 2 + " " + (int) (d[1] * 0.85) + " " + d[0] / 2 + " " + (int) (d[1] * 0.3) + " 250", 10000);
                    sleep(800);
                    return (Boolean) screenState().get("keyguard") ? "the phone needs the user's PIN, pattern or fingerprint" : "unlocked";
                }
                if (!pin.matches("[0-9A-Za-z]{4,32}")) throw new IllegalArgumentException("PIN/password must be 4-32 letters or digits");
                sh("input text " + Sh.q(pin) + "; input keyevent KEYCODE_ENTER", 15000);
                sleep(1200);
                return (Boolean) screenState().get("keyguard") ? "still locked (wrong PIN, or a pattern/biometric is needed)" : "unlocked";
            }
            // Standard mode, best effort: wake; a lock screen without a PIN is dismissed; otherwise
            // bring up the PIN screen and press the PIN's keys through accessibility.
            if (!useCompanion()) throw noRoute(null);
            PowerManager.WakeLock hold = screenOn(30000);
            try {
                return unlockStandard(pin);
            } finally {
                release(hold);
            }
        }
    }

    private String unlockStandard(String pin) throws IOException {
        wake();
        sleep(500);
        if (!keyguard()) return "unlocked";
        if (!deviceLocked()) {
            // Android can report "no PIN needed" for a moment right after locking; fall through to the PIN if one was given.
            dismissInsecureKeyguard();
            if (!keyguard()) return "unlocked";
            if (pin == null || pin.isEmpty()) return "the lock screen didn't go away; ask the user to unlock";
        }
        if (pin == null || pin.isEmpty()) return "the phone needs the user's PIN, pattern or fingerprint";
        if (!pin.matches("[0-9A-Za-z]{4,32}")) throw new IllegalArgumentException("PIN/password must be 4-32 letters or digits");
        JSONObject r = companion.req("POST", "/unlock_pin", obj("pin", pin), 30000);
        for (int i = 0; i < 25 && keyguard() && r.optBoolean("ok"); i++) sleep(200);
        if (!keyguard()) return "unlocked";
        if (!r.optBoolean("ok"))
            return "couldn't enter the PIN: " + r.optString("error") + ". Without Power mode, Thumbwire unlocks by pressing the "
                    + "keypad's keys, which doesn't work on every phone; ask the user to unlock it.";
        return "still locked (wrong PIN, or a pattern/biometric is needed)";
    }

    // ------------------------------------------------------------------ apps (PackageManager, no adb needed)

    public synchronized Map<String, String> launchableApps() {
        if (System.currentTimeMillis() - labelsAt < 120000 && !labels.isEmpty()) return labels;
        PackageManager pm = ctx.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        labels.clear();
        for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
            labels.put(ri.activityInfo.packageName, String.valueOf(ri.activityInfo.applicationInfo.loadLabel(pm)));
        }
        labelsAt = System.currentTimeMillis();
        return labels;
    }

    public String label(String pkg) {
        if (pkg == null) return null;
        String l = launchableApps().get(pkg);
        if (l != null) return l;
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
            return String.valueOf(ai.loadLabel(ctx.getPackageManager()));
        } catch (Exception e) {
            String[] parts = pkg.split("[._]");
            return parts[parts.length - 1];
        }
    }

    public boolean isSystem(String pkg) {
        try {
            return (ctx.getPackageManager().getApplicationInfo(pkg, 0).flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    static String norm(String s) {
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.replaceAll("[^a-z0-9]+", " ").trim();
    }

    static final Map<String, String[]> ALIASES = new HashMap<>();
    static {
        String[][] a = {
                {"messages", "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging"},
                {"sms", "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging"},
                {"phone", "com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer"},
                {"contacts", "com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts"},
                {"camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera", "com.android.camera2"},
                {"settings", "com.android.settings"}, {"play store", "com.android.vending"},
                {"browser", "com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.firefox"},
                {"gallery", "com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery"},
                {"photos", "com.google.android.apps.photos", "com.sec.android.gallery3d"},
                {"maps", "com.google.android.apps.maps"}, {"gmail", "com.google.android.gm"},
                {"email", "com.google.android.gm", "com.samsung.android.email.provider"},
                {"clock", "com.google.android.deskclock", "com.sec.android.app.clockpackage", "com.android.deskclock"},
                {"alarm", "com.google.android.deskclock", "com.sec.android.app.clockpackage", "com.android.deskclock"},
                {"calendar", "com.google.android.calendar", "com.samsung.android.calendar", "com.android.calendar"},
                {"youtube", "com.google.android.youtube"}, {"youtube music", "com.google.android.apps.youtube.music"},
                {"spotify", "com.spotify.music"}, {"whatsapp", "com.whatsapp", "com.whatsapp.w4b"},
                {"instagram", "com.instagram.android"}, {"facebook", "com.facebook.katana"}, {"messenger", "com.facebook.orca"},
                {"telegram", "org.telegram.messenger"}, {"signal", "org.thoughtcrime.securesms"},
                {"x", "com.twitter.android"}, {"twitter", "com.twitter.android"}, {"claude", "com.anthropic.claude"},
                {"notes", "com.google.android.keep", "com.samsung.android.app.notes"}, {"keep", "com.google.android.keep"},
                {"files", "com.google.android.apps.nbu.files", "com.google.android.documentsui", "com.sec.android.app.myfiles"},
                {"calculator", "com.google.android.calculator", "com.sec.android.app.popupcalculator"}};
        for (String[] x : a) ALIASES.put(x[0], java.util.Arrays.copyOfRange(x, 1, x.length));
    }

    /** Rank launchable apps for a spoken name: [{package, label, score}] */
    public List<String[]> matchApp(String name) {
        Map<String, String> apps = launchableApps();
        String q = norm(name);
        Map<String, Integer> scores = new HashMap<>();
        if (apps.containsKey(name)) scores.put(name, 1000);
        String[] alias = ALIASES.get(q);
        if (alias != null) for (int i = 0; i < alias.length; i++) if (apps.containsKey(alias[i])) scores.merge(alias[i], 950 - i, Math::max);
        for (Map.Entry<String, String> e : apps.entrySet()) {
            String lab = norm(e.getValue()), pk = norm(e.getKey());
            int s = 0;
            if (lab.equals(q)) s = 900;
            else if (lab.startsWith(q) || (q.startsWith(lab) && lab.length() >= 3)) s = 700;
            else if (lab.contains(q)) s = 600;
            else if (pk.replace(" ", "").contains(q.replace(" ", ""))) s = 450;
            if (s > 0) {
                if (!isSystem(e.getKey())) s += 5;
                scores.merge(e.getKey(), s, Math::max);
            }
        }
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : scores.entrySet()) out.add(new String[]{e.getKey(), apps.getOrDefault(e.getKey(), e.getKey()), String.valueOf(e.getValue())});
        out.sort((x, y) -> Integer.parseInt(y[2]) - Integer.parseInt(x[2]));
        return out.size() > 6 ? out.subList(0, 6) : out;
    }

    public Map<String, Object> launch(String pkg) throws IOException {
        synchronized (uiLock) {
            if (adbReady()) {
                String comp = Parse.resolveActivity(out("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + Sh.q(pkg)));
                boolean started = false;
                if (comp != null) {
                    String r = sh("am start -n " + Sh.q(comp) + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000", 20000).text();
                    started = !r.contains("Error") && !r.contains("does not exist");
                }
                if (!started) {
                    String r = sh("monkey -p " + Sh.q(pkg) + " -c android.intent.category.LAUNCHER 1", 20000).text();
                    if (r.contains("No activities found")) throw new IOException(pkg + " has no screen that can be opened");
                }
            } else {
                Intent li = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
                if (li == null || li.getComponent() == null) throw new IOException(pkg + " has no screen that can be opened");
                startActivity(obj("component", li.getComponent().flattenToString(), "action", Intent.ACTION_MAIN,
                        "category", Intent.CATEGORY_LAUNCHER, "flags", 0x10200000));
            }
            long end = System.currentTimeMillis() + 6000;
            String fg = null;
            while (System.currentTimeMillis() < end) {
                fg = foreground().get("package");
                if (pkg.equals(fg)) break;
                sleep(400);
            }
            Map<String, Object> m = new HashMap<>();
            m.put("opened", pkg.equals(fg));
            m.put("foreground", fg);
            return m;
        }
    }

    /** Starts an activity from Thumbwire itself; Android allows that from the background while its accessibility service is on. */
    public void startActivity(JSONObject spec) throws IOException {
        if (!useCompanion()) throw new IOException("Opening apps and screens needs Thumbwire's accessibility service. " + A11yRouter.OFF);
        JSONObject r = companion.req("POST", "/start", spec, 15000);
        if (!r.optBoolean("ok")) throw new IOException(r.optString("error", "Android didn't start it"));
    }

    /** open_intent without adb: activities through the accessibility service; broadcasts and services from Thumbwire. */
    public String sendIntent(String kind, JSONObject spec) throws Exception {
        if (kind.equals("start")) {
            startActivity(spec);
            return "Started.";
        }
        Intent i = Intents.build(spec);
        if (kind.equals("broadcast")) {
            ctx.sendBroadcast(i);
            return "Broadcast sent.";
        }
        ComponentName cn = ctx.startForegroundService(i);
        if (cn == null) throw new IOException("no such service");
        return "Started service " + cn.flattenToShortString() + ".";
    }

    /** A media button press for the current media session (no permission needed). */
    public void mediaKey(int code) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        long t = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
    }

    // ------------------------------------------------------------------ perception

    public UiTree.Screen dumpUi(boolean includeSystem) throws IOException {
        synchronized (uiLock) {
            UiTree.Screen scr = null;
            String err = null;
            if (useCompanion()) {
                try {
                    scr = UiTree.fromCompanion(companion.req("GET", "/tree", null, 10000), includeSystem);
                } catch (Exception e) {
                    err = e.getMessage();
                    companion.forget();
                }
            }
            if (scr == null) adbFallbackOrThrow(err != null ? new IOException(err) : null);
            if (scr == null) {
                int[] d = displaySize();
                String path = "/data/local/tmp/phonebridge_ui.xml";
                for (int attempt = 0; attempt < 3 && scr == null; attempt++) {
                    boolean windows = attempt < 2;
                    String o = sh("killall uiautomator >/dev/null 2>&1; rm -f " + path + "; uiautomator dump " + (windows ? "--windows " : "")
                            + path + " >/dev/null 2>/data/local/tmp/pb_err; cat " + path + " 2>/dev/null || cat /data/local/tmp/pb_err", 40000).out;
                    if (o.contains("<hierarchy") || o.contains("<displays")) {
                        try {
                            scr = UiTree.fromUiautomator(o, d[0], d[1], includeSystem);
                        } catch (Exception e) {
                            err = "could not parse the UI dump: " + e.getMessage();
                        }
                    } else {
                        err = o.contains("could not get idle state")
                                ? "the screen never became idle (an animation or video is running); use a screenshot instead"
                                : (o.trim().isEmpty() ? "uiautomator returned nothing" : o.trim());
                        sleep(400);
                    }
                }
            }
            if (scr == null) throw new IOException(err != null ? err : "could not read the screen");
            if (scr.focusPkg.isEmpty()) {
                String fg = foreground().get("package");
                if (fg != null) scr.focusPkg = fg;
            }
            last = scr;
            return scr;
        }
    }

    public static final class Shot {
        public byte[] data;
        public String mime = "image/jpeg";
        public int w, h, dw, dh;
        public float scale = 1f;
        public boolean blank;

        public String note() {
            String s = "screenshot " + w + "x" + h + " (device " + dw + "x" + dh + ", scale " + String.format(Locale.US, "%.3f", scale) + ").";
            if (scale != 1f) s += " To tap a point you see in it, pass coords='screenshot'.";
            if (blank) s += " The image is (nearly) all black: the app blocks screen capture (banking, passwords, DRM) or the screen is off. Ask the user.";
            return s;
        }
    }

    public Shot screenshot(int maxDim, int quality, List<UiTree.Element> marks, boolean grid) throws IOException {
        return screenshot(maxDim, quality, marks, grid, null);
    }

    /** boxes: device-coordinate areas painted black (passwords and masked values). */
    public Shot screenshot(int maxDim, int quality, List<UiTree.Element> marks, boolean grid, List<int[]> boxes) throws IOException {
        synchronized (uiLock) {
            boolean draw = (marks != null && !marks.isEmpty()) || grid || (boxes != null && !boxes.isEmpty());
            IOException err = null;
            if (useCompanion() && (!draw || !adbReady())) {
                try {
                    A11yApi.Raw r = companion.raw("GET", "/screenshot?max=" + maxDim + "&q=" + (draw ? 92 : quality), null, 15000);
                    Shot s = new Shot();
                    s.data = r.body;
                    s.scale = Float.parseFloat(r.header("X-Scale"));
                    s.w = Integer.parseInt(r.header("X-Width"));
                    s.h = Integer.parseInt(r.header("X-Height"));
                    s.dw = Integer.parseInt(r.header("X-Device-Width"));
                    s.dh = Integer.parseInt(r.header("X-Device-Height"));
                    s.blank = "1".equals(r.header("X-Blank"));
                    if (draw) {
                        Bitmap bmp = BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
                        if (bmp == null) throw new IOException("couldn't decode the screenshot");
                        Bitmap out = bmp.copy(Bitmap.Config.ARGB_8888, true);
                        drawBoxes(out, boxes, s.scale);
                        if (marks != null && !marks.isEmpty()) drawMarks(out, marks, s.scale);
                        if (grid) drawGrid(out, s.scale, s.dw, s.dh);
                        ByteArrayOutputStream o = new ByteArrayOutputStream();
                        out.compress(Bitmap.CompressFormat.JPEG, quality, o);
                        s.data = o.toByteArray();
                    }
                    shotScale = s.scale;
                    return s;
                } catch (Exception e) {
                    err = io(e);
                }
            }
            adbFallbackOrThrow(err);
            byte[] png = exec("screencap -p", 30000);
            Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) throw new IOException("screencap failed: " + new String(png, 0, Math.min(200, png.length), StandardCharsets.UTF_8));
            Shot s = new Shot();
            s.dw = bmp.getWidth();
            s.dh = bmp.getHeight();
            s.scale = Math.min(1f, (float) maxDim / Math.max(s.dw, s.dh));
            Bitmap out = s.scale < 1f ? Bitmap.createScaledBitmap(bmp, Math.round(s.dw * s.scale), Math.round(s.dh * s.scale), true) : bmp;
            out = out.copy(Bitmap.Config.ARGB_8888, true);
            s.blank = isBlank(out);
            drawBoxes(out, boxes, s.scale);
            if (marks != null && !marks.isEmpty()) drawMarks(out, marks, s.scale);
            if (grid) drawGrid(out, s.scale, s.dw, s.dh);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            out.compress(Bitmap.CompressFormat.JPEG, quality, o);
            s.data = o.toByteArray();
            s.w = out.getWidth();
            s.h = out.getHeight();
            shotScale = s.scale;
            return s;
        }
    }

    static void drawBoxes(Bitmap bmp, List<int[]> boxes, float scale) {
        if (boxes == null || boxes.isEmpty()) return;
        Canvas c = new Canvas(bmp);
        Paint p = new Paint();
        p.setColor(Color.BLACK);
        p.setStyle(Paint.Style.FILL);
        for (int[] b : boxes) c.drawRect(b[0] * scale - 2, b[1] * scale - 2, b[2] * scale + 2, b[3] * scale + 2, p);
    }

    static boolean isBlank(Bitmap b) {
        long sum = 0;
        int n = 0;
        for (int y = b.getHeight() / 20; y < b.getHeight(); y += Math.max(1, b.getHeight() / 40))
            for (int x = b.getWidth() / 20; x < b.getWidth(); x += Math.max(1, b.getWidth() / 20)) {
                int c = b.getPixel(x, y);
                sum += Color.red(c) + Color.green(c) + Color.blue(c);
                n++;
            }
        return n > 0 && sum / (3.0 * n) < 4;
    }

    static final int[] PALETTE = {0xffe6194b, 0xff0082c8, 0xff3cb44b, 0xfff58230, 0xff911eb4, 0xff008080, 0xfff032e6, 0xff800000};

    static void drawMarks(Bitmap bmp, List<UiTree.Element> marks, float scale) {
        Canvas c = new Canvas(bmp);
        Paint box = new Paint();
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(2);
        Paint fill = new Paint();
        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setColor(Color.WHITE);
        float ts = Math.max(12, bmp.getHeight() / 70f);
        txt.setTextSize(ts);
        for (UiTree.Element e : marks) {
            int col = PALETTE[e.id % PALETTE.length];
            box.setColor(col);
            fill.setColor(col);
            float x1 = e.b[0] * scale, y1 = e.b[1] * scale, x2 = e.b[2] * scale, y2 = e.b[3] * scale;
            c.drawRect(x1, y1, x2, y2, box);
            String l = String.valueOf(e.id);
            float tw = txt.measureText(l) + 6, th = ts + 4;
            float ly = y1 - th >= 0 ? y1 - th : y1;
            c.drawRect(x1, ly, x1 + tw, ly + th, fill);
            c.drawText(l, x1 + 3, ly + ts, txt);
        }
    }

    static void drawGrid(Bitmap bmp, float scale, int dw, int dh) {
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.RED);
        p.setTextSize(Math.max(10, bmp.getHeight() / 90f));
        for (int x = 0; x < dw; x += 200) {
            c.drawLine(x * scale, 0, x * scale, bmp.getHeight(), p);
            c.drawText(String.valueOf(x), x * scale + 2, p.getTextSize(), p);
        }
        for (int y = 0; y < dh; y += 200) {
            c.drawLine(0, y * scale, bmp.getWidth(), y * scale, p);
            c.drawText(String.valueOf(y), 2, y * scale + p.getTextSize(), p);
        }
    }

    // ------------------------------------------------------------------ input

    public int[] toDevice(double x, double y, String coords) throws IOException {
        if ("screenshot".equals(coords)) return new int[]{(int) Math.round(x / shotScale), (int) Math.round(y / shotScale)};
        if ("fraction".equals(coords)) {
            int[] d = displaySize();
            return new int[]{(int) Math.round(x * d[0]), (int) Math.round(y * d[1])};
        }
        return new int[]{(int) Math.round(x), (int) Math.round(y)};
    }

    private static JSONObject stroke(JSONArray points, int ms, int start) {
        return obj("points", points, "duration", Math.max(1, ms), "start", start);
    }

    private static JSONArray at(int x, int y) {
        return new JSONArray().put(new JSONArray().put(x).put(y));
    }

    /** Runs strokes through accessibility; on failure falls back to adb (Power mode) or throws. */
    /** Set when a touch may or may not have landed; the tool's reply says so (see takeTouchNote). */
    private final ThreadLocal<String> touchNote = new ThreadLocal<>();

    public String takeTouchNote() {
        String n = touchNote.get();
        touchNote.remove();
        return n;
    }

    private boolean touch(JSONArray strokes, String what) throws IOException {
        IOException err = null;
        if (useCompanion()) {
            try {
                String outcome = gesture(strokes);
                if (outcome.equals("completed")) return true;
                if (!outcome.equals("not_dispatched")) {
                    // Cancelled or no answer: it may have landed. Never repeat it through adb (a second
                    // tap could send something twice); say so and let the screen tell.
                    touchNote.set("(Android reported the " + what + " as interrupted, usually because the screen changed during it, "
                            + "so it may or may not have landed. Check the screen before trying again.)");
                    return true;
                }
                err = new IOException("Android didn't accept the " + what + " (the screen may be off or locked)");
            } catch (Exception e) {
                err = io(e);
            }
        }
        adbFallbackOrThrow(err);
        return false;
    }

    public void tap(int x, int y) throws IOException {
        synchronized (uiLock) {
            if (touch(new JSONArray().put(stroke(at(x, y), 60, 0)), "tap")) return;
            sh("input tap " + x + " " + y, 15000);
        }
    }

    public void longPress(int x, int y, int ms) throws IOException {
        synchronized (uiLock) {
            if (touch(new JSONArray().put(stroke(at(x, y), ms, 0)), "long press")) return;
            sh("input swipe " + x + " " + y + " " + x + " " + y + " " + ms, 15000 + ms);
        }
    }

    public void doubleTap(int x, int y) throws IOException {
        synchronized (uiLock) {
            if (touch(new JSONArray().put(stroke(at(x, y), 40, 0)).put(stroke(at(x, y), 40, 140)), "double tap")) return;
            sh("(input tap " + x + " " + y + " &) ; sleep 0.12; input tap " + x + " " + y, 15000);
        }
    }

    public void swipe(int x1, int y1, int x2, int y2, int ms) throws IOException {
        synchronized (uiLock) {
            if (!adbReady()) {
                JSONArray pts = new JSONArray().put(new JSONArray().put(x1).put(y1)).put(new JSONArray().put(x2).put(y2));
                if (touch(new JSONArray().put(stroke(pts, ms, 0)), "swipe")) return;
            }
            sh("input swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + ms, 15000 + ms);
        }
    }

    /** "completed", "not_dispatched", or "cancelled" / "timeout" / "unknown" (it may have landed). */
    public String gesture(JSONArray strokes) throws Exception {
        if (!useCompanion()) throw new IOException("Gestures need Thumbwire's accessibility service. " + A11yRouter.OFF);
        JSONObject r = companion.req("POST", "/gesture", obj("strokes", strokes), 20000);
        return r.optString("outcome", r.optBoolean("ok") ? "completed" : "unknown"); // 1.0's helper only says ok
    }

    static final Map<String, String> KEYS = new HashMap<>();
    static {
        String[][] k = {{"home", "KEYCODE_HOME"}, {"back", "KEYCODE_BACK"}, {"recents", "KEYCODE_APP_SWITCH"}, {"app_switch", "KEYCODE_APP_SWITCH"},
                {"enter", "KEYCODE_ENTER"}, {"delete", "KEYCODE_DEL"}, {"backspace", "KEYCODE_DEL"}, {"forward_delete", "KEYCODE_FORWARD_DEL"},
                {"tab", "KEYCODE_TAB"}, {"escape", "KEYCODE_ESCAPE"}, {"space", "KEYCODE_SPACE"}, {"search", "KEYCODE_SEARCH"},
                {"menu", "KEYCODE_MENU"}, {"power", "KEYCODE_POWER"}, {"wake", "KEYCODE_WAKEUP"}, {"sleep", "KEYCODE_SLEEP"},
                {"volume_up", "KEYCODE_VOLUME_UP"}, {"volume_down", "KEYCODE_VOLUME_DOWN"}, {"mute", "KEYCODE_VOLUME_MUTE"},
                {"play_pause", "KEYCODE_MEDIA_PLAY_PAUSE"}, {"play", "KEYCODE_MEDIA_PLAY"}, {"pause", "KEYCODE_MEDIA_PAUSE"},
                {"stop", "KEYCODE_MEDIA_STOP"}, {"next", "KEYCODE_MEDIA_NEXT"}, {"previous", "KEYCODE_MEDIA_PREVIOUS"},
                {"camera", "KEYCODE_CAMERA"}, {"call", "KEYCODE_CALL"}, {"end_call", "KEYCODE_ENDCALL"}, {"copy", "KEYCODE_COPY"},
                {"paste", "KEYCODE_PASTE"}, {"cut", "KEYCODE_CUT"}, {"move_home", "KEYCODE_MOVE_HOME"}, {"move_end", "KEYCODE_MOVE_END"},
                {"page_up", "KEYCODE_PAGE_UP"}, {"page_down", "KEYCODE_PAGE_DOWN"}, {"up", "KEYCODE_DPAD_UP"}, {"down", "KEYCODE_DPAD_DOWN"},
                {"left", "KEYCODE_DPAD_LEFT"}, {"right", "KEYCODE_DPAD_RIGHT"}, {"center", "KEYCODE_DPAD_CENTER"},
                {"brightness_up", "KEYCODE_BRIGHTNESS_UP"}, {"brightness_down", "KEYCODE_BRIGHTNESS_DOWN"}, {"assistant", "KEYCODE_ASSIST"},
                {"screenshot", "KEYCODE_SYSRQ"}, {"settings", "KEYCODE_SETTINGS"}};
        for (String[] x : k) KEYS.put(x[0], x[1]);
    }

    /** Keys Standard mode presses through accessibility: global actions and editing keys on the focused field. */
    static final Set<String> A11Y_KEYS = new HashSet<>(Arrays.asList("back", "home", "recents", "app_switch", "notifications",
            "quick_settings", "collapse", "lock", "sleep", "power_menu", "screenshot", "enter", "delete", "backspace",
            "forward_delete", "copy", "paste", "cut", "select_all", "move_home", "move_end", "left", "right", "space"));

    public String key(String name, int times, boolean longPress) throws IOException {
        String n = name.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        synchronized (uiLock) {
            if (n.equals("lock") || n.equals("sleep") || n.equals("power")) readyUntil = 0;
            if (!adbReady()) {
                String r = keyStandard(n, Math.max(1, Math.min(times, 50)), longPress);
                if (r != null) return r;
                if (!powerMode()) throw new NeedsPower("The " + name + " key");
            }
            switch (n) {
                case "notifications": return sh("cmd statusbar expand-notifications", 10000).text();
                case "quick_settings": return sh("cmd statusbar expand-settings", 10000).text();
                case "collapse": return sh("cmd statusbar collapse", 10000).text();
                case "lock": return sh("input keyevent KEYCODE_SLEEP", 10000).text();
                case "power_menu":
                    if (useCompanion()) {
                        try {
                            companion.req("POST", "/global", new JSONObject().put("action", "power_dialog"), 5000);
                            return "";
                        } catch (Exception ignored) {
                        }
                    }
                    return sh("input keyevent --longpress KEYCODE_POWER", 10000).text();
                case "select_all":
                    return sh("input keycombination KEYCODE_CTRL_LEFT KEYCODE_A", 10000).text();
                default:
                    break;
            }
            String code = KEYS.get(n);
            if (code == null) {
                String up = name.trim().toUpperCase(Locale.ROOT);
                if (up.matches("\\d{1,3}")) code = up;
                else if (up.matches("(KEYCODE_)?[A-Z0-9_]+")) code = up.startsWith("KEYCODE_") ? up : "KEYCODE_" + up;
                else throw new IllegalArgumentException("unknown key " + name);
            }
            StringBuilder codes = new StringBuilder();
            for (int i = 0; i < Math.max(1, Math.min(times, 50)); i++) codes.append(' ').append(code);
            return sh("input keyevent " + (longPress ? "--longpress" : "") + codes, 20000).text();
        }
    }

    /** A key without adb; null when Standard mode can't press this one. */
    private String keyStandard(String n, int times, boolean longPress) throws IOException {
        switch (n) {
            case "wake":
                wake();
                return "";
            case "power":
                if (longPress) return a11yKey("power_menu", 1);
                if (awake()) return a11yKey("lock", 1);
                wake();
                return "";
            case "volume_up": case "volume_down": case "mute": {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                int dir = n.equals("volume_up") ? AudioManager.ADJUST_RAISE : n.equals("volume_down") ? AudioManager.ADJUST_LOWER
                        : AudioManager.ADJUST_TOGGLE_MUTE;
                try {
                    for (int i = 0; i < (n.equals("mute") ? 1 : times); i++)
                        am.adjustSuggestedStreamVolume(dir, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
                } catch (SecurityException e) {
                    throw new IOException("Android blocked the volume change (Do Not Disturb may be on): " + e.getMessage());
                }
                return "";
            }
            case "play_pause": case "play": case "pause": case "stop": case "next": case "previous": {
                int code = n.equals("play_pause") ? KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE : n.equals("play") ? KeyEvent.KEYCODE_MEDIA_PLAY
                        : n.equals("pause") ? KeyEvent.KEYCODE_MEDIA_PAUSE : n.equals("stop") ? KeyEvent.KEYCODE_MEDIA_STOP
                        : n.equals("next") ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PREVIOUS;
                for (int i = 0; i < times; i++) mediaKey(code);
                return "";
            }
            case "camera":
                startActivity(obj("action", "android.media.action.STILL_IMAGE_CAMERA"));
                return "";
            case "assistant":
                startActivity(obj("action", Intent.ACTION_VOICE_COMMAND));
                return "";
            case "settings":
                startActivity(obj("action", android.provider.Settings.ACTION_SETTINGS));
                return "";
            default:
                if (!A11Y_KEYS.contains(n)) return null;
                if (!useCompanion()) throw noRoute(null);
                return a11yKey(n, times);
        }
    }

    /** A global action or an editing key through accessibility; null if the service doesn't do that key. */
    private String a11yKey(String n, int times) throws IOException {
        JSONObject r;
        try {
            r = companion.req("POST", "/key", obj("key", n, "times", times), 15000);
        } catch (IOException e) {
            if (String.valueOf(e.getMessage()).contains("no such endpoint")) return null; // the 1.0 helper
            throw e;
        }
        if (r.optBoolean("ok")) return r.optString("note", "");
        if (r.optBoolean("unsupported")) return null;
        throw new IOException(r.optString("error", "the " + n + " key failed"));
    }

    public boolean keyboardShown() throws IOException {
        IOException err = null;
        if (useCompanion()) {
            try {
                return companion.req("GET", "/state", null, 5000).optBoolean("keyboard");
            } catch (Exception e) {
                err = io(e);
            }
        }
        adbFallbackOrThrow(err);
        return Parse.imeShown(out("dumpsys input_method | grep -E 'mInputShown|mIsInputViewShown|mWindowVisible'"));
    }

    /**
     * Types into the focused field. replace=true swaps the field's content for the text (an empty
     * text clears it); replace=false adds it after what the field holds. currentLen sizes the
     * key-based clearing used when the accessibility service isn't active (Power mode).
     */
    public String typeText(String text, boolean enter, boolean replace, int currentLen) throws IOException {
        synchronized (uiLock) {
            String method = null;
            IOException err = null;
            if (useCompanion() && (replace || !text.isEmpty())) {
                try {
                    JSONObject r = companion.req("POST", "/type", obj("text", text, "mode", replace ? "replace" : "append"), 15000);
                    if (r.optBoolean("ok")) method = r.optString("method", "accessibility");
                    else err = new IOException(r.optString("error", "the field refused the text"));
                } catch (Exception e) {
                    err = io(e);
                }
            }
            if (method == null && (replace || !text.isEmpty())) adbFallbackOrThrow(err);
            if (method == null && replace) {
                clearByKeys(currentLen);
                if (text.isEmpty()) method = "select-all + delete";
            }
            if (method == null && !text.isEmpty()) {
                if (!text.contains("\n") && Sh.inputTextOk(text)) {
                    for (String c : Sh.inputTextCommands(text)) sh(c, 30000);
                    method = "input text";
                }
                if (method == null) {
                    boolean ascii = true;
                    for (String l : text.split("\n", -1)) if (!Sh.inputTextOk(l)) ascii = false;
                    if (ascii) {
                        String[] lines = text.split("\n", -1);
                        for (int i = 0; i < lines.length; i++) {
                            for (String c : Sh.inputTextCommands(lines[i])) sh(c, 30000);
                            if (i < lines.length - 1) sh("input keycombination KEYCODE_SHIFT_LEFT KEYCODE_ENTER", 10000);
                        }
                        method = "input text + shift-enter per line";
                    }
                }
                if (method == null)
                    throw new IOException("This text has characters (emoji, accents, other scripts) that plain adb can't type, and "
                            + "Thumbwire's accessibility service isn't on. " + A11yRouter.OFF);
            }
            if (enter) {
                if (adbReady()) sh("input keyevent KEYCODE_ENTER", 10000);
                else if (keyStandard("enter", 1, false) == null) throw new NeedsPower("Pressing Enter here");
            }
            return method == null ? "nothing" : method;
        }
    }

    /** Empties the focused field with key presses: select-all + delete, then deletes from the end. */
    private void clearByKeys(int currentLen) throws IOException {
        synchronized (uiLock) {
            sh("input keycombination KEYCODE_CTRL_LEFT KEYCODE_A; input keyevent KEYCODE_DEL", 10000);
            int n = Math.min(Math.max(currentLen + 5, 20), 300);
            StringBuilder dels = new StringBuilder();
            for (int i = 0; i < n; i++) dels.append(" KEYCODE_DEL");
            sh("input keyevent KEYCODE_MOVE_END; input keyevent" + dels, 60000);
        }
    }

    /** The notifications in the shade: adb's dump while Power mode's link is up (as in 1.0), else Thumbwire's listener. */
    public List<Map<String, Object>> notificationList() throws IOException {
        if (adbReady()) {
            try {
                return Parse.notifications(sh("dumpsys notification --noredact", 30000).out);
            } catch (IOException ignored) {
            }
        }
        IOException err = null;
        if (companion != null && companion.notificationsAvailable()) {
            try {
                JSONObject r = companion.notif("GET", "/notifications", null, 10000);
                if (r.optBoolean("ok")) return Parse.listenerNotifications(r.optJSONArray("notifications"));
                err = new IOException(NOTIF_OFF);
            } catch (Exception e) {
                err = io(e);
            }
        }
        if (err != null || !powerMode()) throw err != null ? err : new IOException(NOTIF_OFF);
        return Parse.notifications(sh("dumpsys notification --noredact", 30000).out);
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    public static String b64(byte[] d) { return Base64.encodeToString(d, Base64.NO_WRAP); }
}
