package dev.phonebridge.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * "Claude wants to use your phone": Allow or Don't allow. Opened by the button on the page Claude sends
 * the person to (thumbwire://allow/<question>). The answer goes back through that same browser, see SignIn.
 */
public class AllowActivity extends Activity {
    private Bridge b;
    private String ask;
    private LinearLayout root;

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        if (getActionBar() != null) getActionBar().hide();
        Brut.load(this);
        getWindow().setStatusBarColor(Brut.NAVY);
        getWindow().setNavigationBarColor(Brut.NAVY);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Brut.NAVY);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(44), dp(22), dp(44));
        sv.addView(root);
        setContentView(sv);
        show(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        show(i);
    }

    private void show(Intent i) {
        root.removeAllViews();
        dev.phonebridge.app.a11y.InAppA11y.guideStop(); // setup's floating guide: nothing of Thumbwire's lies over this question
        try {
            b = Bridge.get(this);
        } catch (Exception e) {
            finish();
            return;
        }
        Uri u = i.getData();
        ask = u == null ? null : u.getLastPathSegment();
        if (!b.signIn.waiting(ask)) {
            line("Nothing is waiting.", 34, Brut.WHITE, true, 0);
            line("To connect Claude, open Thumbwire and tap \"Add to Claude\".", 18, Brut.DIM, false, 16);
            button("Open Thumbwire", true, v -> {
                startActivity(new Intent(this, MainActivity.class));
                finish();
            });
            return;
        }
        root.addView(Brut.tag(this, "claude.ai"), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        line("Claude wants to", 38, Brut.WHITE, true, 18);
        line("use your phone.", 38, Brut.ACCENT, true, 0);
        line(b.lite ? "It can handle your notifications, music, contacts and apps when you ask it to."
                : "It can see your screen, tap and type when you ask it to.", 18, Brut.WHITE, false, 18);
        line("Only allow this if you just tapped \"Add to Claude\" yourself. To end it later, tap \"New link\" in Thumbwire's settings.", 15, Brut.DIM, false, 14);
        button("Allow", true, v -> answer(true));
        button("Don't allow", false, v -> answer(false));
    }

    private void answer(boolean allow) {
        if (allow && b.claudeIsActive()) { // this tap has to be the person's
            Toast.makeText(this, "Claude is using your phone right now. Wait 10 seconds, then tap Allow yourself.", Toast.LENGTH_LONG).show();
            return;
        }
        String to = b.answerSignIn(ask, allow);
        if (to == null) {
            Toast.makeText(this, "That took too long. Tap \"Add to Claude\" in Thumbwire again.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        // Back to the browser that asked: only there does the answer work.
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(to)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Uri from = getReferrer();
        Intent same = new Intent(view), browser = new Intent(view);
        if (from != null && "android-app".equals(from.getScheme()) && !getPackageName().equals(from.getHost())) same.setPackage(from.getHost());
        else same = null;
        browser.setSelector(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER));
        for (Intent i : new Intent[]{same, browser, view}) {
            if (i == null) continue;
            try {
                startActivity(i);
                finish();
                return;
            } catch (Exception ignored) { // not a browser, or gone: the next one
            }
        }
        Toast.makeText(this, "Couldn't open your browser.", Toast.LENGTH_LONG).show();
    }

    private void line(String s, int sp, int color, boolean bold, int top) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(bold ? Brut.heavy : Brut.body);
        t.setPadding(0, dp(top), 0, 0);
        root.addView(t);
    }

    private void button(String label, boolean primary, View.OnClickListener l) {
        TextView bt = new Brut.PushButton(this, label, primary, true);
        // Not when another app's window lies over it: the person may be tapping on something else.
        bt.setOnTouchListener((v, e) -> {
            if ((e.getFlags() & (MotionEvent.FLAG_WINDOW_IS_OBSCURED | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) == 0) return false;
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN)
                Toast.makeText(this, "Something floats over this screen. Move it away or close it, then tap again.", Toast.LENGTH_LONG).show();
            return true;
        });
        bt.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(primary ? 28 : 14);
        bt.setLayoutParams(lp);
        root.addView(bt);
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }
}
