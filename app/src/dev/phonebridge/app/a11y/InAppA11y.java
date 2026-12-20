package dev.phonebridge.app.a11y;

import dev.phonebridge.app.bridge.A11yApi;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** {@link A11yApi} served by Thumbwire's own accessibility service, in-process (no HTTP, no token). */
public final class InAppA11y implements A11yApi {
    public static final String SERVICE = "dev.phonebridge.app/dev.phonebridge.app.a11y.ThumbwireA11yService";
    public static final String LISTENER = "dev.phonebridge.app/dev.phonebridge.app.a11y.NotifListener";

    @Override
    public boolean available() {
        return ThumbwireA11yService.instance != null;
    }

    public static boolean listenerConnected() {
        return NotifListener.instance != null;
    }

    @Override
    public JSONObject req(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        Raw r = raw(method, path, body, timeoutMs);
        try {
            return new JSONObject(new String(r.body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("bad accessibility reply");
        }
    }

    @Override
    public Raw raw(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        ThumbwireA11yService svc = ThumbwireA11yService.instance;
        if (svc == null) throw new IOException("Thumbwire's accessibility service is off. Turn it on in Settings > Accessibility.");
        Call.Response resp;
        try {
            resp = new Api(svc).dispatch(new Call.Request(method, path,
                    body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(String.valueOf(e.getMessage()));
        }
        if (resp.code >= 400) {
            String msg = new String(resp.body, StandardCharsets.UTF_8);
            try {
                msg = new JSONObject(msg).optString("error", msg);
            } catch (Exception ignored) {
            }
            throw new IOException(msg);
        }
        Raw r = new Raw();
        r.body = resp.body;
        Map<String, List<String>> h = new HashMap<>();
        for (Map.Entry<String, String> e : resp.headers.entrySet()) h.put(e.getKey(), Collections.singletonList(e.getValue()));
        r.headers = h;
        return r;
    }

    @Override
    public void forget() {
    }
}
