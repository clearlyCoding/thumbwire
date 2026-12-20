package dev.phonebridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.util.Log;

/** After a reboot (or an app update): start the bridge, and in Power mode switch Wireless debugging back on. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        SharedPreferences p = c.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        if (!p.getBoolean("setup_done", false) || !p.getBoolean("autostart", true)) return;
        boolean power = c.getSharedPreferences("adb", Context.MODE_PRIVATE).getBoolean("paired", false);
        if (power && c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED) {
            try {
                // Android turns Wireless debugging off at boot; it comes back on by itself on a
                // network the user marked "Always allow".
                Settings.Global.putInt(c.getContentResolver(), "adb_wifi_enabled", 1);
            } catch (Exception e) {
                Log.w("Thumbwire", "boot: " + e);
            }
        }
        try {
            BridgeService.start(c, BridgeService.ACTION_START);
        } catch (Exception e) {
            Log.w("Thumbwire", "boot start: " + e);
        }
    }
}
