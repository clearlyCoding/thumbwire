package dev.phonebridge.app.a11y;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.phonebridge.app.R;

/**
 * Setup's floating guide: a small bubble that says what to tap next, over Android's battery question
 * and on the assistant's own pages.
 *
 * It only points. Touches go straight through it, it has no code that presses anything, and it is
 * placed clear of the page's words and buttons (GuidePlace), so it can't hide a warning. It shows only
 * after the person pressed one of Thumbwire's own setup buttons, for a few minutes at most, and goes
 * the moment the assistant starts using the phone ({@link #stop}), so it's never in a picture of the
 * screen. While pointing it reads the page in front, on the phone only: nothing is kept, logged or sent.
 */
final class Guide {
    /** The window's name, by which Thumbwire knows it as its own. */
    static final String TITLE = "Thumbwire setup guide";
    private static final int NAVY = 0xff0c1a45, BLUE = 0xff2f6bff, WHITE = 0xffffffff, DIM = 0xffb9c3dc;
    private static final long LOOK_MS = 600;
    /** Enough for a form or a list; a page longer than this isn't one of them. */
    private static final int MAX_NODES = 1500;

    private final ThumbwireA11yService svc;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable over = this::stopNow;
    /** Goes up with every start and stop, so a look that began earlier can't put a bubble back. */
    private volatile int run;
    private volatile boolean active;
    private HandlerThread reader; // main thread
    private Bubble bubble; // main thread

    Guide(ThumbwireA11yService svc) {
        this.svc = svc;
    }

    /** Whether a window in Android's list is this one. */
    static boolean isMine(int type, CharSequence title) {
        return type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && title != null && TITLE.contentEquals(title);
    }

    /** Two lines at the very top of the screen, under the status bar: clear of Android's questions, which come up in the middle or below. */
    void top(String title, String sub, long forMs) {
        main.post(() -> {
            begin(forMs);
            show(title, sub, null);
        });
    }

    /** Points at the page's next button for as long as it's there. apps: the only apps whose pages it reads. */
    void pointAt(GuidePage page, Set<String> apps, long forMs) {
        main.post(() -> {
            int mine = begin(forMs);
            HandlerThread t = reader = new HandlerThread("guide");
            t.start();
            Handler h = new Handler(t.getLooper());
            h.post(new Runnable() {
                public void run() {
                    if (Guide.this.run != mine) return;
                    look(page, apps, mine);
                    h.postDelayed(this, LOOK_MS);
                }
            });
        });
    }

    boolean active() {
        return active;
    }

