package dev.phonebridge.app;

import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/** Foreground service: keeps the bridge alive. */
public class BridgeService extends Service {
    public static final String ACTION_START = "dev.phonebridge.START", ACTION_STOP = "dev.phonebridge.STOP";
    private PowerManager.WakeLock wake;
    private Thread ticker;
    private volatile boolean alive;

    public static void start(Context c, String action) {
        c.startForegroundService(new Intent(c, BridgeService.class).setAction(action));
    }

    private static volatile BridgeService self;

    @Override
    public void onCreate() {
        super.onCreate();
        self = this;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null && intent.getAction() != null ? intent.getAction() : ACTION_START;
        Bridge b;
        try {
            b = Bridge.get(this);
        } catch (Exception e) {
            Log.e(Bridge.TAG, "init", e);
            startForeground(Notify.ID_RUN, Notify.running(this, "Couldn't start"));
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(Notify.ID_RUN, Notify.running(this, "Starting…"));
        if (ACTION_STOP.equals(action) || ACTION_START.equals(action))
            b.prefs.edit().putBoolean("user_stopped", ACTION_STOP.equals(action)).apply();
        switch (action) {
            case ACTION_STOP:
                b.stopAll();
                releaseWake();
                alive = false;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            default:
                if (b.setupDone()) b.startAll();
                break;
        }
        acquireWake(b);
        startTicker(b);
        return START_STICKY;
    }

    private void acquireWake(Bridge b) {
        if (wake == null && b.prefs.getBoolean("keep_awake", true)) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonebridge:serve");
            wake.setReferenceCounted(false);
            wake.acquire();
        }
    }

    private void releaseWake() {
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
    }

    private void startTicker(Bridge b) {
        if (alive) return;
        alive = true;
        ticker = new Thread(() -> {
            String lastText = "";
            while (alive) {
                String text;
                if (!b.isRunning()) text = b.setupDone() ? "Stopped" : "Setting up…";
                else if (b.a11y.available()) text = b.linkUp() ? "Ready for Claude" : (b.usingRelay() ? "Connecting to the relay…" : "Starting the secure link…");
                else text = "Accessibility is off: open Thumbwire";
                if (!text.equals(lastText)) {
                    getSystemService(NotificationManager.class).notify(Notify.ID_RUN, Notify.running(this, text));
                    lastText = text;
                }
                Bridge.sleep(3000);
            }
        }, "status");
        ticker.setDaemon(true);
        ticker.start();
    }

    @Override
    public void onDestroy() {
        if (self == this) self = null;
        alive = false;
        releaseWake();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
