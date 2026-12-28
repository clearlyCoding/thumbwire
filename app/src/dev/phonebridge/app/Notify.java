package dev.phonebridge.app;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/** Notifications: the running service, and alerts. */
public final class Notify {
    static final String CH_RUN = "run", CH_ALERT = "alert", CH_OPEN = "open";
    public static final int ID_RUN = 1, ID_ALERT = 3, ID_OPEN = 4;

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_RUN, "Thumbwire running", NotificationManager.IMPORTANCE_LOW));
        nm.deleteNotificationChannel("pair"); // 1.0's pairing channels
        nm.deleteNotificationChannel("pairing");
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Alerts", NotificationManager.IMPORTANCE_HIGH));
        nm.createNotificationChannel(new NotificationChannel(CH_OPEN, "Tap to open", NotificationManager.IMPORTANCE_HIGH));
    }

    // ---- Opening apps without the accessibility service (Thumbwire Lite, or the full app with it off)

    /** "Display over other apps" is on: Android then lets Thumbwire open apps from the background. */
    public static boolean overlay(Context c) {
        return android.provider.Settings.canDrawOverlays(c);
    }

    /** Thumbwire itself is on screen, so Android lets it open other apps. */
    public static boolean inFront() {
        ActivityManager.RunningAppProcessInfo i = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(i);
        return i.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
    }

    /** A PendingIntent for an activity Thumbwire starts, for a tap-to-open notice. */
    public static PendingIntent activity(Context c, Intent i) {
        return PendingIntent.getActivity(c, i.filterHashCode(), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /**
     * A notice the user taps to open what Android wouldn't let Thumbwire open from the background (a tap
     * on a notification is always allowed). quiet: a silent backup after a start Thumbwire can't confirm.
     */
    public static void tapToOpen(Context c, CharSequence what, PendingIntent pi, boolean quiet) {
        channels(c);
        // Both on CH_OPEN: on a low channel Android files the quiet one in its Silent section, where a tap
        // on the collapsed group opened Thumbwire. The quiet one stays silent through its group alert.
        Notification n = new Notification.Builder(c, CH_OPEN)
                .setSmallIcon(R.drawable.ic_stat_thumbwire)
                .setContentTitle(quiet ? "Didn't open? Tap here" : "Tap to open " + what)
                .setContentText(quiet ? "Opens " + what + "." : dev.phonebridge.app.bridge.Assistant.now().title + " asked to open it, and Android needs your tap.")
                .setGroup("phonebridge.open")
                .setGroupAlertBehavior(quiet ? Notification.GROUP_ALERT_SUMMARY : Notification.GROUP_ALERT_ALL)
                .setAutoCancel(true)
                .setTimeoutAfter(quiet ? 60_000 : 600_000)
                .setContentIntent(pi)
                .build();
        c.getSystemService(NotificationManager.class).notify(ID_OPEN, n);
    }

    /** How a start without accessibility went: Thumbwire was in front, it used the overlay permission, or it posted a notice. */
    public enum Opened { FRONT, OVERLAY, NOTICE }

    /** Starts an activity without the accessibility service, or posts a tap-to-open notice where Android would block it. */
    public static Opened open(Context c, Intent i, CharSequence what) {
        if (inFront()) {
            c.startActivity(i);
            return Opened.FRONT;
        }
        PendingIntent pi = activity(c, i);
        if (overlay(c)) {
            c.startActivity(i);
            tapToOpen(c, what, pi, true);
            return Opened.OVERLAY;
        }
        tapToOpen(c, what, pi, false);
        return Opened.NOTICE;
    }

    /** The same for another app's PendingIntent (a notification's), sent with Thumbwire's background-start rights. */
    public static Opened send(Context c, PendingIntent pi, android.os.Bundle opts, CharSequence what) throws PendingIntent.CanceledException {
        boolean front = inFront();
        if (front || overlay(c)) {
            pi.send(c, 0, null, null, null, null, opts);
            if (!front) tapToOpen(c, what, pi, true);
            return front ? Opened.FRONT : Opened.OVERLAY;
        }
        tapToOpen(c, what, pi, false);
        return Opened.NOTICE;
    }

    /** What to tell Claude after open(): Thumbwire can't see the screen without accessibility. */
    public static String said(Opened o, String what) {
        switch (o) {
            case FRONT: return "Opened " + what + ".";
            case OVERLAY: return "Asked Android to open " + what + ". Thumbwire can't see the screen here, so it can't confirm; "
                    + "if it didn't come up, the user can tap the \"Didn't open? Tap here\" notice.";
            default: return "Android doesn't let Thumbwire open " + what + " while it's in the background, so a \"Tap to open\" "
                    + "notice is on the phone: ask the user to tap it. Turning on \"Display over other apps\" for Thumbwire "
                    + "(Settings and help in the app) lets it open apps directly.";
        }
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
                .setContentTitle("Thumbwire is on")
                .setGroup("phonebridge.run")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openApp(c))
                .addAction(new Notification.Action.Builder(null, "Pause", ps).build())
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

    static void clearAlert(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID_ALERT);
    }
}
