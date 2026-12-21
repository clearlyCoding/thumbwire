package dev.phonebridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** Notifications: the running service, and alerts. */
public final class Notify {
    static final String CH_RUN = "run", CH_ALERT = "alert";
    public static final int ID_RUN = 1, ID_ALERT = 3;

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_RUN, "Thumbwire running", NotificationManager.IMPORTANCE_LOW));
        nm.deleteNotificationChannel("pair"); // 1.0's pairing channels
        nm.deleteNotificationChannel("pairing");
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
