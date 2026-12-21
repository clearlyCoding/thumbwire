package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Notifications from Thumbwire's listener, in the shape the tools use, and Do Not Disturb names. */
public final class Parse {
    public static final String[] ZEN = {"off", "priority only", "total silence", "alarms only"};

    /** Notifications from Thumbwire's listener (GET /notifications), as the tools use them. */
    public static List<Map<String, Object>> listenerNotifications(org.json.JSONArray arr) {
        List<Map<String, Object>> recs = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Map<String, Object> r = new HashMap<>();
            r.put("pkg", o.optString("package"));
            r.put("key", o.optString("key"));
            r.put("category", jstr(o, "category"));
            long post = o.optLong("post_time");
            if (post > 0) {
                r.put("created", post);
                r.put("updated", post);
            }
            if (o.optLong("when") > 0) r.put("when", o.optLong("when"));
            r.put("ongoing", o.optBoolean("ongoing"));
            r.put("group_summary", o.optBoolean("group_summary"));
            r.put("title", jstr(o, "title"));
            r.put("text", jstr(o, "text"));
            r.put("big_text", jstr(o, "big_text"));
            r.put("sub_text", jstr(o, "sub_text"));
            r.put("conversation", jstr(o, "conversation"));
            List<String> lines = new ArrayList<>();
            org.json.JSONArray la = o.optJSONArray("lines");
            for (int k = 0; la != null && k < la.length(); k++) if (!la.optString(k).isEmpty()) lines.add(la.optString(k));
            r.put("lines", lines);
            List<String[]> msgs = new ArrayList<>();
            org.json.JSONArray ma = o.optJSONArray("messages");
            for (int k = 0; ma != null && k < ma.length(); k++) {
                org.json.JSONObject m = ma.optJSONObject(k);
                if (m != null && jstr(m, "text") != null) msgs.add(new String[]{jstr(m, "sender"), jstr(m, "text")});
            }
            r.put("messages", msgs);
            List<String> actions = new ArrayList<>();
            org.json.JSONArray aa = o.optJSONArray("actions");
            for (int k = 0; aa != null && k < aa.length(); k++) {
                org.json.JSONObject a = aa.optJSONObject(k);
                if (a != null) actions.add(a.optString("title"));
            }
            r.put("actions", actions);
            recs.add(r);
        }
        return recs;
    }

    private static String jstr(org.json.JSONObject o, String k) {
        if (!o.has(k) || o.isNull(k)) return null;
        String v = o.optString(k, null);
        return v == null || v.isEmpty() ? null : v;
    }
}
