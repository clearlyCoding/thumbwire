package dev.phonebridge.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

/**
 * Thumbwire's look: deep navy screens, thick white outlines and hard offset shadows with no blur
 * (neo-brutalist), bright blue for what to tap next, Inter 800 for headings, labels and buttons and
 * Inter 500 for body text. Plain views and drawables, so the app still builds without Gradle.
 */
final class Brut {
    private Brut() {}

    static final int NAVY = 0xff0c1a45, CARD = 0xff0b1430, BLUE = 0xff2f6bff, ACCENT = 0xff5b8cff, DIM = 0xffb9c3dc,
            WHITE = 0xffffffff, WARN = 0xffffb547;

    static Typeface heavy = Typeface.DEFAULT_BOLD, body = Typeface.DEFAULT;
    private static boolean loaded;

    static void load(Context c) {
        if (loaded) return;
        loaded = true;
        try {
            heavy = Typeface.createFromAsset(c.getAssets(), "fonts/Inter-ExtraBold.ttf");
            body = Typeface.createFromAsset(c.getAssets(), "fonts/Inter-Medium.ttf");
        } catch (Exception e) {
            heavy = Typeface.DEFAULT_BOLD;
            body = Typeface.DEFAULT;
        }
    }

    static float px(Context c, float dp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, c.getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------------ boxes

    /** A rounded box with an outline and a hard shadow offset to the bottom right. */
    static final class Box extends Drawable {
        final int fill, stroke, shadow;
        final float strokeW, shadowD, radius;
        final boolean dashed;
        boolean pressed;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Box(int fill, int stroke, float strokeW, int shadow, float shadowD, float radius, boolean dashed) {
            this.fill = fill;
            this.stroke = stroke;
            this.strokeW = strokeW;
            this.shadow = shadow;
            this.shadowD = shadowD;
            this.radius = radius;
            this.dashed = dashed;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float h = strokeW / 2f;
            RectF face = new RectF(b.left + h, b.top + h, b.right - shadowD - h, b.bottom - shadowD - h);
            if (shadowD > 0 && !pressed) {
                RectF s = new RectF(face);
                s.offset(shadowD, shadowD);
                p.setStyle(Paint.Style.FILL);
                p.setPathEffect(null);
                p.setColor(shadow);
                c.drawRoundRect(s, radius, radius, p);
                if (strokeW > 0) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(strokeW);
                    c.drawRoundRect(s, radius, radius, p);
                }
            }
            if (pressed) face.offset(shadowD, shadowD);
            p.setStyle(Paint.Style.FILL);
            p.setPathEffect(null);
            p.setColor(fill);
            c.drawRoundRect(face, radius, radius, p);
            if (strokeW > 0) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(strokeW);
                p.setColor(stroke);
                if (dashed) p.setPathEffect(new DashPathEffect(new float[]{strokeW * 3.2f, strokeW * 2.2f}, 0));
                c.drawRoundRect(face, radius, radius, p);
            }
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter f) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A button that sinks into its hard shadow while pressed. Primary: solid blue on a white shadow. */
    static final class PushButton extends TextView {
        private final Box bg;
        private final float d;

        PushButton(Context c, String label, boolean primary, boolean big) {
            super(c);
            d = px(c, primary ? 5 : 3);
            bg = new Box(primary ? BLUE : CARD, WHITE, px(c, 3), primary ? WHITE : BLUE, d, px(c, 12), false);
            setBackground(bg);
            setText(label.toUpperCase(java.util.Locale.ROOT));
            setTypeface(heavy);
            setTextColor(WHITE);
            setTextSize(big ? 18 : 15);
            setLetterSpacing(0.05f);
            setGravity(Gravity.CENTER);
            int v = (int) px(c, big ? 17 : 12), hz = (int) px(c, 16);
            setPadding(hz, v, hz + (int) d, v + (int) d);
            setClickable(true);
            setFocusable(true);
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            boolean p = isPressed();
            if (bg != null && bg.pressed != p) {
                bg.pressed = p;
                bg.invalidateSelf();
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            if (bg != null && bg.pressed) {
                c.save();
                c.translate(d, d);
                super.onDraw(c);
                c.restore();
            } else {
                super.onDraw(c);
            }
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }
    }

    /** A small outlined label with a blue hard shadow ("STEP 1 OF 4", "Free, MIT"). */
    static TextView tag(Context c, String s) {
        TextView t = new TextView(c);
        float d = px(c, 3);
        t.setBackground(new Box(CARD, WHITE, px(c, 2.5f), BLUE, d, px(c, 8), false));
        t.setText(s);
        t.setTypeface(heavy);
        t.setTextColor(WHITE);
        t.setTextSize(13);
        t.setLetterSpacing(0.03f);
        int v = (int) px(c, 6), hz = (int) px(c, 11);
        t.setPadding(hz, v, hz + (int) d, v + (int) d);
        return t;
    }

    // ------------------------------------------------------------------ step rows

    /** The numbered circle on a step row: an outline with the number, a check when done, solid white when current. */
    static final class StepCircle extends View {
        final int n;
        final boolean done, current, skipped;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        StepCircle(Context c, int n, boolean done, boolean current, boolean skipped) {
            super(c);
            this.n = n;
            this.done = done;
            this.current = current;
            this.skipped = skipped;
        }

