package dev.phonebridge.app.a11y;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.phonebridge.app.bridge.NowLine;

/**
 * What Claude is doing, in a small see-through strip under the status bar, with a blue wire running
 * along its bottom edge while Claude works (NowLine picks the words).
 *
 * While a video or music has the sound, the strip ends in an Unmute button. Only that end takes
 * touches ({@link Tap}, a window of its own), and only the person's: it is gone before any touch of
 * Claude's, and doesn't take one that isn't marked as a finger or a pen.
 *
 * It is for the person holding the phone only. Touches go straight through the rest, screen readers skip
 * it, {@link ThumbwireA11yService#getWindows} leaves its window out, so nothing in Thumbwire takes
 * it for an app or reads its text, and for each screenshot it draws nothing until the picture is
 * taken ({@link #blank}). It isn't marked secure instead: Android paints a secure window black in
 * Thumbwire's screenshots, over whatever is under it, and it would get in the way of the person's own
 * screenshots and recordings.
 */
final class NowStrip implements NowLine.Strip {
    /** The window's name, by which Thumbwire knows it as its own. */
    static final String TITLE = "Thumbwire status line", TAP_TITLE = "Thumbwire unmute button";
    private static final int NAVY = 0xd10c1a45, WIRE = 0xff5b8cff, WHITE = 0xffffffff, ON_WIRE = 0xff080e26;
    /** One trip of the wire, and how often it is redrawn: 30 times a second is smooth enough and spares the battery. */
    private static final long LAP_MS = 1600, FRAME_MS = 33;
    /** How long to wait for the blank frame before taking the whole window away instead. */
    private static final long BLANK_WAIT_MS = 300;

    private final AccessibilityService svc;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hide = this::hideNow;
    // Everything below is used on the main thread only, except the volatile one.
    private Line line;
    private Runnable onTap;
    private Tap tap;
    private int blanks;
    private volatile boolean showing, working = true;

    NowStrip(AccessibilityService svc) {
        this.svc = svc;
    }

    /** Whether a window in Android's list is this one. */
    static boolean isMine(int type, CharSequence title) {
        return type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && title != null && (TITLE.contentEquals(title) || TAP_TITLE.contentEquals(title));
    }

    @Override
    public boolean showing() {
        return showing;
    }

    @Override
    public void show(String text) { show(text, null, null); }

    @Override
    public void show(String text, String button, Runnable tapped) {
        if (text != null) showing = true;
        main.post(() -> {
            main.removeCallbacks(hide);
            onTap = button == null ? null : tapped;
            if (button == null) removeTap();
            if (text == null) return;
            try {
                if (line == null) add();
                line.set(text, button);
            } catch (RuntimeException e) { // the service is going away: the job matters more than the line
                Log.w(ThumbwireA11yService.TAG, "status line: " + e);
                hideNow();
            }
        });
    }

    @Override
    public void hideAfter(long ms) {
        main.post(() -> {
            main.removeCallbacks(hide);
            main.postDelayed(hide, ms);
        });
    }

    @Override
    public void working(boolean on) {
        if (working == on) return;
        working = on;
        main.post(() -> {
            if (line != null) line.invalidate();
        });
    }

    /** Takes the line away now (main thread): it's idle, the screen went off, or the service stops. */
    void hideNow() {
        main.removeCallbacks(hide);
        showing = false;
        onTap = null;
        removeTap();
        Line l = line;
        line = null;
        if (l == null) return;
        try {
            wm().removeViewImmediate(l);
        } catch (RuntimeException ignored) {
        }
    }

