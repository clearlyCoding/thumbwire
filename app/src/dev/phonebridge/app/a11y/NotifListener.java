package dev.phonebridge.app.a11y;

import android.service.notification.NotificationListenerService;

/** Thumbwire's notification listener: notification buttons, replies and (Standard mode) the notification list. */
public class NotifListener extends NotificationListenerService {
    static volatile NotifListener instance;

    @Override
    public void onListenerConnected() {
        instance = this;
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }
}