    /**
     * Takes the guide away and returns once it's off the screen. Any thread. Costs nothing when it isn't there.
     */
    void stop() {
        if (!active) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopNow();
            return;
        }
        CountDownLatch gone = new CountDownLatch(1);
        main.post(() -> {
            stopNow();
            gone.countDown();
        });
        try {
            if (gone.await(1, TimeUnit.SECONDS)) Thread.sleep(NowStrip.settleMs(60)); // Android fades nothing here, but needs a few frames
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The page is moving under the bubble: away until the next look finds the button again. */
    void moved() {
        if (reader == null) return; // main thread, like every accessibility event
        hide();
    }

    /** Main thread. */
    void stopNow() {
        run++;
        active = false;
        main.removeCallbacks(over);
        if (reader != null) reader.quitSafely();
        reader = null;
        hide();
    }

    private int begin(long forMs) {
        stopNow();
        active = true;
        main.postDelayed(over, forMs);
        return run;
    }

    private void hide() {
        Bubble v = bubble;
        bubble = null;
        if (v == null) return;
        try {
            wm().removeViewImmediate(v);
        } catch (RuntimeException ignored) {
        }
    }

    private WindowManager wm() {
        return (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
    }

    // ------------------------------------------------------------------ looking for the button

    private void look(GuidePage page, Set<String> apps, int mine) {
        List<GuidePage.Item> items = new ArrayList<>();
        int[] area = null;
        long started = SystemClock.uptimeMillis();
        try {
            area = read(items, apps);
        } catch (RuntimeException e) { // the page changed while it was read
            items.clear();
        }
        GuidePage.Say say = area == null || items.isEmpty() ? null : page.find(items);
        // A slow read describes a page that may have moved on since.
        if (SystemClock.uptimeMillis() - started > 1500) say = null;
        int[] room = area;
        GuidePage.Say found = say;
        List<int[]> clear = say == null ? null : GuidePage.clear(items, say.at);
        main.post(() -> {
            if (run != mine) return;
            if (found == null) {
                hide();
                return;
            }
            Bubble probe = new Bubble(found.title, found.sub, 0);
            int unspecified = View.MeasureSpec.makeMeasureSpec(room[2] - room[0], View.MeasureSpec.AT_MOST);
            probe.measure(unspecified, View.MeasureSpec.UNSPECIFIED);
            GuidePlace at = GuidePlace.beside(room, found.at.box, clear, probe.getMeasuredWidth(), probe.getMeasuredHeight(), Math.round(probe.dp(4)));
            if (at == null) hide();
            else show(found.title, found.sub, new int[]{at.x, at.y, at.arrow, (found.at.box[0] + found.at.box[2]) / 2 - at.x});
        });
    }

    /** Everything readable or pressable in the app in front, and the part of the screen it has; null when it isn't one of these apps. */
    private int[] read(List<GuidePage.Item> out, Set<String> apps) {
        AccessibilityWindowInfo front = null, keys = null;
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && w.isActive()) front = w;
            if (w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) keys = w;
        }
        AccessibilityNodeInfo root = front == null ? null : front.getRoot();
        if (root == null || root.getPackageName() == null || !apps.contains(root.getPackageName().toString())) return null;
        Rect r = new Rect();
        front.getBoundsInScreen(r);
        android.graphics.Insets bars = wm().getMaximumWindowMetrics().getWindowInsets()
                .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        Rect screen = wm().getMaximumWindowMetrics().getBounds();
        int[] area = {Math.max(r.left, bars.left), Math.max(r.top, bars.top), Math.min(r.right, screen.right - bars.right), Math.min(r.bottom, screen.bottom - bars.bottom)};
        if (keys != null) {
            Rect k = new Rect();
            keys.getBoundsInScreen(k);
            if (!k.isEmpty()) area[3] = Math.min(area[3], k.top);
        }
        List<AccessibilityNodeInfo> todo = new ArrayList<>();
        todo.add(root);
        for (int i = 0; i < todo.size(); i++) {
            if (i >= MAX_NODES) return null;
            AccessibilityNodeInfo n = todo.get(i);
            if (!n.isVisibleToUser()) continue;
            for (int c = 0; c < n.getChildCount(); c++) {
                AccessibilityNodeInfo child = n.getChild(c);
                if (child != null) todo.add(child);
            }
            n.getBoundsInScreen(r);
            if (r.isEmpty()) continue;
            boolean press = n.isClickable() || n.isEditable() || n.isCheckable();
            String label = n.isPassword() ? "" : label(n, press);
            if (label.isEmpty() && !press) continue;
            out.add(new GuidePage.Item(label, new int[]{r.left, r.top, r.right, r.bottom}, press, n.isEnabled()));
        }
        return area;
    }

    /** A node's own words, or for a button without any, those of the one piece of text inside it. */
    private static String label(AccessibilityNodeInfo n, boolean press) {
        for (int depth = 0; depth < 4 && n != null; depth++) {
            CharSequence t = TextUtils.isEmpty(n.getText()) ? n.getContentDescription() : n.getText();
            if (!TextUtils.isEmpty(t)) return t.toString();
            if (!press || n.getChildCount() != 1) return "";
            n = n.getChild(0);
        }
        return "";
    }

    // ------------------------------------------------------------------ the bubble

    /** at: {x, y, arrow, where the arrow points from the bubble's left}, or null for the top of the screen. */
    private void show(String title, String sub, int[] at) {
        try {
            if (bubble != null && !bubble.same(title, sub, at)) hide();
            if (bubble != null) return;
            Bubble v = new Bubble(title, sub, at == null ? 0 : at[2]);
            v.at = at;
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
            if (at == null) {
                p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                p.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                p.setFitInsetsIgnoringVisibility(true);
                p.y = Math.round(v.dp(6));
            } else {
                // Placed in the screen's own coordinates, which is what the page's boxes are in.
                p.gravity = Gravity.TOP | Gravity.LEFT;
                p.setFitInsetsTypes(0);
                p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                p.x = at[0];
                p.y = at[1];
            }
            p.windowAnimations = 0;
            p.setTitle(TITLE);
            wm().addView(v, p);
            bubble = v;
        } catch (RuntimeException e) { // the service is going away
            Log.w(ThumbwireA11yService.TAG, "setup guide: " + e.getClass().getSimpleName());
            bubble = null;
        }
    }

