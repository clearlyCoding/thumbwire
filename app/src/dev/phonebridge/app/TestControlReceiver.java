package dev.phonebridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Test hooks for a developer's computer (only the shell user, which holds WRITE_SECURE_SETTINGS,
 * can send these; Thumbwire itself never uses adb):
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.START
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.LOCAL_URL
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.STATUS
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.VISIBLE_OPEN --ez on true
 *       (open_app skips the direct launch and always opens apps from the home screen or app drawer)
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.RELAY --es host ws://127.0.0.1:8080
 *       (an empty host switches back to Cloudflare)
 */
public class TestControlReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        try {
            Bridge b = Bridge.get(c);
            String a = intent.getAction() == null ? "" : intent.getAction();
            switch (a) {
                case "dev.phonebridge.START":
                    b.prefs.edit().putBoolean("setup_done", true).apply();
                    BridgeService.start(c, BridgeService.ACTION_START);
                    setResultData("starting");
                    break;
                case "dev.phonebridge.VISIBLE_OPEN":
                    dev.phonebridge.app.bridge.Device.testSkipDirectLaunch = intent.getBooleanExtra("on", false);
                    setResultData("visible_open=" + dev.phonebridge.app.bridge.Device.testSkipDirectLaunch);
                    break;
                case "dev.phonebridge.LOCAL_URL":
                    setResultData(b.localUrl());
                    break;
                case "dev.phonebridge.RELAY": {
                    String host = intent.getStringExtra("host");
                    if (host == null || host.trim().isEmpty()) b.setLink("cloudflare", null);
                    else b.setLink("relay", host.trim());
                    setResultData("link=" + b.linkMode() + " relay=" + b.relayHost());
                    break;
                }
                case "dev.phonebridge.STATUS":
                    setResultData("running=" + b.isRunning() + " setup=" + b.setupDone() + " accessibility=" + b.a11y.available()
                            + " link=" + b.linkMode() + " up=" + b.linkUp() + " url=" + b.connectorUrl() + " error=" + b.tunnelError());
                    break;
                default:
                    setResultData("unknown action");
            }
        } catch (Exception e) {
            setResultData("error: " + e);
        }
    }
}
