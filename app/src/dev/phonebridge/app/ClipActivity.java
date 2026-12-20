package dev.phonebridge.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;

/**
 * Invisible, momentary activity: Android 10+ only lets the app in front read the clipboard, so
 * the clipboard tool starts this (over adb), it reads the clip once it has focus, hands the text
 * to {@link ClipReader} and closes. Protected by WRITE_SECURE_SETTINGS so only adb and this app can start it.
 */
public class ClipActivity extends Activity {
    private boolean done;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        overridePendingTransition(0, 0);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || done) return;
        done = true;
        String text = null, err = null;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = cm.getPrimaryClip();
            StringBuilder sb = new StringBuilder();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    CharSequence t = clip.getItemAt(i).coerceToText(this);
                    if (t != null && t.length() > 0) sb.append(sb.length() > 0 ? "\n" : "").append(t);
                }
            }
            text = sb.toString();
        } catch (Exception e) {
            err = e.toString();
        }
        ClipReader.deliver(text, err);
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!done) {
            done = true;
            ClipReader.deliver(null, "the clipboard reader lost focus (is the phone locked?)");
            finish();
        }
    }
}
