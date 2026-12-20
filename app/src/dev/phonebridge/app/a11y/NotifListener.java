package dev.phonebridge.app.a11y;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Thumbwire's notification listener: the notification list (Standard mode), buttons, replies, snooze and Do Not Disturb. */
public class NotifListener extends NotificationListenerService {
    static volatile NotifListener instance;
    /** Called (on the main thread) whenever a notification is posted, updated or removed. */
    static volatile Runnable hook;

    @Override
    public void onListenerConnected() {
        instance = this;
        poke();
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        poke();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        poke();
    }

    private static void poke() {
        Runnable r = hook;
        if (r != null) r.run();
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }
}