        @Override
        protected void onMeasure(int w, int h) {
            int s = (int) px(getContext(), 34);
            setMeasuredDimension(s, s);
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = getWidth(), sw = px(getContext(), 2.5f), r = s / 2f - sw;
            p.setStrokeWidth(sw);
            if (current) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(WHITE);
                c.drawCircle(s / 2, s / 2, r + sw / 2, p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setColor(skipped ? DIM : WHITE);
                c.drawCircle(s / 2, s / 2, r, p);
            }
            if (done) {
                Path check = new Path();
                check.moveTo(s * 0.30f, s * 0.52f);
                check.lineTo(s * 0.44f, s * 0.66f);
                check.lineTo(s * 0.71f, s * 0.36f);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setStrokeWidth(px(getContext(), 3.2f));
                p.setColor(current ? BLUE : WHITE);
                c.drawPath(check, p);
                return;
            }
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(heavy);
            p.setTextSize(px(getContext(), 16));
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(current ? BLUE : (skipped ? DIM : WHITE));
            Paint.FontMetrics fm = p.getFontMetrics();
            c.drawText(String.valueOf(n), s / 2, s / 2 - (fm.ascent + fm.descent) / 2, p);
        }
    }

    /** A big blue circle with a check: something worked. */
    static final class BigCheck extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        BigCheck(Context c) {
            super(c);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onMeasure(int w, int h) {
            int s = (int) px(getContext(), 64);
            setMeasuredDimension(s, s);
        }

        @Override
        protected void onDraw(Canvas c) {
            float s = getWidth(), sw = px(getContext(), 3);
            p.setStyle(Paint.Style.FILL);
            p.setColor(BLUE);
            c.drawCircle(s / 2, s / 2, s / 2 - sw, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(WHITE);
            c.drawCircle(s / 2, s / 2, s / 2 - sw, p);
            Path check = new Path();
            check.moveTo(s * 0.31f, s * 0.52f);
            check.lineTo(s * 0.45f, s * 0.66f);
            check.lineTo(s * 0.70f, s * 0.36f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(px(getContext(), 5));
            c.drawPath(check, p);
        }
    }

    // ------------------------------------------------------------------ the switch that flips by itself

    /** A small switch that keeps flipping on, to show what to do in Android's settings. */
    static final class DemoSwitch extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float t; // 0 = off, 1 = on
        private ValueAnimator anim;

        DemoSwitch(Context c) {
            super(c);
            setContentDescription("A switch turning on");
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension((int) px(getContext(), 52), (int) px(getContext(), 30));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(2600);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                // off, slide on, stay on, slide off
                float v = f < 0.30f ? 0f : f < 0.42f ? (f - 0.30f) / 0.12f : f < 0.88f ? 1f : 1f - (f - 0.88f) / 0.12f;
                t = v * v * (3 - 2 * v);
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (anim != null) anim.cancel();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), sw = px(getContext(), 2.5f);
            RectF track = new RectF(sw / 2, sw / 2, w - sw / 2, h - sw / 2);
            p.setStyle(Paint.Style.FILL);
            p.setColor(blend(CARD, BLUE, t));
            c.drawRoundRect(track, h / 2, h / 2, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(WHITE);
            c.drawRoundRect(track, h / 2, h / 2, p);
            float r = h / 2 - sw * 2.2f, x0 = sw + r + sw, x1 = w - sw - r - sw;
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(x0 + (x1 - x0) * t, h / 2, r, p);
        }

        private static int blend(int a, int b, float f) {
            int ar = (a >> 16) & 0xff, ag = (a >> 8) & 0xff, ab = a & 0xff;
            int br = (b >> 16) & 0xff, bgc = (b >> 8) & 0xff, bb = b & 0xff;
            return 0xff000000 | ((int) (ar + (br - ar) * f) << 16) | ((int) (ag + (bgc - ag) * f) << 8) | (int) (ab + (bb - ab) * f);
        }
    }

    // ------------------------------------------------------------------ wrapping row of tags

    /** Lays its children out left to right, wrapping onto new lines. */
    static final class Flow extends ViewGroup {
        private final int gapX, gapY;

        Flow(Context c, int gapX, int gapY) {
            super(c);
            this.gapX = gapX;
            this.gapY = gapY;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int max = MeasureSpec.getSize(wSpec) - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                v.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
                if (x > 0 && x + v.getMeasuredWidth() > max) {
                    x = 0;
                    y += line + gapY;
                    line = 0;
                }
                x += v.getMeasuredWidth() + gapX;
                line = Math.max(line, v.getMeasuredHeight());
            }
            setMeasuredDimension(MeasureSpec.getSize(wSpec), y + line + getPaddingTop() + getPaddingBottom());
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int max = r - l - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                if (x > 0 && x + v.getMeasuredWidth() > max) {
                    x = 0;
                    y += line + gapY;
                    line = 0;
                }
                v.layout(getPaddingLeft() + x, getPaddingTop() + y, getPaddingLeft() + x + v.getMeasuredWidth(),
                        getPaddingTop() + y + v.getMeasuredHeight());
                x += v.getMeasuredWidth() + gapX;
                line = Math.max(line, v.getMeasuredHeight());
            }
        }
    }
}
