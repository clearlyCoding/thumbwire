package dev.phonebridge.companion;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Accessibility service that serves the screen tree and actions to Thumbwire over a
 * token-protected HTTP server on 127.0.0.1. All logic lives here and in {@link Api}.
 */
public class CompanionService extends AccessibilityService {
    static final String TAG = "Thumbwire";
    static volatile CompanionService instance;

    private LocalServer server;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<JSONObject> events = new ArrayDeque<>();
    private volatile Boolean torchOn = null;
    private CameraManager.TorchCallback torchCallback;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        restartServer();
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
    }

    void restartServer() {
        SharedPreferences p = getSharedPreferences("cfg", MODE_PRIVATE);
        int port = p.getInt("port", 8766);
        String token = p.getString("token", null);
        if (server != null) {
            server.shutdown();
            server = null;
        }
        if (token == null || token.length() < 16) {
            Log.w(TAG, "no token configured yet; server not started");
            return;
        }
        server = new LocalServer(port, token, new Api(this));
        server.start();
    }

    // We subscribe to every event type (typeAllMask) on purpose: Android keeps the service's
    // node cache up to date only for events it delivers, so filtering in the XML would make
    // the tree stale (e.g. a text field still showing its old text after typing).
    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        int type = e.getEventType();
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

    private void shutdown() {
        if (server != null) {
            server.shutdown();
            server = null;
        }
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

    boolean runGesture(GestureDescription g, long timeoutMs) throws InterruptedException {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        main.post(() -> {
            boolean dispatched = dispatchGesture(g, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    ok.set(true);
                    latch.countDown();
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    latch.countDown();
                }
            }, main);
            if (!dispatched) latch.countDown();
        });
        latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        return ok.get();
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

    /** Screenshot through the accessibility API (Android 11+), scaled and JPEG-compressed. */
    byte[] screenshot(int maxDim, int quality, JSONObject meta) throws Exception {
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

    void setClipboard(String text) throws InterruptedException {
        final CountDownLatch l = new CountDownLatch(1);
        main.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("Thumbwire", text));
            } finally {
                l.countDown();
            }
        });
        l.await(3, TimeUnit.SECONDS);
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
