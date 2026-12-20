package dev.phonebridge.app;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;

import dev.phonebridge.app.adb.AdbManager;

/**
 * While the user is pairing, watch for the phone's pairing service (adbd advertises
 * _adb-tls-pairing._tcp over mDNS exactly while "Pair device with pairing code" is open).
 * When it appears, pop the code-entry notification up over Settings, so the user sees its
 * "Enter pairing code" button without pulling down the shade, and remember the port.
 */
final class PairWatch {
    private static final String TYPE = "_adb-tls-pairing._tcp";
    private static final long MAX_MS = 10 * 60_000;

    private static NsdManager.DiscoveryListener listener;
    private static NsdManager nsd;
    private static volatile int port;
    private static long startedAt;

    private PairWatch() {}

    static int portHint() {
        return port;
    }

    static synchronized void start(Bridge b) {
        startedAt = System.currentTimeMillis();
        if (listener != null) return;
        Context c = b.ctx.getApplicationContext();
        nsd = (NsdManager) c.getSystemService(Context.NSD_SERVICE);
        port = 0;
        listener = new NsdManager.DiscoveryListener() {
            public void onStartDiscoveryFailed(String t, int e) {
                Log.w(Bridge.TAG, "pairing watch: discovery failed " + e);
                clear();
            }
            public void onStopDiscoveryFailed(String t, int e) {}
            public void onDiscoveryStarted(String t) {}
            public void onDiscoveryStopped(String t) {}
            public void onServiceLost(NsdServiceInfo s) {}
            public void onServiceFound(NsdServiceInfo s) {
                if (System.currentTimeMillis() - startedAt > MAX_MS) {
                    stop(c);
                    return;
                }
                try {
                    nsd.resolveService(s, new NsdManager.ResolveListener() {
                        public void onResolveFailed(NsdServiceInfo si, int e) {
                            Notify.pairingPrompt(c, "Type the 6-digit Wi-Fi pairing code shown in Settings.", true);
                        }
                        public void onServiceResolved(NsdServiceInfo si) {
                            if (!AdbManager.isLocal(si.getHost())) return; // another phone on this Wi-Fi
                            port = si.getPort();
                            Notify.pairingPrompt(c, "Type the 6-digit Wi-Fi pairing code shown in Settings.", true);
                        }
                    });
                } catch (Exception e) {
                    Notify.pairingPrompt(c, "Type the 6-digit Wi-Fi pairing code shown in Settings.", true);
                }
            }
        };
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception e) {
            Log.w(Bridge.TAG, "pairing watch", e);
            listener = null;
        }
    }

    private static synchronized void clear() {
        listener = null;
    }

    static synchronized void stop(Context c) {
        if (listener != null && nsd != null) {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
            }
        }
        listener = null;
    }
}
