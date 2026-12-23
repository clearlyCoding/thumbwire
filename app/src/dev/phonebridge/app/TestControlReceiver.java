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
 *       (another relay, such as a local test relay; an empty host goes back to the app's own)
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.PLUS --ez on true
 *       (offer Claude the Plus tools; false: the Lite tools only, as without Plus. Until sign-in sets the
 *       account's plan, this is how a test phone gets Plus. The Lite build ignores it.)
 *   am broadcast -n dev.phonebridge.app/.TestControlReceiver -a dev.phonebridge.PLUS --ei state 2 --ez yearly true
 *       (any plan state, as the screens show it: 0 Free, 1 Plus, 2 Plus ended)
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
                    b.setRelay(host);
                    setResultData("relay=" + b.relayHost());
                    break;
                }
                case "dev.phonebridge.PLUS":
                    if (intent.hasExtra("state")) b.tools.plan.set(intent.getIntExtra("state", 0), intent.getBooleanExtra("yearly", false));
                    else b.tools.plan.setPlus(intent.getBooleanExtra("on", false));
                    setResultData("plan=" + b.tools.plan.name());
                    break;
                case "dev.phonebridge.STATUS":
                    setResultData("running=" + b.isRunning() + " setup=" + b.setupDone() + " accessibility=" + b.a11y.available()
                            + " relay=" + b.relayHost() + " up=" + b.linkUp() + " url=" + b.connectorUrl() + " error=" + b.linkError() + " plan=" + b.tools.plan.name());
                    break;
                default:
                    setResultData("unknown action");
            }
        } catch (Exception e) {
            setResultData("error: " + e);
        }
    }
}
