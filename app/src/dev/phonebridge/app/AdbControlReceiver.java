package dev.phonebridge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Control from a computer or tests over adb (only senders holding WRITE_SECURE_SETTINGS, i.e.
 * the adb shell, can reach it):
 *   am broadcast -n dev.phonebridge.app/.AdbControlReceiver -a dev.phonebridge.PAIR --es code 123456
 *   am broadcast -n dev.phonebridge.app/.AdbControlReceiver -a dev.phonebridge.LOCAL_URL
 *   am broadcast -n dev.phonebridge.app/.AdbControlReceiver -a dev.phonebridge.START   (tests: start without pairing, Standard mode)
 */
public class AdbControlReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        try {
            Bridge b = Bridge.get(c);
            String a = intent.getAction() == null ? "" : intent.getAction();
            switch (a) {
                case "dev.phonebridge.PAIR": {
                    String code = intent.getStringExtra("code");
                    String clean = code == null ? "" : code.replaceAll("\\D", "");
                    new Thread(() -> BridgeService.pair(b, clean), "pair").start();
                    setResultData("pairing started");
                    break;
                }
                case "dev.phonebridge.START":
                    b.prefs.edit().putBoolean("setup_done", true).apply();
                    BridgeService.start(c, BridgeService.ACTION_START);
                    setResultData("starting");
                    break;
                case "dev.phonebridge.LOCAL_URL":
                    setResultData(b.localUrl());
                    break;
                case "dev.phonebridge.STATUS":
                    setResultData("adb=" + b.adb.state() + " (" + b.adb.message() + ") running=" + b.isRunning()
                            + " setup=" + b.setupDone() + " step=" + b.setupStep + " error=" + b.setupError + " url=" + b.connectorUrl());
                    break;
                default:
                    setResultData("unknown action");
            }
        } catch (Exception e) {
            setResultData("error: " + e);
        }
    }
}
