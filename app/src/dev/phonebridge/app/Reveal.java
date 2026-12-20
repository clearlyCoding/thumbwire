package dev.phonebridge.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * reveal_masked: asks the user on the phone whether Claude may see one masked value. A heads-up
 * notification with "Allow once" and "Deny"; no answer within the timeout counts as Deny.
 */
public final class Reveal {
    static final String CH = "privacy";
    static final String ACTION = "dev.phonebridge.REVEAL";
    private static final Map<Integer, Object[]> pending = new ConcurrentHashMap<>(); // id -> {latch, Boolean answer}
    private static int next = 100;

    private Reveal() {}

    /** Blocks until the user answers or timeoutMs passes; true only for "Allow once". */
    public static boolean ask(Context c, String title, String text, long timeoutMs) throws InterruptedException {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "Privacy requests from Claude", NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(ch);
        int id;
        synchronized (Reveal.class) {
            id = next++;
        }
        CountDownLatch latch = new CountDownLatch(1);
        Object[] slot = {latch, Boolean.FALSE};
        pending.put(id, slot);
        Notification n = new Notification.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat_thumbwire)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setTimeoutAfter(timeoutMs)
                .setDeleteIntent(answer(c, id, false))
                .addAction(new Notification.Action.Builder(null, "Allow once", answer(c, id, true)).build())
                .addAction(new Notification.Action.Builder(null, "Deny", answer(c, id, false)).build())
                .build();
        nm.notify(id, n);
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            return Boolean.TRUE.equals(slot[1]);
        } finally {
            pending.remove(id);
            nm.cancel(id);
        }
    }

    private static PendingIntent answer(Context c, int id, boolean allow) {
        Intent i = new Intent(c, Receiver.class).setAction(ACTION).putExtra("id", id).putExtra("allow", allow);
        return PendingIntent.getBroadcast(c, id * 2 + (allow ? 1 : 0), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** The notification's buttons. Not exported: only this app's own notification can reach it. */
    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            Object[] slot = pending.get(intent.getIntExtra("id", -1));
            if (slot == null) return;
            slot[1] = intent.getBooleanExtra("allow", false);
            ((CountDownLatch) slot[0]).countDown();
        }
    }
}