    private WindowManager wm() {
        return (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
    }

    private void add() {
        Line l = new Line(svc);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        // Below the status bar and clear of the camera, whichever way the phone is held, and in the
        // same place when an app hides the status bar.
        p.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        p.setFitInsetsIgnoringVisibility(true);
        p.y = Math.round(l.dp(4));
        p.windowAnimations = 0;
        p.setTitle(TITLE);
        wm().addView(l, p);
        line = l;
    }

    // ------------------------------------------------------------------ the button's own window

    /** Puts the touchable window exactly over the button the strip drew (a little taller, for a thumb). */
    private void placeTap(int[] at, int w, int h) {
        if (onTap == null || line == null) return;
        int up = Math.round(line.dp(4)), down = Math.round(line.dp(8));
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(w, h + up + down, at[0], at[1] - up,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.setFitInsetsTypes(0);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.windowAnimations = 0;
        p.setTitle(TAP_TITLE);
        try {
            if (tap == null) {
                Tap t = new Tap(svc);
                wm().addView(t, p);
                tap = t;
            } else {
                WindowManager.LayoutParams was = (WindowManager.LayoutParams) tap.getLayoutParams();
                if (was.x != p.x || was.y != p.y || was.width != p.width || was.height != p.height) wm().updateViewLayout(tap, p);
            }
        } catch (RuntimeException e) {
            Log.w(ThumbwireA11yService.TAG, "unmute button: " + e);
        }
    }

    private void removeTap() {
        Tap t = tap;
        tap = null;
        if (t == null) return;
        try {
            wm().removeViewImmediate(t);
        } catch (RuntimeException ignored) {
        }
    }

    /** Takes the button's window away and waits until it is, before a touch of Claude's. Not on the main thread. */
    void clearForTouch() throws InterruptedException {
        CountDownLatch gone = new CountDownLatch(1);
        boolean[] was = {false};
        main.post(() -> {
            was[0] = tap != null;
            onTap = null;
            removeTap();
            gone.countDown();
        });
        gone.await(1, TimeUnit.SECONDS);
        if (was[0]) Thread.sleep(settleMs(60));
    }

    /** A touch that came from a finger or a pen. Those that apps make through accessibility are marked unknown. */
    static boolean byHand(int toolType) { return dev.phonebridge.app.bridge.OwnHand.byHand(toolType); }

    /** Takes the tap on Unmute. It draws nothing: the strip has the button's picture. */
    private final class Tap extends View {
        private boolean down;

        Tap(Context c) {
            super(c);
            setContentDescription("Unmute: pauses what is playing");
            setClickable(true);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            if (!byHand(e.getToolType(0))) return true;
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    down = true;
                    break;
                case android.view.MotionEvent.ACTION_UP:
                    if (down && e.getX() >= 0 && e.getY() >= 0 && e.getX() <= getWidth() && e.getY() <= getHeight()) performClick();
                    down = false;
                    break;
                case android.view.MotionEvent.ACTION_CANCEL:
                    down = false;
                    break;
                default:
            }
            return true;
        }

        /** Also how a screen reader presses it. */
        @Override
        public boolean performClick() {
            super.performClick();
            Runnable r = onTap;
            onTap = null; // once
            if (r != null) r.run();
            return true;
        }
    }

    // ------------------------------------------------------------------ out of Claude's screenshots

    /**
     * Makes the strip draw nothing and returns once that is on the screen, so the next picture of the
     * screen doesn't have it. Not on the main thread. Pair with {@link #unblank}. Costs a few frames
     * (about 50 to 70 ms), and nothing when the strip isn't there.
     */
    void blank() throws InterruptedException {
        CountDownLatch drawn = new CountDownLatch(1);
        boolean[] there = {false};
        CountDownLatch asked = new CountDownLatch(1);
        float[] hz = {60};
        main.post(() -> {
            blanks++;
            Line l = line;
            if (l != null) {
                there[0] = true;
                Display d = l.getDisplay();
                if (d != null) hz[0] = d.getRefreshRate();
                // Android calls back once the frame without the strip has been handed to the display.
                l.getViewTreeObserver().registerFrameCommitCallback(drawn::countDown);
                l.invalidate();
            }
            asked.countDown();
        });
        if (!asked.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("the phone is too busy for a screenshot; try again");
        if (!there[0]) return;
        if (!drawn.await(BLANK_WAIT_MS, TimeUnit.MILLISECONDS)) {
            CountDownLatch removed = new CountDownLatch(1);
            main.post(() -> {
                hideNow();
                removed.countDown();
            });
            if (!removed.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("the phone is too busy for a screenshot; try again");
        }
        Thread.sleep(settleMs(hz[0]));
    }

    /** Handed over isn't on the glass yet: the display picks it up on one of its next refreshes. */
    static long settleMs(float hz) {
        float f = hz < 20 || hz > 500 ? 60 : hz;
        return Math.max(50, (long) Math.ceil(3 * 1000f / f));
    }

    /** The picture is taken: the strip shows again. */
    void unblank(long afterMs) {
        main.postDelayed(() -> {
            if (blanks > 0) blanks--;
            if (blanks == 0 && line != null) line.invalidate();
        }, afterMs);
    }

    // ------------------------------------------------------------------ the strip itself

    /** Draws the strip. Not a TextView, so its words are in nothing that reads the screen. */
    private final class Line extends View {
        private final TextPaint ink = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Path shape = new Path();
        private String text = "", button;
        private float buttonW;
        private CharSequence shown = "";
        private final Runnable next = this::invalidate;

        Line(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            ink.setColor(WHITE);
            try {
                ink.setTypeface(Typeface.createFromAsset(c.getAssets(), "fonts/Inter-Medium.ttf"));
            } catch (RuntimeException e) {
                ink.setTypeface(Typeface.DEFAULT);
            }
        }

        float dp(float v) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
        }

        void set(String t, String b) {
            if (t.equals(text) && java.util.Objects.equals(b, button)) {
                if (b != null) post(this::place); // it may have been taken away for a touch
                return;
            }
            text = t;
            button = b;
            requestLayout();
            invalidate();
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            if (button != null) post(this::place);
        }

        private void place() {
            if (button == null || !isAttachedToWindow() || getWidth() == 0) return;
            int[] at = new int[2];
            getLocationOnScreen(at);
            int w = Math.round(buttonW);
            at[0] += getWidth() - w;
            placeTap(at, w, getHeight());
        }

        /** One line, as wide as its words up to the screen less a margin (never wider than a phone held upright). */
        @Override
        protected void onMeasure(int w, int h) {
            // Follows the phone's text size, but only so far: it has one line to fit on.
            ink.setTextSize(dp(12) * Math.max(1f, Math.min(1.3f, getResources().getConfiguration().fontScale)));
            int room = MeasureSpec.getMode(w) == MeasureSpec.UNSPECIFIED ? getResources().getDisplayMetrics().widthPixels : MeasureSpec.getSize(w);
            float pad = dp(10), max = Math.min(room - dp(24), dp(400)) - 2 * pad;
            buttonW = button == null ? 0 : ink.measureText(button) + 2 * pad;
            shown = TextUtils.ellipsize(text, ink, Math.max(0, max - buttonW), TextUtils.TruncateAt.END);
            Paint.FontMetrics m = ink.getFontMetrics();
            setMeasuredDimension((int) Math.ceil(ink.measureText(shown, 0, shown.length()) + 2 * pad + buttonW), (int) Math.ceil(m.descent - m.ascent + dp(4) + dp(6)));
        }

        @Override
        protected void onDraw(Canvas c) {
            if (blanks > 0) return; // a screenshot is being taken: nothing at all
            box.set(0, 0, getWidth(), getHeight());
            float r = dp(7), wire = dp(2);
            fill.setColor(NAVY);
            c.drawRoundRect(box, r, r, fill);
            boolean rtl = getResources().getConfiguration().getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            c.drawText(shown, 0, shown.length(), dp(10), dp(4) - ink.getFontMetrics().ascent, ink);
            shape.reset();
            shape.addRoundRect(box, r, r, Path.Direction.CW);
            c.save();
            c.clipPath(shape);
            fill.setColor(WIRE);
            // With animations off (reduced motion, battery saver), and while Claude isn't at work, the wire is whole and still.
            if (working && ValueAnimator.areAnimatorsEnabled()) {
                float w = getWidth(), len = w * 0.35f;
                float at = (SystemClock.uptimeMillis() % LAP_MS) / (float) LAP_MS * (w + len) - len;
                if (rtl) at = w - len - at;
                c.drawRect(at, getHeight() - wire, at + len, getHeight(), fill);
                removeCallbacks(next); // one redraw waiting at a time, however often the words change
                postDelayed(next, FRAME_MS);
            } else {
                c.drawRect(0, getHeight() - wire, getWidth(), getHeight(), fill);
            }
            if (button != null) {
                c.drawRect(getWidth() - buttonW, 0, getWidth(), getHeight(), fill);
                ink.setColor(ON_WIRE);
                c.drawText(button, getWidth() - buttonW + dp(10), dp(4) - ink.getFontMetrics().ascent, ink);
                ink.setColor(WHITE);
            }
            c.restore();
        }

        /** Nothing here is for screen readers, nor for Thumbwire's own event log. */
        @Override
        public void sendAccessibilityEventUnchecked(AccessibilityEvent e) {}
    }
}
