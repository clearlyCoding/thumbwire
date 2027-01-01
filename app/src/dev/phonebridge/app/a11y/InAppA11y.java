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

    /** The line at the top of the phone. Only Thumbwire's own accessibility service can draw it: without that, nothing shows. */
    public static final dev.phonebridge.app.bridge.NowLine.Strip STRIP = new dev.phonebridge.app.bridge.NowLine.Strip() {
        @Override
        public void show(String text) {
            ThumbwireA11yService s = ThumbwireA11yService.instance;
            if (s != null) s.strip.show(text);
        }

        @Override
        public void show(String text, String button, Runnable tapped) {
            ThumbwireA11yService s = ThumbwireA11yService.instance;
            if (s != null) s.strip.show(text, button, tapped);
        }

        @Override
        public boolean showing() {
            ThumbwireA11yService s = ThumbwireA11yService.instance;
            return s != null && s.strip.showing();
        }

        @Override
        public void hideAfter(long ms) {
            ThumbwireA11yService s = ThumbwireA11yService.instance;
            if (s != null) s.strip.hideAfter(ms);
        }

        @Override
        public void working(boolean on) {
            ThumbwireA11yService s = ThumbwireA11yService.instance;
            if (s != null) s.strip.working(on);
        }
    };

    // ------------------------------------------------------------------ setup's floating guide (see Guide)

    /** Two lines at the top of the screen, over whatever comes up next. Nothing without the accessibility service. */
    public static void guideTop(String title, String sub, long forMs) {
        ThumbwireA11yService s = ThumbwireA11yService.instance;
        if (s != null) s.guide.top(title, sub, forMs);
    }

    /** Points at the next button on the assistant's page, in one of these apps only. */
    public static void guideAt(GuidePage page, java.util.Set<String> apps, long forMs) {
        ThumbwireA11yService s = ThumbwireA11yService.instance;
        if (s != null) s.guide.pointAt(page, apps, forMs);
    }

    public static boolean guiding() {
        ThumbwireA11yService s = ThumbwireA11yService.instance;
        return s != null && s.guide.active();
    }

    public static void guideStop() {
        ThumbwireA11yService s = ThumbwireA11yService.instance;
        if (s != null) s.guide.stop();
    }

    public static boolean listenerConnected() {
        return NotifListener.instance != null;
    }

    /** Runs r (on the main thread; keep it short) whenever a notification is posted, updated or removed. */
    public static void setNotificationHook(Runnable r) {
        NotifListener.hook = r;
    }

    /** The listener's component, which MediaSessionManager.getActiveSessions() asks for. */
    public static android.content.ComponentName listenerComponent(android.content.Context c) {
        return new android.content.ComponentName(c, NotifListener.class);
    }

    /**
     * Do Not Disturb through the notification listener (allowed for an enabled listener, no
     * separate Do Not Disturb access needed). Returns false when notification access is off.
     */
    public static boolean requestInterruptionFilter(int filter) {
        NotifListener l = NotifListener.instance;
        if (l == null) return false;
        l.requestInterruptionFilter(filter);
        return true;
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
        boolean notif = path.startsWith("/notification") && NotifListener.instance != null;
        if (svc == null && !notif) throw new IOException(dev.phonebridge.app.bridge.A11yRouter.OFF);
        // The assistant is using the phone: setup's guide is out of its way and out of its pictures first.
        if (svc != null && !path.startsWith("/notification")) svc.guide.stop();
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

    @Override
    public boolean notificationsAvailable() {
        return NotifListener.instance != null;
    }
}
