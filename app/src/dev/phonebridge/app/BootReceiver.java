package dev.phonebridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/** After a reboot (or an app update): start the bridge. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        SharedPreferences p = c.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        if (!p.getBoolean("setup_done", false) || !p.getBoolean("autostart", true)) return;
        try {
            BridgeService.start(c, BridgeService.ACTION_START);
        } catch (Exception e) {
            Log.w("Thumbwire", "boot start: " + e);
        }
    }
}
