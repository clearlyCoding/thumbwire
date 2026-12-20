package dev.phonebridge.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * Receives {port, token} from Thumbwire. The manifest requires the sender to hold
 * WRITE_SECURE_SETTINGS, which only the adb shell and the system have.
 */
public class ConfigReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String token = intent.getStringExtra("token");
        int port = intent.getIntExtra("port", 8766);
        if (token == null || token.length() < 16 || port < 1024 || port > 65535) {
            setResultCode(1);
            setResultData("invalid config");
            return;
        }
        SharedPreferences p = context.getSharedPreferences("cfg", Context.MODE_PRIVATE);
        p.edit().putString("token", token).putInt("port", port).apply();
        CompanionService s = CompanionService.instance;
        if (s != null) s.restartServer();
        Log.i(CompanionService.TAG, "configured port " + port);
        setResultCode(0);
        setResultData("configured");
    }
}
