package dev.phonebridge.app.a11y;

import dev.phonebridge.app.bridge.Step;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thumbwire's accessibility service: the screen tree, gestures, typing, screenshots and global
 * actions, called in-process through {@link InAppA11y}. All logic lives here and in {@link Api}.
 */
public class ThumbwireA11yService extends AccessibilityService {
    /** Which app each window belongs to, for pages that hide their content (see WindowOwners). */
    final WindowOwners owners = new WindowOwners();
    static final String TAG = "Thumbwire";
    static volatile ThumbwireA11yService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<JSONObject> events = new ArrayDeque<>();
    private volatile Boolean torchOn = null;
    private CameraManager.TorchCallback torchCallback;
    /** The line at the top of the screen that says what Claude is doing. */
    final NowStrip strip = new NowStrip(this);
    /** Setup's bubble that says what to tap next. */
    final Guide guide = new Guide(this);
    private BroadcastReceiver screenOff;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        // The line never outlives the screen going off, so it can't be there on the lock screen
        // with a name or an address in it.
        screenOff = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                strip.hideNow();
                guide.stopNow();
            }
        };
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        try {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            torchCallback = new CameraManager.TorchCallback() {
                @Override
                public void onTorchModeChanged(String cameraId, boolean enabled) {
                    torchOn = enabled;
                }
            };
            cm.registerTorchCallback(torchCallback, main);
        } catch (Throwable t) {
            Log.w(TAG, "torch callback", t);
        }
        Log.i(TAG, "accessibility service connected");
        // Android reconnects this service after a reboot even where the phone maker delays or blocks
        // boot broadcasts for sideloaded apps, so it also starts the bridge (unless the user stopped it).
        try {
            SharedPreferences p = getSharedPreferences("bridge", MODE_PRIVATE);
            if (p.getBoolean("setup_done", false) && p.getBoolean("autostart", true) && !p.getBoolean("user_stopped", false)
                    && dev.phonebridge.app.Bridge.peek() == null)
                dev.phonebridge.app.BridgeService.start(this, dev.phonebridge.app.BridgeService.ACTION_START);
        } catch (Exception e) {
            Log.w(TAG, "start bridge: " + e);
        }
        comeBack();
    }

    /**
     * The person has just turned the switch on from Thumbwire's setup: back to Thumbwire, so they don't
     * have to find the way. Android lets an accessibility service open its app from the background; where
     * a phone doesn't, a line at the top says to go back. Only after setup's own button (SetupFlow.comeBack),
     * never when Android starts the service by itself.
     */
    private void comeBack() {
        SharedPreferences p = getSharedPreferences("bridge", MODE_PRIVATE);
        long sent = p.getLong("await_switch", 0);
        if (sent == 0) return;
        p.edit().remove("await_switch").apply();
        if (!dev.phonebridge.app.bridge.SetupFlow.comeBack(sent, System.currentTimeMillis())) return;
        long from = android.os.SystemClock.elapsedRealtime();
        main.postDelayed(() -> { // a moment, so the switch is seen turning on
            try {
                startActivity(new Intent(this, dev.phonebridge.app.MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } catch (RuntimeException e) {
                Log.w(TAG, "back to setup: " + e);
            }
        }, 500);
        main.postDelayed(() -> {
            // Not whether it's in front now: by then it has opened Android's battery question over itself, with its own line.
            if (instance == this && dev.phonebridge.app.MainActivity.shownAt < from)
                guide.top("Thumbwire is on", "Go back to the Thumbwire app", 15_000);
        }, 2500);
    }

    // We subscribe to every event type (typeAllMask) on purpose: Android keeps the service's
    // node cache up to date only for events it delivers, so filtering in the XML would make
    // the tree stale (e.g. a text field still showing its old text after typing).
    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        if (e.getPackageName() != null) owners.seen(e.getWindowId(), e.getPackageName().toString());
        int type = e.getEventType();
        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED && guide.active()) guide.moved();
        // The event can come a moment after the move, so go by the time it carries.
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED && (e.getWindowChanges() & AccessibilityEvent.WINDOWS_CHANGE_FOCUSED) != 0)
            focusMovedAt = System.currentTimeMillis() - Math.max(0, android.os.SystemClock.uptimeMillis() - e.getEventTime());
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) return;
        try {
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("type", type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ? "window" : "toast_or_notification");
            o.put("package", String.valueOf(e.getPackageName()));
            o.put("class", String.valueOf(e.getClassName()));
            List<CharSequence> texts = e.getText();
            if (texts != null && !texts.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (CharSequence cs : texts) if (cs != null) arr.put(cs.toString());
                o.put("text", arr);
            }
            synchronized (events) {
                events.addLast(o);
                while (events.size() > 300) events.removeFirst();
            }
        } catch (JSONException ignored) {
        }
    }

    JSONArray eventsSince(long since) {
        JSONArray out = new JSONArray();
        synchronized (events) {
            for (JSONObject o : events) if (o.optLong("t") >= since) out.put(o);
        }
        return out;
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    /** The windows on the screen, without Thumbwire's own status line and setup guide: they're no app and cover nothing. */
    @Override
    public List<AccessibilityWindowInfo> getWindows() {
        List<AccessibilityWindowInfo> all = super.getWindows();
        if (all == null) return new ArrayList<>();
        List<AccessibilityWindowInfo> out = new ArrayList<>(all.size());
        for (AccessibilityWindowInfo w : all) if (!NowStrip.isMine(w.getType(), w.getTitle()) && !Guide.isMine(w.getType(), w.getTitle())) out.add(w);
        return out;
    }

    private void shutdown() {
        strip.hideNow();
        guide.stopNow();
        try {
            if (screenOff != null) unregisterReceiver(screenOff);
        } catch (RuntimeException ignored) {
        }
        screenOff = null;
        try {
            if (torchCallback != null) {
                ((CameraManager) getSystemService(Context.CAMERA_SERVICE)).unregisterTorchCallback(torchCallback);
            }
        } catch (Throwable ignored) {
        }
        if (instance == this) instance = null;
    }

    // ------------------------------------------------------------------ helpers used by Api

    Point displaySize() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        Rect b = wm.getMaximumWindowMetrics().getBounds();
        return new Point(b.width(), b.height());
    }

    int rotation() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        Display d = wm.getDefaultDisplay();
        return d == null ? 0 : d.getRotation();
    }

    /**
     * Runs a gesture and says how it went: "completed"; "not_dispatched" (nothing reached the
     * screen); or "cancelled" / "timeout", where some of it may have landed, so it mustn't be
     * repeated blindly.
     */
    String runGesture(GestureDescription g, long timeoutMs) throws InterruptedException {
        final CountDownLatch latch = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<String> outcome = new java.util.concurrent.atomic.AtomicReference<>("timeout");
        strip.clearForTouch(); // Unmute is the person's button: no touch of Claude's lands on it
        java.util.function.BooleanSupplier paused = dev.phonebridge.app.bridge.Device.pauseCheck();
        final java.util.concurrent.atomic.AtomicBoolean handed = new java.util.concurrent.atomic.AtomicBoolean();
        main.post(() -> {
            // Paused while this was waiting its turn: the touch isn't made.
            Step step = Step.begin("touch", paused);
            boolean dispatched = step != null && dispatchGesture(g, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    step.done();
                    outcome.set("completed");
                    latch.countDown();
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    step.done();
                    outcome.set("cancelled");
                    latch.countDown();
                }
            }, main);
            if (!dispatched) {
                outcome.set("not_dispatched");
                latch.countDown();
            }
            handed.set(dispatched);
        });
        // A scroll takes about half a second: a pause in the middle of it ends it there.
        awaitTouch(latch, timeoutMs, () -> handed.get() && paused.getAsBoolean(), () -> Step.logCut(cutTouch()));
        dev.phonebridge.app.bridge.Device.mayGoOn();
        return outcome.get();
    }

    /**
     * Waits for the touch to end; when it's to be cut short, does that once and waits for Android's word on it.
     * A pause also shuts the connection down, which interrupts this thread. The touch goes on without it, so
     * an interrupt only makes this look at once: leaving here would let the touch run to its own end.
     */
    static void awaitTouch(CountDownLatch over, long timeoutMs, java.util.function.BooleanSupplier stop, Runnable cut) {
        long end = System.nanoTime() + timeoutMs * 1_000_000;
        boolean cutShort = false, interrupted = false;
        do {
            try {
                if (over.await(20, TimeUnit.MILLISECONDS)) break;
            } catch (InterruptedException e) {
                interrupted = true; // passed on below, once the touch is over
                if (over.getCount() == 0) break;
            }
            if (!cutShort && stop.getAsBoolean()) {
                cutShort = true;
                cut.run();
            }
        } while (System.nanoTime() < end);
        if (interrupted) Thread.currentThread().interrupt();
    }

    /**
     * Ends the touch that is being made, without making another. Android drops the touch under way when a
     * new one comes, and this new one goes on from a touch that never was, so Android refuses it as well.
     */
    boolean cutTouch() {
        Path here = new Path();
        here.moveTo(0, 0);
        GestureDescription.StrokeDescription never = new GestureDescription.StrokeDescription(here, 0, 1, true);
        return dispatchGesture(new GestureDescription.Builder().addStroke(never.continueStroke(here, 0, 1, false)).build(), null, null);
    }

    static Path pathOf(JSONArray points) throws JSONException {
        Path p = new Path();
        for (int i = 0; i < points.length(); i++) {
            JSONArray pt = points.getJSONArray(i);
            float x = (float) pt.getDouble(0), y = (float) pt.getDouble(1);
            if (i == 0) p.moveTo(x, y);
            else p.lineTo(x, y);
        }
        return p;
    }

    /** The screen as it is, without Thumbwire's status line. */
    private Bitmap capture() throws Exception {
        try {
            strip.blank();
            return takePicture();
        } finally {
            strip.unblank(0);
        }
    }

    private Bitmap takePicture() throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> result = new AtomicReference<>();
        final AtomicReference<String> error = new AtomicReference<>();
        Executor ex = main::post;
        for (int attempt = 0; attempt < 2; attempt++) {
            final CountDownLatch l = attempt == 0 ? latch : new CountDownLatch(1);
            takeScreenshot(Display.DEFAULT_DISPLAY, ex, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult r) {
                    HardwareBuffer hb = r.getHardwareBuffer();
                    ColorSpace cs = r.getColorSpace();
                    Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
                    if (hw != null) result.set(hw.copy(Bitmap.Config.ARGB_8888, false));
                    hb.close();
                    l.countDown();
                }

                @Override
                public void onFailure(int code) {
                    error.set("takeScreenshot failed with code " + code);
                    l.countDown();
                }
            });
            l.await(8, TimeUnit.SECONDS);
            if (result.get() != null) break;
            // ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT (3): at most one per second.
            Thread.sleep(1100);
            error.set(null);
        }
        Bitmap bmp = result.get();
        if (bmp == null) throw new Exception(error.get() != null ? error.get() : "screenshot timed out");
        return bmp;
    }

    /** Screenshot through the accessibility API (Android 11+), scaled and JPEG-compressed. */
    byte[] screenshot(int maxDim, int quality, JSONObject meta) throws Exception {
        Bitmap bmp = capture();
        int w = bmp.getWidth(), h = bmp.getHeight();
        float scale = Math.min(1f, (float) maxDim / Math.max(w, h));
        Bitmap out = scale < 1f ? Bitmap.createScaledBitmap(bmp, Math.round(w * scale), Math.round(h * scale), true) : bmp;
        boolean blank = isBlank(out);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.JPEG, Math.max(30, Math.min(95, quality)), bos);
        meta.put("scale", scale);
        meta.put("width", out.getWidth());
        meta.put("height", out.getHeight());
        meta.put("device_width", w);
        meta.put("device_height", h);
        meta.put("blank", blank);
        return bos.toByteArray();
    }

    private static boolean isBlank(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        long sum = 0;
        int n = 0;
        for (int y = h / 20; y < h; y += Math.max(1, h / 40)) {
            for (int x = w / 20; x < w; x += Math.max(1, w / 20)) {
                int c = b.getPixel(x, y);
                sum += ((c >> 16) & 0xff) + ((c >> 8) & 0xff) + (c & 0xff);
                n++;
            }
        }
        return n > 0 && sum / (3.0 * n) < 4;
    }

    /** Pixels per dp. */
    float density() {
        return getResources().getDisplayMetrics().density;
    }

    /** Drops what Android remembers of the screen, so the next look asks the app itself (Android 13+). */
    void forgetScreen() {
        if (Build.VERSION.SDK_INT >= 33) clearCache();
    }

    /**
     * Puts text on the clipboard; false when it isn't there (the app was too busy, Android refused, or
     * the user paused Thumbwire first). A paste after a false would put in whatever was copied before.
     */
    boolean setClipboard(String text) throws InterruptedException {
        final CountDownLatch l = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicInteger state = new java.util.concurrent.atomic.AtomicInteger(); // 0 waiting, 1 taken up, 2 given up
        final boolean[] set = {false};
        final java.util.function.BooleanSupplier paused = dev.phonebridge.app.bridge.Device.pauseCheck();
        main.post(() -> {
            try {
                if (!state.compareAndSet(0, 1)) return;
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                Step step = Step.begin("clipboard", paused);
                if (step == null) return;
                cm.setPrimaryClip(ClipData.newPlainText("Thumbwire", text));
                step.done();
                set[0] = true;
            } catch (RuntimeException e) {
                Log.w(TAG, "clipboard: " + e.getClass().getSimpleName());
            } finally {
                l.countDown();
            }
        });
        if (l.await(3, TimeUnit.SECONDS)) return set[0];
        // Too late now: it must not land on the clipboard after this call has moved on.
        return !state.compareAndSet(0, 2) && l.await(1, TimeUnit.SECONDS) && set[0];
    }

    @Override
    public android.accessibilityservice.InputMethod onCreateInputMethod() {
        return new KeyLine.Real(this);
    }

    /** The line to the box with the cursor, or null where Android has none (before Android 13). */
    KeyLine keyLine() {
        if (android.os.Build.VERSION.SDK_INT < 33) return null;
        android.accessibilityservice.InputMethod m = getInputMethod();
        return m instanceof KeyLine.Real ? ((KeyLine.Real) m).line() : null;
    }

    /** When Android last said that the focus went from one window to another. */
    volatile long focusMovedAt;

    boolean focusMovedSince(long t) {
        return focusMovedAt >= t;
    }

    /**
     * Whether the app that holds this window is the one in front, which is the only one Android lets
     * read the clipboard. In split screen, or with another app's window on top, it can hold the text
     * box that has the cursor and still not be. Null when Android doesn't say.
     */
    Boolean inFront(android.view.accessibility.AccessibilityNodeInfo n) {
        List<android.view.accessibility.AccessibilityWindowInfo> wins = getWindows();
        if (wins == null || n.getWindowId() < 0) return null;
        boolean known = false;
        for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
            boolean own = w.getId() == n.getWindowId();
            known |= own;
            if (!w.isFocused()) continue;
            if (own) return true;
            // Another window of the same app, such as its menu or pop-up.
            if (n.getPackageName() != null && android.text.TextUtils.equals(appOf(w), n.getPackageName())) return true;
        }
        return known ? false : null;
    }

    CharSequence appOf(android.view.accessibility.AccessibilityWindowInfo w) {
        android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
        return r == null ? null : r.getPackageName();
    }

    String getClipboard() throws InterruptedException {
        final AtomicReference<String> out = new AtomicReference<>();
        final CountDownLatch l = new CountDownLatch(1);
        main.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0) {
                    CharSequence t = cd.getItemAt(0).coerceToText(this);
                    out.set(t == null ? null : t.toString());
                }
            } catch (Throwable ignored) {
            } finally {
                l.countDown();
            }
        });
        l.await(3, TimeUnit.SECONDS);
        return out.get();
    }

    Boolean torch(Boolean on) throws Exception {
        if (on == null) return torchOn;
        CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        for (String id : cm.getCameraIdList()) {
            CameraCharacteristics c = cm.getCameraCharacteristics(id);
            Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (Boolean.TRUE.equals(flash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                cm.setTorchMode(id, on);
                torchOn = on;
                return on;
            }
        }
        throw new Exception("no camera flash found");
    }

    static Bundle textArgs(CharSequence text) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return b;
    }

    static String windowType(int t) {
        switch (t) {
            case AccessibilityWindowInfo.TYPE_APPLICATION: return "TYPE_APPLICATION";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD: return "TYPE_INPUT_METHOD";
            case AccessibilityWindowInfo.TYPE_SYSTEM: return "TYPE_SYSTEM";
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY: return "TYPE_ACCESSIBILITY_OVERLAY";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER: return "TYPE_SPLIT_SCREEN_DIVIDER";
            case 6: return "TYPE_MAGNIFICATION_OVERLAY";
            default: return "TYPE_" + t;
        }
    }

    static int sdk() {
        return Build.VERSION.SDK_INT;
    }
}