    /** The logo, two lines of words and an arrow, in the app's own look. */
    private final class Bubble extends View {
        private final String title, sub;
        private final int arrow;
        private int[] at;
        private final TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG), small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable logo;
        private CharSequence line1 = "", line2 = "";

        Bubble(String title, String sub, int arrow) {
            super(svc);
            this.title = title;
            this.sub = sub;
            this.arrow = arrow;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            big.setColor(WHITE);
            small.setColor(DIM);
            big.setTypeface(face("fonts/Inter-ExtraBold.ttf", Typeface.DEFAULT_BOLD));
            small.setTypeface(face("fonts/Inter-Medium.ttf", Typeface.DEFAULT));
            logo = svc.getDrawable(R.drawable.logo_tile);
        }

        private Typeface face(String asset, Typeface other) {
            try {
                return Typeface.createFromAsset(svc.getAssets(), asset);
            } catch (RuntimeException e) {
                return other;
            }
        }

        float dp(float v) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.getResources().getDisplayMetrics());
        }

        boolean same(String t, String s, int[] where) {
            return title.equals(t) && sub.equals(s) && java.util.Arrays.equals(at, where);
        }

        /** Always leaves room for an arrow above and below, so its size doesn't depend on where it goes. */
        @Override
        protected void onMeasure(int w, int h) {
            float scale = Math.max(1f, Math.min(1.3f, svc.getResources().getConfiguration().fontScale));
            big.setTextSize(dp(16) * scale);
            small.setTextSize(dp(13) * scale);
            int room = MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED ? svc.getResources().getDisplayMetrics().widthPixels : MeasureSpec.getSize(w);
            float side = dp(12) + dp(34) + dp(12) + dp(16) + dp(4), words = Math.min(room - dp(24), dp(360)) - side;
            line1 = TextUtils.ellipsize(title, big, Math.max(0, words), TextUtils.TruncateAt.END);
            line2 = TextUtils.ellipsize(sub, small, Math.max(0, words), TextUtils.TruncateAt.END);
            float wide = Math.max(big.measureText(line1, 0, line1.length()), small.measureText(line2, 0, line2.length()));
            float tall = big.getFontSpacing() + small.getFontSpacing() + dp(20);
            setMeasuredDimension((int) Math.ceil(wide + side), (int) Math.ceil(Math.max(tall, dp(54)) + dp(4) + 2 * tip()));
        }

        private float tip() {
            return dp(9);
        }

        @Override
        protected void onDraw(Canvas c) {
            float sw = dp(2.5f), d = dp(4), r = dp(12);
            RectF box = new RectF(sw / 2, tip(), getWidth() - d - sw / 2, getHeight() - tip() - d);
            RectF shadow = new RectF(box);
            shadow.offset(d, d);
            p.setStyle(Paint.Style.FILL);
            p.setColor(BLUE);
            c.drawRoundRect(shadow, r, r, p);
            p.setColor(NAVY);
            c.drawRoundRect(box, r, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(WHITE);
            c.drawRoundRect(box, r, r, p);
            if (arrow != 0 && at != null) {
                float x = Math.max(box.left + 2 * r, Math.min(box.right - 2 * r, at[3])), base = arrow < 0 ? box.top : box.bottom, half = dp(10);
                Path tri = new Path();
                tri.moveTo(x - half, base - arrow * sw);
                tri.lineTo(x, arrow < 0 ? 0 : getHeight());
                tri.lineTo(x + half, base - arrow * sw);
                tri.close();
                p.setStyle(Paint.Style.FILL);
                c.drawPath(tri, p);
            }
            float size = dp(34), top = box.centerY() - size / 2;
            if (logo != null) {
                logo.setBounds(Math.round(dp(12)), Math.round(top), Math.round(dp(12) + size), Math.round(top + size));
                logo.draw(c);
            }
            float x = dp(12) + size + dp(12), y = box.centerY() - (big.getFontSpacing() + small.getFontSpacing()) / 2;
            c.drawText(line1, 0, line1.length(), x, y - big.ascent(), big);
            c.drawText(line2, 0, line2.length(), x, y + big.getFontSpacing() - small.ascent(), small);
        }

        /** Nothing here is for screen readers (the app's own screens say the same), nor for Thumbwire's own event log. */
        @Override
        public void sendAccessibilityEventUnchecked(AccessibilityEvent e) {}
    }
}
