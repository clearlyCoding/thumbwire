package dev.phonebridge.app.bridge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Notification history: polls the shade and records what arrived, changed and disappeared. */
public final class Notifs {
    public static final class Event {
        public final long t;
        public final String kind;
        public final Map<String, Object> n;
        Event(long t, String kind, Map<String, Object> n) { this.t = t; this.kind = kind; this.n = n; }
    }

    static final Pattern NOISE = Pattern.compile("(wireless debugging|usb debugging|adb debugging|serial console|debugging connected)",
            Pattern.CASE_INSENSITIVE);

    private final Device dev;
    public final Map<String, Map<String, Object>> current = new HashMap<>();
    private final Map<String, String> fingerprints = new HashMap<>();
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private boolean primed;

    public Notifs(Device dev) { this.dev = dev; }

    public static boolean noise(Map<String, Object> n) {
        String pkg = String.valueOf(n.get("pkg"));
        if (pkg.startsWith("dev.phonebridge")) return true;
        String blob = n.get("title") + " " + n.get("text");
        return (pkg.equals("android") || pkg.equals("com.android.systemui")) && NOISE.matcher(blob).find();
    }

    private static String fp(Map<String, Object> n) {
        return n.get("title") + "|" + n.get("text") + "|" + n.get("big_text") + "|" + n.get("updated") + "|"
                + ((List<?>) n.get("messages")).size() + n.get("lines");
    }

    public synchronized void poll() throws java.io.IOException {
        List<Map<String, Object>> list = Parse.notifications(dev.notificationsDump());
        long now = System.currentTimeMillis();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Map<String, Object> n : list) {
            String key = String.valueOf(n.get("key"));
            seen.add(key);
            String f = fp(n);
            String kind = !current.containsKey(key) ? "posted" : (!f.equals(fingerprints.get(key)) ? "updated" : null);
            current.put(key, n);
            fingerprints.put(key, f);
            if (kind != null && !noise(n)) {
                long t = now;
                if (!primed) {
                    Object c = n.get("updated") != null ? n.get("updated") : n.get("created");
                    if (c instanceof Long && (Long) c > 0) t = (Long) c;
                    kind = "posted";
                }
                add(new Event(t, kind, n));
            }
        }
        for (String key : new ArrayList<>(current.keySet())) {
            if (!seen.contains(key)) {
                Map<String, Object> n = current.remove(key);
                fingerprints.remove(key);
                if (!noise(n)) add(new Event(now, "removed", n));
            }
        }
        primed = true;
    }

    private void add(Event e) {
        events.addLast(e);
        while (events.size() > 300) events.removeFirst();
    }

    public synchronized List<Event> since(long t) {
        List<Event> out = new ArrayList<>();
        for (Event e : events) if (e.t >= t) out.add(e);
        out.sort((a, b) -> Long.compare(a.t, b.t));
        return out;
    }

    @SuppressWarnings("unchecked")
    public static String best(Map<String, Object> n) {
        List<String[]> msgs = (List<String[]>) n.get("messages");
        if (msgs != null && !msgs.isEmpty()) {
            StringBuilder s = new StringBuilder();
            for (int i = Math.max(0, msgs.size() - 6); i < msgs.size(); i++) {
                if (s.length() > 0) s.append(" / ");
                s.append(msgs.get(i)[0] == null ? "?" : msgs.get(i)[0]).append(": ").append(msgs.get(i)[1]);
            }
            return s.toString();
        }
        if (n.get("big_text") != null) return (String) n.get("big_text");
        List<String> lines = (List<String>) n.get("lines");
        if (lines != null && !lines.isEmpty()) return String.join(" / ", lines.subList(0, Math.min(8, lines.size())));
        return n.get("text") == null ? "" : (String) n.get("text");
    }

    public static String ago(Object ms, long now) {
        if (!(ms instanceof Long) || (Long) ms <= 0) return "";
        long s = (now - (Long) ms) / 1000;
        if (s < 0) return "just now";
        if (s < 60) return s + "s ago";
        if (s < 3600) return (s / 60) + "m ago";
        if (s < 86400) return (s / 3600) + "h ago";
        return (s / 86400) + "d ago";
    }

    @SuppressWarnings("unchecked")
    public static String format(Map<String, Object> n, String label, long now) {
        StringBuilder s = new StringBuilder("[" + (label != null ? label : n.get("pkg")) + "]");
        if (n.get("conversation") != null) s.append(' ').append(n.get("conversation"));
        else if (n.get("title") != null) s.append(' ').append(n.get("title"));
        String body = best(n).replace("\n", " ⏎ ");
        if (body.length() > 400) body = body.substring(0, 400) + "…";
        if (!body.isEmpty()) s.append(" — ").append(body);
        Object t = n.get("updated") != null ? n.get("updated") : (n.get("created") != null ? n.get("created") : n.get("when"));
        String a = ago(t, now);
        if (!a.isEmpty()) s.append(" (").append(a).append(')');
        List<String> extra = new ArrayList<>();
        if (n.get("sub_text") != null) extra.add((String) n.get("sub_text"));
        List<String> actions = (List<String>) n.get("actions");
        if (actions != null && !actions.isEmpty()) extra.add("buttons: " + String.join(", ", actions));
        if (Boolean.TRUE.equals(n.get("ongoing"))) extra.add("ongoing");
        if (!extra.isEmpty()) s.append(" {").append(String.join("; ", extra)).append('}');
        s.append("  key=").append(n.get("key"));
        return s.toString();
    }
}
