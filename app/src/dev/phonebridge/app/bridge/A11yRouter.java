package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.IOException;

/** Prefers Thumbwire's own accessibility service; falls back to the 1.0 helper app if that's what the phone has. */
public final class A11yRouter implements A11yApi {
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
        throw new IOException("Thumbwire's accessibility service is off. Turn it on in Settings > Accessibility.");
    }

    @Override
    public boolean available() {
        return inApp.available() || (helper != null && helper.available());
    }

    @Override
    public JSONObject req(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        return pick().req(method, path, body, timeoutMs);
    }

    @Override
    public Raw raw(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        return pick().raw(method, path, body, timeoutMs);
    }

    @Override
    public void forget() {
        if (helper != null) helper.forget();
    }
}
