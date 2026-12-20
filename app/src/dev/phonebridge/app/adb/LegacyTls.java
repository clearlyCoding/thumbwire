package dev.phonebridge.app.adb;

import java.security.Provider;

import javax.net.ssl.SSLSocket;

/**
 * Android 11 only. Its platform TLS can export keying material (RFC 5705) but hides the call from
 * apps, so pairing there uses the Conscrypt library bundled with the app (org.conscrypt, Apache-2.0).
 * Loaded lazily: Android 12 and later never touch this class or its native library.
 */
final class LegacyTls {
    private static Provider provider;

    private LegacyTls() {}

    static synchronized Provider provider() {
        if (provider == null) provider = org.conscrypt.Conscrypt.newProvider();
        return provider;
    }

    static byte[] exportKeyingMaterial(SSLSocket socket, String label, int length) throws Exception {
        return org.conscrypt.Conscrypt.exportKeyingMaterial(socket, label, null, length);
    }
}
