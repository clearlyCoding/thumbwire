package dev.phonebridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;

/** Notifications: the running service, the pairing-code entry, and alerts. */
public final class Notify {
    static final String CH_RUN = "run", CH_PAIR = "pairing", CH_ALERT = "alert";
    public static final int ID_RUN = 1, ID_PAIR = 2, ID_ALERT = 3, ID_PAIR_POP = 4;
    public static final String KEY_CODE = "pairing_code";

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_RUN, "Thumbwire running", NotificationManager.IMPORTANCE_LOW));
        nm.deleteNotificationChannel("pair"); // older, noisier channel
        NotificationChannel pair = new NotificationChannel(CH_PAIR, "Pairing code", NotificationManager.IMPORTANCE_HIGH);
        pair.setSound(null, null); // pops up over Settings, silently
        pair.enableVibration(false);
        nm.createNotificationChannel(pair);
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Alerts", NotificationManager.IMPORTANCE_HIGH));
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static Notification running(Context c, String text) {
        channels(c);
        Intent stop = new Intent(c, BridgeService.class).setAction(BridgeService.ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(c, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(c, CH_RUN)
                .setSmallIcon(R.drawable.ic_stat_thumbwire)
                .setContentTitle("Thumbwire is running")
                .setGroup("phonebridge.run")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openApp(c))
                .addAction(new Notification.Action.Builder(null, "Stop", ps).build())
                .build();
    }

    /**
     * "Enter the pairing code" with an inline reply box, so the Settings dialog can stay open.
     * popUp: alert again (heads-up over Settings) instead of updating quietly.
     */
    /** True while setup is waiting for the pairing code: the prompt is then the service's only notification. */
    static volatile boolean pairingActive;
    private static volatile String pairText;

    static String pairText() {
        return pairText;
    }

    public static void pairingPrompt(Context c, String status, boolean popUp) {
        pairText = status;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.notify(ID_PAIR, pairingNotification(c, status, false, false));
        nm.cancel(ID_PAIR_POP);
        // Android never re-alerts for updates to a foreground service's notification, so popping the
        // prompt up again over Settings takes a separate, short-lived copy (same reply button).
        if (popUp) nm.notify(ID_PAIR_POP, pairingNotification(c, status, true, true));
    }

    /** Drop the short-lived pop-up copy (after a code was typed, or pairing finished). */
    public static void cancelPairingPopUp(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID_PAIR_POP);
    }

    /** The current pairing prompt (for the service to show as its own notification). */
    static Notification currentPairingNotification(Context c, boolean popUp) {
        return pairingNotification(c, pairText, popUp, false);
    }

    static Notification pairingNotification(Context c, String status, boolean popUp, boolean transientCopy) {
        channels(c);
        Intent i = new Intent(c, BridgeService.class).setAction(BridgeService.ACTION_PAIR);
        PendingIntent pi = PendingIntent.getForegroundService(c, 2, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        RemoteInput ri = new RemoteInput.Builder(KEY_CODE).setLabel("6-digit Wi-Fi pairing code").build();
        Notification.Action act = new Notification.Action.Builder(null, "Enter pairing code", pi).addRemoteInput(ri).build();
        // Tapping the notification itself must not open an app (that would close the Settings dialog):
        // it pops the notification up again with its "Enter pairing code" button showing.
        Intent again = new Intent(c, BridgeService.class).setAction(BridgeService.ACTION_PAIR_PROMPT).putExtra("again", true);
        PendingIntent pa = PendingIntent.getForegroundService(c, 3, again, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = status != null ? status
                : "In Wireless debugging tap 'Pair device with pairing code'. Keep it open, then tap 'Enter pairing code' here and type the 6-digit code.";
        Notification.Builder nb = new Notification.Builder(c, CH_PAIR)
                .setSmallIcon(R.drawable.ic_stat_thumbwire)
                .setContentTitle("Thumbwire: enter the pairing code")
                .setGroup(transientCopy ? "phonebridge.pairpop" : "phonebridge.pair")
                .setColor(0xFF0A5CFF)
                .setColorized(!transientCopy) // honoured for the service's notification: sorts it to the top
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_STATUS)
                .setOnlyAlertOnce(!popUp)
                .setContentIntent(pa)
                .addAction(act);
        if (transientCopy) nb.setTimeoutAfter(12_000).setAutoCancel(true);
        else nb.setOngoing(true);
        return nb.build();
    }

    public static void cancelPairing(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.cancel(ID_PAIR);
        nm.cancel(ID_PAIR_POP);
    }

    static void alert(Context c, String title, String text) {
        channels(c);
        Notification n = new Notification.Builder(c, CH_ALERT)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setGroup("phonebridge.alert")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(c))
                .build();
        c.getSystemService(NotificationManager.class).notify(ID_ALERT, n);
    }

    static void urlChanged(Context c) {
        alert(c, "Thumbwire: new connector link", "The tunnel restarted with a new address. Open Thumbwire, tap 'Copy link', "
                + "and update the connector in Claude's settings.");
    }

    static void clearAlert(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID_ALERT);
    }
}
