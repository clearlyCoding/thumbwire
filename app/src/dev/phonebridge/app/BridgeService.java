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
    /** The text the ongoing notification shows now (onStartCommand and the ticker both post it). */
    private volatile String shownText = "";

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
        shownText = "Starting…"; // so the ticker replaces it, even when its own text hasn't changed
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
            shownText = "";
            while (alive) {
                String text;
                if (!b.isRunning()) text = b.setupDone() ? "Paused" : "Setting up…";
                else if (b.lite || b.a11y.available()) text = b.linkUp() ? b.assistant().title + " can use your phone" : "Waiting for the internet…";
                else text = "Switched off in settings: open Thumbwire";
                if (!text.equals(shownText)) {
                    getSystemService(NotificationManager.class).notify(Notify.ID_RUN, Notify.running(this, text));
                    shownText = text;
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
