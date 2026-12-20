package dev.phonebridge.companion;

import android.service.notification.NotificationListenerService;

/** Granted with `cmd notification allow_listener` over adb; gives notification buttons and replies. */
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
