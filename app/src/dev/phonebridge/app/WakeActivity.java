package dev.phonebridge.app;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/**
 * Invisible, momentary screen for Standard mode (no adb): turns the display on and, when asked,
 * asks Android to dismiss the lock screen. A lock screen without a PIN goes away; one with a PIN
 * shows its PIN pad, which the unlock tool then fills through accessibility. Closes itself.
 */
public class WakeActivity extends Activity {
    public static final String EXTRA_DISMISS = "dismiss";
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        overridePendingTransition(0, 0);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (getIntent().getBooleanExtra(EXTRA_DISMISS, false) && km != null && km.isKeyguardLocked()) {
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() { close(); }

                @Override
                public void onDismissError() { close(); }

                @Override
                public void onDismissCancelled() { close(); }
            });
            h.postDelayed(this::close, 20000);
        } else {
            h.postDelayed(this::close, 400);
        }
    }

    private void close() {
        if (isFinishing()) return;
        finish();
        overridePendingTransition(0, 0);
    }
}
