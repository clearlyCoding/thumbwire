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
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.phonebridge.app.WakeActivity;

/**
 * Phone operations used by the tools, through Thumbwire's accessibility service (or 1.0's helper
 * app while a phone still has it, see {@link A11yRouter}) and platform APIs. Thumbwire never uses
 * adb or Wireless debugging.
 */
public final class Device {
    public static class Locked extends IOException { Locked(String m) { super(m); } }

    static final String NOTIF_OFF = "Thumbwire's notification access is off. The user can turn it on in Settings (search for "
            + "'Notification access') › Thumbwire.";

    final Context ctx;
    /** Accessibility: Thumbwire's own service, or the 1.0 helper (see {@link A11yRouter}). */
    public final A11yApi companion;
    public final Object uiLock = new Object();
    public volatile UiTree.Screen last;
    public volatile float shotScale = 1f;
    private int[] size;
    private long readyUntil;
    private final Map<String, String> labels = new HashMap<>();
    private long labelsAt;

    public Device(Context ctx, A11yApi companion) {
        this.ctx = ctx;
        this.companion = companion;
    }

    /** Thumbwire's accessibility service (or the 1.0 helper) is available. */
    public boolean useCompanion() { return companion != null && companion.available(); }

    static IOException io(Exception e) {
        if (e instanceof IOException) return (IOException) e;
        return new IOException(e.getMessage() == null ? e.toString() : e.getMessage());
    }

