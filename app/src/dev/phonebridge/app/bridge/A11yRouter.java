package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.IOException;

/** Prefers Thumbwire's own accessibility service; falls back to the 1.0 helper app if that's what the phone has. */
public final class A11yRouter implements A11yApi {
    public static final String OFF = "Thumbwire's accessibility service is off. The user can turn it on in Settings › Accessibility › "
            + "Thumbwire (Samsung: Accessibility › Installed apps › Thumbwire), or open the Thumbwire app, which walks them through it.";
    private final A11yApi inApp, helper;

    public A11yRouter(A11yApi inApp, A11yApi helper) {
        this.inApp = inApp;
        this.helper = helper;
    }

    /** True when the in-app service is the one answering. */
    public boolean usingInApp() {
        return inApp.available();
    }

    private A11yApi pick() throws IOException {
        if (inApp.available()) return inApp;
        if (helper != null && helper.available()) return helper;
        throw new IOException(OFF);
    }

    /**
     * Whether accessibility is available, without network calls (safe on the main thread): Thumbwire's
     * own service, or the 1.0 helper as last seen. available() may ping the helper over 127.0.0.1.
     */
    public boolean availableNow() {
        return inApp.available() || (helper instanceof Companion && ((Companion) helper).knownAvailable());
    }

    @Override
    public boolean available() {
        return inApp.available() || (helper != null && helper.available());
    }

    @Override
    public JSONObject req(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        A11yApi to = pick();
        if (!method.equals("GET")) Device.mayGoOn(); // paused since the last step: this one isn't started
        if (!presses(method, path)) return to.req(method, path, body, timeoutMs);
        OwnHand.pressing();
        try {
            return to.req(method, path, body, timeoutMs);
        } finally {
            OwnHand.pressed(OwnHand.clock());
        }
    }

    /** Whether it can touch, type or press something on the screen: everything but reading and the torch. */
    static boolean presses(String method, String path) {
        return !method.equals("GET") && !path.startsWith("/torch");
    }

    @Override
    public Raw raw(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        return pick().raw(method, path, body, timeoutMs);
    }

    @Override
    public void forget() {
        if (helper != null) helper.forget();
    }

    @Override
    public boolean notificationsAvailable() {
        return inApp.notificationsAvailable() || (helper != null && helper.available());
    }

    @Override
    public JSONObject notif(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        if (!method.equals("GET")) Device.mayGoOn();
        if (inApp.notificationsAvailable()) return inApp.notif(method, path, body, timeoutMs);
        return pick().req(method, path, body, timeoutMs);
    }
}
