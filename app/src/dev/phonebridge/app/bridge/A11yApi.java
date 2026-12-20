package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * The accessibility side of the phone: screen tree, gestures, typing, screenshots, notifications.
 * Served in-process by Thumbwire's own accessibility service ({@code a11y.InAppA11y}) or, for
 * phones still set up with 1.0, by the separate helper app over 127.0.0.1 ({@link Companion}).
 */
public interface A11yApi {
    boolean available();

    JSONObject req(String method, String path, JSONObject body, int timeoutMs) throws IOException;

    Raw raw(String method, String path, JSONObject body, int timeoutMs) throws IOException;

    /** Drop any cached "available" answer, e.g. after a failure. */
    void forget();

    /** Notification calls (/notifications, /notification) can be served. */
    default boolean notificationsAvailable() { return available(); }

    /** A notification call; Thumbwire's own listener answers these even while its accessibility service is off. */
    default JSONObject notif(String method, String path, JSONObject body, int timeoutMs) throws IOException {
        return req(method, path, body, timeoutMs);
    }

    final class Raw {
        public byte[] body;
        public Map<String, List<String>> headers;

        public String header(String k) {
            List<String> v = headers == null ? null : headers.get(k);
            return v == null || v.isEmpty() ? null : v.get(0);
        }
    }
}
