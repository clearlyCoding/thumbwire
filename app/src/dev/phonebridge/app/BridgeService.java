package dev.phonebridge.app;

import android.app.NotificationManager;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import dev.phonebridge.app.adb.AdbManager;

/** Foreground service: keeps the bridge alive, handles pairing codes typed into the notification. */
public class BridgeService extends Service {
    public static final String ACTION_START = "dev.phonebridge.START", ACTION_STOP = "dev.phonebridge.STOP",
            ACTION_PAIR = "dev.phonebridge.PAIR", ACTION_SETUP = "dev.phonebridge.SETUP",
            ACTION_PAIR_PROMPT = "dev.phonebridge.PAIR_PROMPT";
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

    /** Pairing is over: back to the normal status notification, and drop the prompt. */
    static void showRunning(Context c) {
        Notify.pairingActive = false;
        BridgeService s = self;
        if (s != null) s.startForeground(Notify.ID_RUN, Notify.running(s, "Setting up…"));
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.cancel(Notify.ID_PAIR);
        nm.cancel(Notify.ID_PAIR_POP);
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
        // While setup waits for the pairing code, the prompt is the service's only notification:
        // a second one would let Android bundle them, and tapping a bundle opens the app, which
        // closes the Settings pairing dialog.
        boolean pairUi = !b.setupDone() && !ACTION_STOP.equals(action)
                && (ACTION_PAIR_PROMPT.equals(action) || ACTION_PAIR.equals(action) || Notify.pairingActive);
        if (pairUi) {
            Notify.pairingActive = true;
            startForeground(Notify.ID_PAIR, Notify.currentPairingNotification(this, ACTION_PAIR_PROMPT.equals(action)));
            getSystemService(NotificationManager.class).cancel(Notify.ID_RUN);
        } else {
            startForeground(Notify.ID_RUN, Notify.running(this, "Starting…"));
        }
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
            case ACTION_PAIR: {
                Bundle r = RemoteInput.getResultsFromIntent(intent);
                CharSequence code = r == null ? null : r.getCharSequence(Notify.KEY_CODE);
                String c = code == null ? "" : code.toString().replaceAll("\\D", "");
                new Thread(() -> pair(b, c), "pair").start();
                break;
            }
            case ACTION_PAIR_PROMPT:
                // First time: the service's new notification alerts by itself. Again (tapped in the shade): pop a copy up.
                if (!pairUi || intent.getBooleanExtra("again", false)) Notify.pairingPrompt(this, Notify.pairText(), true);
                PairWatch.start(b);
                break;
            case ACTION_SETUP:
                new Thread(b::finishSetup, "setup").start();
                break;
            default:
                if (b.setupDone()) b.startAll();
                break;
        }
        acquireWake(b);
        startTicker(b);
        return START_STICKY;
    }

    static void pair(Bridge b, String code) {
        Context c = b.ctx;
        if (code.length() != 6) {
            Notify.pairingPrompt(c, "That wasn't 6 digits. Type the code shown under 'Wi-Fi pairing code'.", true);
            return;
        }
        Notify.pairingPrompt(c, "Pairing…", false);
        try {
            b.adb.pair(code, PairWatch.portHint());
            PairWatch.stop(c);
            showRunning(c);
            b.setupStep = "Paired. Finishing setup…";
            b.changed();
            b.finishSetup();
            if (b.setupDone()) Notify.alert(c, "Thumbwire is ready", "Open Thumbwire to copy your Claude connector link.");
        } catch (Exception e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            Notify.pairingPrompt(c, "Pairing failed: " + m + " Open 'Pair device with pairing code' again and enter the new code.", true);
            b.setupError = m;
            b.changed();
        }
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
            AdbManager.State lastState = null;
            while (alive) {
                String text;
                AdbManager.State st = b.adb.state();
                boolean power = b.adb.isPaired(), reach = st == AdbManager.State.CONNECTED || b.a11y.available();
                if (!b.isRunning()) text = b.setupDone() ? "Stopped" : "Setting up…";
                else if (reach) text = b.connectorUrl() != null ? "Ready for Claude" : "Starting the secure link…";
                else if (!power) text = "Accessibility is off: open Thumbwire";
                else text = "Waiting for the phone: " + st.name().toLowerCase().replace('_', ' ');
                if (!text.equals(lastText) && !Notify.pairingActive) {
                    getSystemService(NotificationManager.class).notify(Notify.ID_RUN, Notify.running(this, text));
                    lastText = text;
                }
                if (st != lastState && b.isRunning() && b.adb.isPaired() && !b.a11y.available()) {
                    if (st == AdbManager.State.WIRELESS_OFF)
                        Notify.alert(this, "Thumbwire can't reach the phone", "Turn Wireless debugging back on (Developer options, or its quick tile).");
                    else if (st == AdbManager.State.NOT_PAIRED)
                        Notify.alert(this, "Thumbwire needs pairing again", "Open Thumbwire and tap Pair.");
                    else if (st == AdbManager.State.CONNECTED) Notify.clearAlert(this);
                    lastState = st;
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