    /** The error when the accessibility route failed, or the service is off. */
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
        try {
            android.graphics.Rect b = ((android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE))
                    .getMaximumWindowMetrics().getBounds();
            if (b.width() > 0 && b.height() > 0) return new int[]{b.width(), b.height()};
        } catch (Exception ignored) {
        }
        if (size == null) size = new int[]{1080, 2400};
        return size.clone();
    }

    // ------------------------------------------------------------------ state

    /** Screen and lock, where there is no Android to ask (tests); null in the app. */
    interface Lock { boolean awake(); boolean keyguard(); boolean secure(); }
    Lock lock;

    private boolean awake() { return lock != null ? lock.awake() : ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).isInteractive(); }

    /** The home screen's app, or null when it can't be told; a test puts its own in. */
    java.util.function.Supplier<String> homeApp = () -> {
        try {
            android.content.pm.ResolveInfo r = Device.this.ctx.getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            String p = r == null || r.activityInfo == null ? null : r.activityInfo.packageName;
            return "android".equals(p) ? null : p; // "android": no default chosen, Android would ask
        } catch (RuntimeException e) {
            return null;
        }
    };

    /** Whether the screen is on (not off or dozing). */
    public boolean isAwake() { return awake(); }

    private boolean keyguard() { return lock != null ? lock.keyguard() : ((KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE)).isKeyguardLocked(); }

    /**
     * Whether the phone is locked with a PIN, pattern or password (not a swipe-only lock): what
     * turns on locked-phone mode (see LockedMode).
     */
    public boolean secureLocked() {
        try {
            return keyguard() && deviceLocked();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean deviceLocked() { return lock != null ? lock.secure() : ((KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE)).isDeviceLocked(); }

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

    /** Shows Android's prompt for runtime permissions (asked when a tool first needs one). */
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

    /** Turns the screen on: a wake lock, then a brief wake screen. */
    @SuppressWarnings("deprecation")
    public void wake() throws IOException {
        if (awake()) return;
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

    static final String SYSTEM_UI = "com.android.systemui";
    /** How long the lock screen may take to slide away after Android calls the phone unlocked: up to 4.7 s seen on Android 15. */
    static long unlockMs = 5000;
    /** Counts the times Thumbwire took a lock screen away: what was in front before that no longer holds. */
    volatile int unlocks;

    /** Waits until the lock screen has really left the screen; a key pressed before that does nothing. */
    private void settleUnlocked() {
        unlocks++;
        long end = System.currentTimeMillis() + unlockMs;
        for (int clear = 0; clear < 3 && System.currentTimeMillis() < end; sleep(150)) clear = lockShows() ? 0 : clear + 1;
    }

    /** Whether the lock screen, or its way out, still covers the apps. */
    boolean lockShows() {
        try {
            return keyguard() || SYSTEM_UI.equals(foreground().get("package"));
        } catch (IOException e) {
            return false; // can't tell: no reason to wait
        }
    }

    public void ensureReady(boolean allowLocked) throws IOException {
        if (System.currentTimeMillis() < readyUntil) return;
        if (!awake()) {
            wake();
            sleep(500);
        }
        if (keyguard() && !allowLocked) {
            if (!deviceLocked()) {
                dismissInsecureKeyguard();
                if (!keyguard()) settleUnlocked();
            }
            if (keyguard())
                throw new Locked("The phone is locked (PIN/pattern/password). Ask the user to unlock it, or, only if they "
                        + "explicitly give you their PIN for this, call unlock with it.");
        }
        if (awake() && !keyguard()) readyUntil = System.currentTimeMillis() + 4000;
    }

    /** The app in front, from accessibility's window list. */
    public Map<String, String> foreground() throws IOException {
        if (!useCompanion()) throw noRoute(null);
        Map<String, String> m = new HashMap<>();
        try {
            JSONObject st = companion.req("GET", "/state", null, 5000);
            for (String k : new String[]{"package", "window", "system_window"})
                if (!st.optString(k).isEmpty()) m.put(k, st.optString(k));
        } catch (IOException e) {
            if (!String.valueOf(e.getMessage()).contains("no such endpoint")) throw e;
        }
        if (!m.containsKey("package")) {
            // 1.0's helper has no /state: the package of the window it reads.
            try {
                String pkg = UiTree.fromCompanion(companion.req("GET", "/tree", null, 10000), false).focusPkg;
                if (!pkg.isEmpty()) m.put("package", pkg);
            } catch (Exception e) {
                throw io(e);
            }
        }
        return m;
    }

    public String unlock(String pin) throws IOException {
        synchronized (uiLock) {
            readyUntil = 0;
            // Best effort: wake; a lock screen without a PIN is dismissed; otherwise bring up the
            // PIN screen and press the PIN's keys through accessibility.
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
            if (!keyguard()) {
                settleUnlocked();
                return "unlocked";
            }
            if (pin == null || pin.isEmpty()) return "the lock screen didn't go away; ask the user to unlock";
        }
        if (pin == null || pin.isEmpty()) return "the phone needs the user's PIN, pattern or fingerprint";
        if (!pin.matches("[0-9A-Za-z]{4,32}")) throw new IllegalArgumentException("PIN/password must be 4-32 letters or digits");
        JSONObject r = companion.req("POST", "/unlock_pin", obj("pin", pin), 30000);
        // Right after the screen turns off, the lock screen can take a moment to show its keypad.
        // When no key was pressed at all, nothing was entered, so trying again can't count as a
        // wrong PIN: wait and try up to twice more. Never retry once a key or Enter was pressed.
        // An app showing over the lock screen (the Clock app's alarm or expired timer) hides the lock
        // icon: ask Android to bring up the PIN screen over it, as the phone's own unlock would.
        for (int attempt = 1; attempt < 3 && safeToRetry(r); attempt++) {
            if (coveredLockScreen(r)) {
                startOwn(WakeActivity.class, true);
                sleep(1200);
            } else {
                sleep(800);
            }
            wake();
            if (!keyguard()) return "unlocked";
            r = companion.req("POST", "/unlock_pin", obj("pin", pin), 30000);
        }
        for (int i = 0; i < 25 && keyguard() && r.optBoolean("ok"); i++) sleep(200);
        if (!keyguard()) {
            settleUnlocked();
            return "unlocked";
        }
        if (!r.optBoolean("ok"))
            return "couldn't enter the PIN: " + r.optString("error") + ". Thumbwire unlocks by pressing the keypad's keys, "
                    + "which doesn't work on every phone; ask the user to unlock it.";
        return "still locked (wrong PIN, or a pattern/biometric is needed)";
    }

    /** Whether the PIN entry stopped because another app's screen is showing over the lock screen. */
    static boolean coveredLockScreen(JSONObject r) {
        return r != null && r.optBoolean("occluded") && r.optInt("pressed", -1) == 0;
    }

    /** Whether a failed PIN entry pressed nothing at all (so another try can't count as a wrong PIN). */
    static boolean safeToRetry(JSONObject r) {
        return r != null && !r.optBoolean("ok") && r.has("pressed") && r.optInt("pressed", -1) == 0;
    }

    // ------------------------------------------------------------------ apps (PackageManager)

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
                {"x", "com.twitter.android"}, {"twitter", "com.twitter.android"}, {"claude", "com.anthropic.claude"}, {"chatgpt", "com.openai.chatgpt"},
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

    /**
     * How long Android gets to visibly start an app (its window or starting screen coming up, or
     * the screen leaving the app in front) before Thumbwire opens it the way a person would.
     * Launching is Thumbwire's job and must show at once; loading is the app's own business.
     */
    /**
     * How long open_app waits for a sign that Android is starting the app before it opens it from
     * the home screen instead. A cold start can take Android 1.3 to 2.1 s before the old screen
     * changes (measured on the test emulator, Dec 24); with half a second most cold starts were
     * taken for blocked launches and the home screen route interrupted them.
     */
    static final long LAUNCH_MOTION_MS = 3000;
    /** Test hook (TestControlReceiver, shell only): skip the direct launch, to exercise the visible route. */
    public static volatile boolean testSkipDirectLaunch;
    /** Claude's call card (set by Tools): cleared before launch() taps an icon, which is never tapped through it. */
    CallCard callCard;
    /** Why the last visible route stopped short, for the reply (null when it tapped the icon). */
    private String routeNote;

    public Map<String, Object> launch(String pkg) throws IOException {
        return launch(pkg, false);
    }

    /** visibleFallback: if nothing shows within LAUNCH_MOTION_MS, open the app from the home screen or app drawer. */
    public Map<String, Object> launch(String pkg, boolean visibleFallback) throws IOException {
        synchronized (uiLock) {
            Intent li = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (li == null || li.getComponent() == null) throw new IOException(pkg + " has no screen that can be opened");
            JSONObject spec = obj("component", li.getComponent().flattenToString(), "action", Intent.ACTION_MAIN,
                    "category", Intent.CATEGORY_LAUNCHER, "flags", 0x10200000);
            if (!useCompanion() && directRoute.getAsBoolean()) {
                // Thumbwire Lite (no accessibility service): start it directly, or post a tap-to-open notice.
                // Thumbwire can't see which app is in front, so it can't confirm the launch or tap the icon.
                dev.phonebridge.app.Notify.Opened how = startDirect(spec, label(pkg));
                Map<String, Object> m = new HashMap<>();
                m.put("opened", null);
                m.put("foreground", null);
                m.put("via", "launch");
                m.put("direct", how);
                m.put("tried_visible", false);
                return m;
            }
            String before = foreground().get("package");
            boolean direct = !(visibleFallback && testSkipDirectLaunch);
            boolean beforeRemembered = false;
            if (visibleFallback && direct) {
                try {
                    beforeRemembered = companion.req("GET", "/state", null, 1000).optBoolean("package_remembered");
                } catch (IOException ignored) {
                }
            }
            long t0 = System.currentTimeMillis();
            if (direct) startActivity(spec);
            String via = "launch";
            routeNote = null;
            boolean tried = false;
            if (visibleFallback && !pkg.equals(before) && (!direct || !launchMoved(pkg, before, beforeRemembered, t0, t0 + LAUNCH_MOTION_MS))) {
                tried = true;
                String r = openLikeAPerson(pkg);
                if (r != null) via = r;
            }
            // After the visible route the home screen is in front on purpose: wait from there.
            String from = via.equals("launch") ? before : foreground().get("package");
            String fg = waitForApp(pkg, from, via.equals("launch") ? 6000 : 8000);
            if (!pkg.equals(fg) && (tried || java.util.Objects.equals(fg, before))) {
                // Nothing came up (a slow start, or Android dropped the request): ask once more; it
                // only brings the app forward. The credit then goes to that, not the visible route.
                startActivity(spec);
                fg = waitForApp(pkg, fg, 8000);
                if (pkg.equals(fg) && !via.equals("launch")) {
                    routeNote = "tapping its icon on the " + via + " didn't open it";
                    via = "launch";
                }
            }
            Map<String, Object> m = new HashMap<>();
            m.put("opened", pkg.equals(fg));
            m.put("foreground", fg);
            m.put("via", via);
            m.put("tried_visible", tried);
            if (routeNote != null) m.put("route_note", routeNote);
            return m;
        }
    }

    /**
     * True as soon as the launch shows: a window of pkg came up, or the app that was in front left
     * the screen (the new app's starting screen replaces it). Watches Thumbwire's own window events
     * and the app in front, cheaply, until `until`. Where neither can be read (1.0's helper), it
     * can't tell, so it reports a launch rather than taking the visible route for nothing.
     */
    private boolean launchMoved(String pkg, String before, boolean beforeRemembered, long since, long until) {
        String own = ctx.getPackageName(), was = before == null ? "" : before;
        while (true) {
            boolean measured = false;
            try {
                JSONArray ev = companion.req("GET", "/events?since=" + since, null, 1000).optJSONArray("events");
                measured = true;
                if (ev != null) for (int i = 0; i < ev.length(); i++) {
                    JSONObject e = ev.optJSONObject(i);
                    if (e != null && "window".equals(e.optString("type")) && pkg.equals(e.optString("package"))) return true;
                }
            } catch (IOException ignored) {
            }
            try {
                // /state only: the full-tree fallback in foreground() is far too slow for this.
                JSONObject st = companion.req("GET", "/state", null, 1000);
                measured = true;
                if (launchShows(pkg, was, beforeRemembered, own, st)) return true;
            } catch (IOException ignored) {
            }
            if (!measured) return true;
            if (System.currentTimeMillis() >= until) return false;
            sleep(50);
        }
    }

    /**
     * From one /state answer: the launch shows when pkg is in front, or the app that was in front
     * left. A window that goes blank counts as leaving (its app then comes only from memory, which
     * would otherwise keep naming the home screen while the new app starts), but only when the
     * window in front was read from its content before the launch: a page that hides its content
     * (the Wi-Fi page) is remembered from the start, so being remembered tells nothing there.
     */
    static boolean launchShows(String pkg, String was, boolean wasRemembered, String own, JSONObject state) {
        String fg = state == null ? "" : state.optString("package", "");
        if (pkg.equals(fg)) return true;
        if (!wasRemembered && state != null && state.optBoolean("package_remembered")) fg = "";
        return !fg.equals(was) && !fg.equals(own);
    }

    private boolean inFront(String pkg) {
        try {
            return pkg.equals(foreground().get("package"));
        } catch (IOException e) {
            return false;
        }
    }

    /** The names a launcher may show for pkg: its launcher entry's label and the app's own. */
    private List<String> launcherLabels(String pkg) {
        List<String> out = new ArrayList<>();
        PackageManager pm = ctx.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg);
        for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
            String l = String.valueOf(ri.loadLabel(pm)).trim();
            if (!l.isEmpty() && !out.contains(l)) out.add(l);
        }
        String app = label(pkg);
        if (app != null && !app.trim().isEmpty() && !out.contains(app.trim())) out.add(app.trim());
        return out;
    }

    private static boolean labelMatches(UiTree.Element e, List<String> names) {
        for (String t : new String[]{e.text, e.desc}) {
            if (t == null) continue;
            String x = t.trim();
            for (String n : names) if (x.equalsIgnoreCase(n)) return true;
        }
        return false;
    }

    /**
     * Opens pkg the way a person would, so the user sees it happening: Home, its icon there if it
     * has one, otherwise the app drawer (Android's own "all apps" action where the launcher offers
     * it, else a swipe up), paging through it until the icon shows, then a tap on the icon. Stops
     * as soon as the app is in front (the first launch may have got there). Returns "home screen"
     * or "app drawer", or null when it couldn't get to the icon.
     */
    private String openLikeAPerson(String pkg) throws IOException {
        List<String> names = launcherLabels(pkg);
        if (names.isEmpty() || inFront(pkg)) return null;
        key("home", 1, false);
        sleep(700);
        if (inFront(pkg)) return null;
        if (callCard != null) callCard.clear(); // leaving the call for the home screen is what brings its card up
        UiTree.Screen home = dumpUi(false);
        UiTree.Element icon = findIcon(home, names);
        if (icon != null) {
            if (underCallCard(icon.cx(), icon.cy())) return null;
            tap(icon.cx(), icon.cy());
            return "home screen";
        }
        String homeSig = signature(home);
        UiTree.Screen scr = null;
        try {
            if (a11yKey("all_apps", 1) != null) {
                sleep(900);
                scr = dumpUi(false);
                if (signature(scr).equals(homeSig)) scr = null; // nothing opened
            }
        } catch (IOException ignored) {
            // this launcher doesn't offer the action
        }
        if (scr == null) {
            int[] size = displaySize();
            if (underCallCard(size[0] / 2, (int) (size[1] * 0.75))) return null;
            swipe(size[0] / 2, (int) (size[1] * 0.75), size[0] / 2, (int) (size[1] * 0.25), 250);
            sleep(900);
            scr = dumpUi(false);
            if (signature(scr).equals(homeSig)) {
                routeNote = "the app drawer didn't open";
                return null;
            }
        }
        for (int page = 0; page < 15; page++) {
            if (page > 0) {
                if (inFront(pkg)) return null;
                scr = dumpUi(false);
            }
            UiTree.Element hit = findIcon(scr, names);
            if (hit != null) {
                if (underCallCard(hit.cx(), hit.cy())) return null;
                tap(hit.cx(), hit.cy());
                return "app drawer";
            }
            UiTree.Element list = null; // the biggest scrollable area: the app list, not a row of suggestions
            for (UiTree.Element e : scr.elements)
                if (e.flags.contains("scroll") && !e.nodeId.isEmpty() && !"workspace".equals(e.rid)
                        && (list == null || area(e.b) > area(list.b))) list = e;
            if (list == null) {
                routeNote = "its icon isn't in the app drawer";
                return null;
            }
            JSONObject r = companion.req("POST", "/action", obj("node", list.nodeId, "action", "scroll_forward"), 5000);
            if (!r.optBoolean("ok")) { // the end of the list
                routeNote = "its icon isn't in the app drawer";
                return null;
            }
            sleep(450);
        }
        routeNote = "its icon isn't in the app drawer";
        return null;
    }

    private boolean underCallCard(int x, int y) {
        if (callCard == null || !callCard.covers(x, y)) return false;
        routeNote = "the " + callCard.whose() + " call card is in the way and wouldn't move aside";
        return true;
    }

    private static UiTree.Element findIcon(UiTree.Screen scr, List<String> names) {
        for (UiTree.Element e : scr.elements)
            if (labelMatches(e, names) && e.b != null && e.b[3] > e.b[1] && e.b[2] > e.b[0]) return e;
        return null;
    }

    private static String signature(UiTree.Screen scr) {
        StringBuilder b = new StringBuilder();
        for (UiTree.Element e : scr.elements) b.append(e.text).append('|').append(e.desc).append(';');
        return b.toString();
    }

    private static long area(int[] b) {
        return b == null ? 0 : (long) Math.max(0, b[2] - b[0]) * Math.max(0, b[3] - b[1]);
    }

    /**
     * Waits for pkg in front. Stops early when another app settled in front instead (an app can
     * open on a screen from another package, such as Settings' search).
     */
    private String waitForApp(String pkg, String before, long ms) throws IOException {
        long end = System.currentTimeMillis() + ms;
        String fg = null, prev = null;
        while (System.currentTimeMillis() < end) {
            fg = foreground().get("package");
            if (pkg.equals(fg)) break;
            if (fg != null && !fg.equals(before) && fg.equals(prev)) break;
            prev = fg;
            sleep(600);
        }
        return fg;
    }

    /** Starts an activity from Thumbwire itself; Android allows that from the background while its accessibility service is on. */
    public void startActivity(JSONObject spec) throws IOException {
        startActivity(spec, "it");
    }

    /** As startActivity; without accessibility it returns how it went (else null). what names it for a tap-to-open notice. */
    public dev.phonebridge.app.Notify.Opened startActivity(JSONObject spec, String what) throws IOException {
        mayGoOn();
        if (!useCompanion()) {
            if (!directRoute.getAsBoolean())
                throw new IOException("Opening apps and screens needs Thumbwire's accessibility service. " + A11yRouter.OFF);
            return startDirect(spec, what);
        }
        JSONObject r = companion.req("POST", "/start", spec, 15000);
        if (!r.optBoolean("ok")) throw new IOException(r.optString("error", "Android didn't start it"));
        return null;
    }

    /**
     * Whether apps may be opened without the accessibility service (Thumbwire Lite). In the full
     * app, a missing accessibility service is an error that says how to turn it back on. Set by
     * Tools from its Flavor.
     */
    public volatile java.util.function.BooleanSupplier directRoute = () -> false;

    /**
     * Without the accessibility service (Thumbwire Lite, or the full app with it off): Thumbwire starts
     * the activity itself. Android lets a background app do that only in some cases (Thumbwire is on
     * screen, or holds "Display over other apps"). Otherwise it posts a notice the user taps to open it.
     */
    dev.phonebridge.app.Notify.Opened startDirect(JSONObject spec, String what) throws IOException {
        try {
            Intent i = Intents.forActivity(Intents.build(spec), spec);
            return dev.phonebridge.app.Notify.open(ctx, i, what);
        } catch (JSONException e) {
            throw new IOException("Bad intent: " + e.getMessage());
        } catch (android.content.ActivityNotFoundException e) {
            throw new IOException("No app handles that (" + e.getMessage() + ")");
        } catch (SecurityException | IllegalStateException e) {
            throw new IOException("Android didn't let Thumbwire open it from the background: " + e.getMessage());
        }
    }

    /** open_intent: activities through the accessibility service; broadcasts and services from Thumbwire. */
    public String sendIntent(String kind, JSONObject spec) throws Exception {
        if (kind.equals("start")) {
            startActivity(spec);
            return "Started.";
        }
        Intent i = Intents.build(spec);
        Step s = Step.begin("intent");
        if (kind.equals("broadcast")) {
            ctx.sendBroadcast(i);
            s.done();
            return "Broadcast sent.";
        }
        ComponentName cn = ctx.startForegroundService(i);
        s.done();
        if (cn == null) throw new IOException("no such service");
        return "Started service " + cn.flattenToShortString() + ".";
    }

    /** A media button press for the current media session (no permission needed). */
    public void mediaKey(int code) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        long t = SystemClock.uptimeMillis();
        Step s = Step.begin("media key");
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
        s.done();
    }

    // ------------------------------------------------------------------ perception

    /** How often to look again at a page that shows no content. */
    static final long HIDDEN_RECHECK_MS = 500;
    /**
     * How long a page must keep showing no content before it counts as hidden. A page that hides
     * itself is refused the same way every time; an app still opening gets its content within
     * this time, so a slow start isn't taken for a hidden page.
     */
    static final long HIDDEN_CONFIRM_MS = 1500;

    /** True when the same window has shown no content since {@code sinceMs} for long enough. */
    static boolean hiddenConfirmed(long sinceMs, long nowMs) {
        return sinceMs >= 0 && nowMs - sinceMs >= HIDDEN_CONFIRM_MS;
    }

    public UiTree.Screen dumpUi(boolean includeSystem) throws IOException {
        synchronized (uiLock) {
            if (!useCompanion()) throw noRoute(null);
            UiTree.Screen scr = null;
            String hidden = null;
            long hiddenSince = -1;
            boolean confirmed = false;
            int failures = 0, emptyLooks = 0;
            // An app that is still opening shows no elements for a moment: look again briefly
            // before reporting an empty screen. A window that keeps showing no content for
            // HIDDEN_CONFIRM_MS is a page hiding itself from Thumbwire: report it as hidden
            // instead of waiting for content that never comes.
            for (int attempt = 0; attempt < 8; attempt++) {
                if (attempt > 0) sleep(hidden != null ? HIDDEN_RECHECK_MS : 700);
                try {
                    scr = UiTree.fromCompanion(companion.req("GET", "/tree", null, 10000), includeSystem);
                } catch (Exception e) {
                    companion.forget();
                    if (++failures == 3) throw io(e);
                    continue;
                }
                String h = scr.hiddenWindow;
                if (!h.isEmpty()) {
                    long now = SystemClock.uptimeMillis();
                    if (!h.equals(hidden)) { hidden = h; hiddenSince = now; }
                    else if (hiddenConfirmed(hiddenSince, now)) { confirmed = true; break; }
                    continue;
                }
                hidden = null;
                if (!scr.elements.isEmpty() || ++emptyLooks == 3) break;
            }
            if (scr != null && !confirmed) scr.hiddenWindow = "";
            if (scr == null) throw new IOException("could not read the screen");
            if (scr.focusPkg.isEmpty()) {
                String fg = foreground().get("package");
                if (fg != null) scr.focusPkg = fg;
            }
            if (hideCodeBoxes.getAsBoolean()) CodeBoxes.hide(scr);
            if (guard != null) scr = guard.filter(scr);
            last = scr;
            return scr;
        }
    }

    /** What keeps the apps the user blocked out of reach; Tools sets it. */
    interface Guard {
        UiTree.Screen filter(UiTree.Screen scr);
        /** Before strokes, and before a control is pressed through its own action: throws {@link Refused} to stop them. */
        void touch(JSONArray strokes) throws IOException;
        void press(UiTree.Element e) throws IOException;
    }

    /** Not done, because of the user's own settings. */
    static final class Refused extends IOException { Refused(String m) { super(m); } }

    volatile Guard guard;

    /** The screen at this moment, read once, without making it the last one read. */
    UiTree.Screen look() throws IOException {
        synchronized (uiLock) {
            for (int attempt = 0; ; attempt++) {
                try {
                    UiTree.Screen scr = UiTree.fromCompanion(companion.req("GET", "/tree", null, 10000), true);
                    if (scr.focusPkg.isEmpty()) {
                        String fg = foreground().get("package");
                        if (fg != null) scr.focusPkg = fg;
                    }
                    return guard == null ? scr : guard.filter(scr);
                } catch (Exception e) {
                    if (attempt == 1) throw io(e);
                    sleep(300);
                }
            }
        }
    }

    /** Whether one-time codes are hidden from Claude; Tools sets it from the user's privacy options. */
    volatile java.util.function.BooleanSupplier hideCodeBoxes = () -> true;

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
            if (!useCompanion()) throw noRoute(null);
            boolean draw = (marks != null && !marks.isEmpty()) || grid || (boxes != null && !boxes.isEmpty());
            IOException err = null;
            // Android allows about one accessibility screenshot a second: a second try covers that.
            for (int attempt = 0; attempt < 2; attempt++) {
                if (attempt > 0) sleep(1100);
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
            throw err;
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

    /** Set when a touch may or may not have landed; the tool's reply says so (see takeTouchNote). */
    private final ThreadLocal<String> touchNote = new ThreadLocal<>();

    public String takeTouchNote() {
        String n = touchNote.get();
        touchNote.remove();
        return n;
    }

    /** Runs strokes through accessibility, or throws. */
    private void touch(JSONArray strokes, String what) throws IOException {
        if (!useCompanion()) throw noRoute(null);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) sleep(400);
            String outcome;
            try {
                outcome = gesture(strokes);
            } catch (Exception e) {
                throw io(e);
            }
            if (outcome.equals("completed")) return;
            if (!outcome.equals("not_dispatched")) {
                // Cancelled or no answer: it may have landed. Never repeat it blindly (a second tap
                // could send something twice); say so and let the screen tell.
                touchNote.set("(Android reported the " + what + " as interrupted, usually because the screen changed during it, "
                        + "so it may or may not have landed. Check the screen before trying again.)");
                return;
            }
            // not_dispatched: nothing reached the screen, so trying once more is safe.
        }
        throw new IOException("Android didn't accept the " + what + " (the screen may be off or locked)");
    }

    public void tap(int x, int y) throws IOException {
        synchronized (uiLock) {
            touch(new JSONArray().put(stroke(at(x, y), 60, 0)), "tap");
        }
    }

    public void longPress(int x, int y, int ms) throws IOException {
        synchronized (uiLock) {
            touch(new JSONArray().put(stroke(at(x, y), ms, 0)), "long press");
        }
    }

    /**
     * Clicks or holds a control through its own accessibility action instead of a touch, once.
     * True when the app took it (or may have: the reply then says so), false when nothing was pressed.
     */
    boolean press(UiTree.Element e, boolean hold) throws IOException {
        synchronized (uiLock) {
            if (!useCompanion()) throw noRoute(null);
            if (guard != null) guard.press(e);
            JSONObject r = companion.req("POST", "/action", obj("node", e.nodeId, "action", hold ? "press_hold" : "press",
                    "class", e.cls, "at", new JSONArray().put(e.cx()).put(e.cy())), 20000);
            if (r.optBoolean("ok")) return true;
            if (!r.optBoolean("late")) return false;
            touchNote.set("(The app didn't answer in time, so the " + (hold ? "long press" : "tap") + " may or may not have landed. "
                    + "Check the screen before trying again.)");
            return true;
        }
    }

    public void doubleTap(int x, int y) throws IOException {
        synchronized (uiLock) {
            touch(new JSONArray().put(stroke(at(x, y), 40, 0)).put(stroke(at(x, y), 40, 140)), "double tap");
        }
    }

    public void swipe(int x1, int y1, int x2, int y2, int ms) throws IOException {
        synchronized (uiLock) {
            JSONArray pts = new JSONArray().put(new JSONArray().put(x1).put(y1)).put(new JSONArray().put(x2).put(y2));
            touch(new JSONArray().put(stroke(pts, ms, 0)), "swipe");
        }
    }

    /** One finger along the points (moving at one speed), for {@link Floating}'s drag. */
    void stroke(JSONArray points, int ms) throws IOException {
        synchronized (uiLock) {
            touch(new JSONArray().put(stroke(points, ms, 0)), "drag");
        }
    }

    /** "completed", "not_dispatched", or "cancelled" / "timeout" / "unknown" (it may have landed). */
    public String gesture(JSONArray strokes) throws Exception {
        if (!useCompanion()) throw new IOException("Gestures need Thumbwire's accessibility service. " + A11yRouter.OFF);
        if (guard != null) guard.touch(strokes);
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

    /** Keys pressed through accessibility: global actions and editing keys on the focused field. */
    static final Set<String> A11Y_KEYS = new HashSet<>(Arrays.asList("back", "home", "recents", "app_switch", "notifications", "all_apps",
            "quick_settings", "collapse", "lock", "sleep", "power_menu", "screenshot", "enter", "delete", "backspace",
            "forward_delete", "copy", "paste", "cut", "select_all", "move_home", "move_end", "left", "right", "space"));

    public String key(String name, int times, boolean longPress) throws IOException {
        String n = name.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        synchronized (uiLock) {
            if (n.equals("lock") || n.equals("sleep") || n.equals("power")) readyUntil = 0;
            String r = keyStandard(n, Math.max(1, Math.min(times, 50)), longPress);
            if (r != null) return r;
            throw new IOException("Android doesn't let apps press the " + name + " key. Tap the on-screen control for it instead "
                    + "(read the screen), or use another tool: device_setting for brightness and the like, media for playback.");
        }
    }

    /** A key through accessibility or a platform API; null when Android offers apps no way to press this one. */
    private String keyStandard(String n, int times, boolean longPress) throws IOException {
        mayGoOn();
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
                    for (int i = 0; i < (n.equals("mute") ? 1 : times); i++) {
                        Step s = Step.begin("volume");
                        am.adjustSuggestedStreamVolume(dir, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI);
                        s.done();
                    }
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
        return a11yKey(n, times, "");
    }

    /** app: press it only in this app; empty for the one with the focus. */
    private String a11yKey(String n, int times, String app) throws IOException {
        if (!useCompanion()) throw noRoute(null);
        mayGoOn();
        JSONObject r;
        try {
            r = companion.req("POST", "/key", obj("key", n, "times", times, "app", app), 15000);
        } catch (IOException e) {
            if (!String.valueOf(e.getMessage()).contains("no such endpoint")) throw e;
            return helperGlobal(n, times); // 1.0's helper: global actions only
        }
        if (r.optBoolean("ok")) return r.optString("note", "");
        if (r.optBoolean("unsupported")) return null;
        throw new IOException(r.optString("error", "the " + n + " key failed"));
    }

    /** 1.0's helper app has no /key, only global actions; null for keys it can't press. */
    private String helperGlobal(String n, int times) throws IOException {
        String action;
        switch (n) {
            case "back": case "home": case "recents": case "notifications": case "quick_settings": case "screenshot":
                action = n;
                break;
            case "app_switch": action = "recents"; break;
            case "power_menu": action = "power_dialog"; break;
            case "lock": case "sleep": action = "lock_screen"; break;
            default: return null;
        }
        for (int i = 0; i < times; i++) {
            JSONObject r = companion.req("POST", "/global", obj("action", action), 5000);
            if (!r.optBoolean("ok")) throw new IOException(r.optString("error", "Android didn't do " + n));
            if (times > 1) sleep(250);
        }
        return "";
    }

    public boolean keyboardShown() throws IOException {
        if (!useCompanion()) throw noRoute(null);
        try {
            return companion.req("GET", "/state", null, 5000).optBoolean("keyboard");
        } catch (IOException e) {
            if (!String.valueOf(e.getMessage()).contains("no such endpoint")) throw e;
            return last != null && last.keyboard != null; // 1.0's helper: what the last screen read showed
        }
    }

    /**
     * Types into the focused field. replace=true swaps the field's content for the text (an empty
     * text clears it); replace=false adds it after what the field holds.
     */
    public String typeText(String text, boolean enter, boolean replace) throws IOException {
        return typeText(text, enter, replace, null);
    }

    /** bounds: the target field's screen bounds {left, top, right, bottom}, or null for the focused field. */
    public String typeText(String text, boolean enter, boolean replace, int[] bounds) throws IOException {
        return typeText(text, enter, replace, bounds, true);
    }

    /** retry false: for a field that can go away as it is filled, when a second try could land in the next page's field. */
    String typeText(String text, boolean enter, boolean replace, int[] bounds, boolean retry) throws IOException {
        synchronized (uiLock) {
            String method = null;
            boolean right = true; // the whole text is in the field, as far as can be told
            String app = "";
            if (replace || !text.isEmpty()) {
                if (!useCompanion()) throw noRoute(null);
                IOException err = null;
                // A field that is still appearing can refuse the text for a moment: one more try, but
                // only when nothing can have been typed. Retrying after a timeout or a paste that may
                // have worked put the text in twice.
                for (int attempt = 0; attempt < (retry ? 2 : 1) && method == null; attempt++) {
                    if (attempt > 0) sleep(500);
                    try {
                        JSONObject body = obj("text", text, "mode", replace ? "replace" : "append");
                        if (bounds != null) body.put("bounds", new org.json.JSONArray().put(bounds[0]).put(bounds[1]).put(bounds[2]).put(bounds[3]));
                        mayGoOn();
                        JSONObject r = companion.req("POST", "/type", body, 15000);
                        if (r.optBoolean("ok")) {
                            app = r.optString("app", "");
                            method = r.optString("method", "accessibility") + (r.optBoolean("went_on") ? WENT_ON : r.optBoolean("unseen") ? UNSEEN
                                    : r.has("fits") ? " (ONLY THE FIRST " + r.optInt("fits") + " of " + r.optInt("of") + CUT : "");
                            right = right(method);
                        }
                        else {
                            String why = r.optString("error", "the field refused the text");
                            err = new IOException(why);
                            boolean nothingTyped = why.startsWith("no focused text field") || (replace && why.contains("refused both"));
                            if (!nothingTyped) break;
                        }
                    } catch (Exception e) {
                        err = io(e);
                        break;
                    }
                }
                if (method == null) throw err;
            }
            // Not when the app went on by itself: Enter would press something on the next page. Nor when
            // the text may be missing or cut: Enter would send an empty line, or the wrong one.
            typedIn = app;
            if (enter && right) enterIn(app, method != null && !text.isEmpty());
            return method == null ? "nothing" : method;
        }
    }

    /** The app that last got text from typeText; empty when it didn't say. */
    private String typedIn = "";

    private void enterIn(String app, boolean typed) throws IOException {
        String why = null;
        try {
            if (a11yKey("enter", 1, app) == null) why = "this field has no Enter action";
        } catch (IOException e) {
            why = e.getMessage();
        }
        if (why != null) throw new IOException(enterFailed(typed, why));
    }

    /** Enter after typeText calls without it: goes only to the app that got the text. */
    void enterAfterTyping() throws IOException {
        synchronized (uiLock) {
            enterIn(typedIn, false);
        }
    }

    /** Ends what typeText returns when the field took a paste but doesn't show the text. */
    static final String UNSEEN = " (NOT SEEN in the field afterwards: check on the screen whether it is there before typing again or sending)";

    /** Ends what typeText returns when the field keeps only the start of the text. */
    static final String CUT = " characters fit: the field takes no more)";

    /** Why nothing was pasted: Android gives the clipboard only to the app in front. */
    public static final String AWAY = "the app with this text box isn't in front, so nothing was typed. Tap the text box, then type again";

    /** Whether typeText's answer says that the whole text is in the field, so that Enter may follow. */
    static boolean right(String method) {
        return !method.endsWith(WENT_ON) && !method.endsWith(UNSEEN) && !method.endsWith(CUT);
    }

    /** Ends what typeText returns when the field was gone after it took the text; then Enter isn't pressed. */
    static final String WENT_ON = ", and the app went on by itself";

    /** Text that went in must not look like text that didn't: Claude would type it a second time. */
    static String enterFailed(boolean typed, String why) {
        return (typed ? "The text was typed, so don't type it again. Only Enter failed: " : "Enter failed: ") + why
                + ". Read the screen, then use press_key enter or tap the send or search button.";
    }

    /** The notifications in the shade, from Thumbwire's notification listener (or 1.0's helper). */
    public List<Map<String, Object>> notificationList() throws IOException {
        if (companion == null || !companion.notificationsAvailable()) throw new IOException(NOTIF_OFF);
        JSONObject r;
        try {
            r = companion.notif("GET", "/notifications", null, 10000);
        } catch (Exception e) {
            throw io(e);
        }
        if (!r.optBoolean("ok")) throw new IOException(NOTIF_OFF);
        return Parse.listenerNotifications(r.optJSONArray("notifications"));
    }

    /** Set while a call runs on this thread: throws once the user has paused Thumbwire. */
    static final ThreadLocal<Runnable> halt = new ThreadLocal<>();

    /** What stops a call the user has paused. An Error, so that no "that step failed, try another way" on its path can catch it and go on. */
    public static final class Stopped extends Error {
        Stopped() { super("paused on the phone"); }
    }

    /** Asked before every step that does something: throws {@link Stopped} when the user has paused Thumbwire since this call began. */
    public static void mayGoOn() {
        Runnable h = halt.get();
        if (h != null) h.run();
    }

    /** For a step that is done on another thread: whether this thread's call has been paused by then. */
    public static java.util.function.BooleanSupplier pauseCheck() {
        Runnable h = halt.get();
        return () -> {
            try {
                if (h != null) h.run();
                return false;
            } catch (Stopped e) {
                return true;
            }
        };
    }

    public static void sleep(long ms) {
        long end = System.nanoTime() + ms * 1_000_000;
        boolean inCall = halt.get() != null;
        do {
            mayGoOn();
            long left = (end - System.nanoTime()) / 1_000_000;
            try {
                Thread.sleep(Math.max(0, inCall ? Math.min(left, 100) : left));
            } catch (InterruptedException ignored) {
                if (!inCall) return;
            }
        } while (inCall && System.nanoTime() < end);
        mayGoOn();
    }

    public static String b64(byte[] d) { return Base64.encodeToString(d, Base64.NO_WRAP); }
}
