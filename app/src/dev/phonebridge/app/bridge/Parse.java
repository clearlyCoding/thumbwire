package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsers for dumpsys output (ported from the Python bridge; verified on real Android 11 output). */
public final class Parse {
    static String find(String text, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.MULTILINE).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** `dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'` -> {package, activity, system_window} */
    public static Map<String, String> focus(String text) {
        Map<String, String> out = new HashMap<>();
        for (String line : text.split("\n")) {
            String s = line.trim();
            if (s.startsWith("mCurrentFocus=")) {
                Matcher m = Pattern.compile("Window\\{[0-9a-f]+ u\\d+ ([^}]+)\\}").matcher(s);
                if (m.find()) {
                    String name = m.group(1);
                    out.put("window", name);
                    int slash = name.indexOf('/');
                    if (slash > 0 && !name.contains(" ")) {
                        out.put("package", name.substring(0, slash));
                        out.put("activity", name.substring(slash + 1));
                    }
                }
            } else if (s.startsWith("mFocusedApp=") && !out.containsKey("package")) {
                Matcher m = Pattern.compile("ActivityRecord\\{[0-9a-f]+ u\\d+ ([\\w.]+)/([\\w.$]+)").matcher(s);
                if (m.find()) {
                    out.put("package", m.group(1));
                    out.put("activity", m.group(2));
                }
            }
        }
        String w = out.get("window");
        if (w != null && !w.contains("/")) {
            Matcher m = Pattern.compile("(?:Application Not Responding|Application Error): (\\S+)").matcher(w);
            out.put("system_window", m.find() ? "'App isn't responding' dialog for " + m.group(1) : w);
        }
        return out;
    }

    public static String wakefulness(String t) { return find(t, "mWakefulness=(\\w+)"); }

    public static boolean keyguardShowing(String t) {
        return Pattern.compile("(?:mKeyguardShowing|KeyguardShowing|\\bshowing|mIsShowing)=true").matcher(t).find();
    }

    public static boolean deviceLocked(String t) {
        for (String line : t.split("\n")) {
            if (line.contains("deviceLocked=") && (line.contains("(current)") || !t.contains("(current)"))) {
                return line.contains("deviceLocked=1") || line.contains("deviceLocked=true");
            }
        }
        return false;
    }

    public static Map<String, String> battery(String t) {
        Map<String, String> o = new LinkedHashMap<>();
        String level = find(t, "\\blevel: (\\d+)");
        if (level != null) o.put("level", level);
        String st = find(t, "\\bstatus: (\\d+)");
        if (st != null) {
            String[] names = {"?", "unknown", "charging", "discharging", "not charging", "full"};
            int i = Integer.parseInt(st);
            o.put("status", i < names.length ? names[i] : st);
        }
        for (String k : new String[]{"AC", "USB", "Wireless", "Dock"}) {
            if (t.contains(k + " powered: true")) { o.put("plugged", k.toLowerCase(Locale.ROOT)); break; }
        }
        String temp = find(t, "\\btemperature: (\\d+)");
        if (temp != null) o.put("temperature_c", String.valueOf(Integer.parseInt(temp) / 10.0));
        return o;
    }

    public static boolean imeShown(String t) {
        return Pattern.compile("(?:mInputShown|mIsInputViewShown|mWindowVisible)=true").matcher(t).find();
    }

    public static int[] wmSize(String t) {
        for (String re : new String[]{"Override size: (\\d+)x(\\d+)", "Physical size: (\\d+)x(\\d+)"}) {
            Matcher m = Pattern.compile(re).matcher(t);
            if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        }
        return null;
    }

    public static int surfaceOrientation(String t) {
        String v = find(t, "SurfaceOrientation: (\\d)");
        return v == null ? 0 : Integer.parseInt(v);
    }

    /** `dumpsys audio` -> {media: [current, max], ring: [...], ...} */
    public static Map<String, int[]> volumes(String t) {
        Map<String, int[]> out = new LinkedHashMap<>();
        String[][] streams = {{"STREAM_VOICE_CALL", "call"}, {"STREAM_RING", "ring"}, {"STREAM_MUSIC", "media"},
                {"STREAM_ALARM", "alarm"}, {"STREAM_NOTIFICATION", "notification"}};
        for (String[] s : streams) {
            Matcher m = Pattern.compile("^- " + s[0] + ":\\n((?:[ \\t]+.*\\n?)+)", Pattern.MULTILINE).matcher(t);
            if (!m.find()) continue;
            String block = m.group(1);
            String max = find(block, "Max: (\\d+)");
            String cur = find(block, "streamVolume:(\\d+)");
            if (cur == null) cur = find(block, "Current: .*?\\(default\\): (\\d+)");
            out.put(s[1], new int[]{cur == null ? -1 : Integer.parseInt(cur), max == null ? -1 : Integer.parseInt(max)});
        }
        return out;
    }

    public static String ringer(String t) {
        String v = find(t, "mode \\(external\\) = (\\w+)");
        return v == null ? null : v.toLowerCase(Locale.ROOT);
    }

    public static final String[] ZEN = {"off", "priority only", "total silence", "alarms only"};

    /** Media sessions from `dumpsys media_session`: [{package, active, state, description}] */
    public static List<Map<String, String>> mediaSessions(String t) {
        String[] states = {"none", "stopped", "paused", "playing", "fast-forwarding", "rewinding", "buffering", "error",
                "connecting", "skipping to previous", "skipping to next", "skipping to queue item"};
        List<Map<String, String>> out = new ArrayList<>();
        Map<String, String> cur = null;
        for (String line : t.split("\n")) {
            String s = line.trim();
            if (s.startsWith("package=")) {
                cur = new LinkedHashMap<>();
                cur.put("package", s.substring(8).trim());
                out.add(cur);
            } else if (cur == null) {
                continue;
            } else if (s.startsWith("active=")) {
                cur.put("active", s.endsWith("true") ? "true" : "false");
            } else if (s.startsWith("state=PlaybackState")) {
                String st = find(s, "\\{state=(\\d+)");
                if (st != null) {
                    int i = Integer.parseInt(st);
                    cur.put("state", i < states.length ? states[i] : st);
                }
            } else if (s.startsWith("metadata:")) {
                String d = find(s, "description=(.*)$");
                if (d != null && !d.trim().isEmpty() && !d.trim().equals("null")) cur.put("description", d.trim());
            }
        }
        return out;
    }

    public static Map<String, String> wifi(String t) {
        Map<String, String> o = new LinkedHashMap<>();
        if (t.contains("Wifi is enabled")) o.put("enabled", "true");
        else if (t.contains("Wifi is disabled")) o.put("enabled", "false");
        String ssid = find(t, "Wifi is connected to \"([^\"]*)\"");
        if (ssid != null) o.put("ssid", ssid);
        return o;
    }

    public static String resolveActivity(String t) {
        String[] lines = t.trim().split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (l.matches("[\\w.]+/[\\w.$]+")) return l;
        }
        return null;
    }

    // ------------------------------------------------------------------ notifications

    /** `dumpsys notification --noredact` -> notification records (see notifications.py for the format notes). */
    public static List<Map<String, Object>> notifications(String text) {
        List<Map<String, Object>> recs = new ArrayList<>();
        String[] lines = text.split("\n");
        int start = 0;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().equals("Notification List:")) { start = i + 1; break; }
        }
        String header = null;
        int recIndent = -1;
        List<String> body = new ArrayList<>();
        for (int i = start; i < lines.length; i++) {
            String line = lines[i];
            String st = line.replaceAll("^\\s+", "");
            int ind = line.length() - st.length();
            if (st.startsWith("NotificationRecord(")) {
                if (header != null) recs.add(record(header, body));
                header = line;
                body = new ArrayList<>();
                recIndent = ind;
                continue;
            }
            if (header == null) continue;
            if (!st.isEmpty() && ind < recIndent && st.matches("[A-Za-z_][\\w.$:-]*=.*")) {
                recs.add(record(header, body));
                header = null;
                break;
            }
            body.add(line);
        }
        if (header != null) recs.add(record(header, body));
        return recs;
    }

    /** Notifications from Thumbwire's listener (GET /notifications), in the same shape as {@link #notifications}. */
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

    private static Map<String, Object> record(String header, List<String> body) {
        Map<String, Object> r = new HashMap<>();
        r.put("pkg", find(header, "pkg=(\\S+)"));
        r.put("key", find(header, "key=(.*?): Notification\\("));
        r.put("category", find(header, " category=(\\S+)"));
        String flags = find(header, " flags=(0x[0-9a-fA-F]+)");
        Map<String, Object> extras = new HashMap<>();
        List<String> actions = new ArrayList<>();
        boolean seenExtras = false, seenActions = false;
        for (int i = 0; i < body.size(); i++) {
            String line = body.get(i);
            String s = line.trim();
            if (s.startsWith("publicNotification=")) break;
            if (s.startsWith("when=") && !r.containsKey("when")) {
                String w = find(s, "when=(-?\\d+)");
                if (w != null) r.put("when", Long.parseLong(w));
            } else if (s.startsWith("mCreationTimeMs=")) {
                r.put("created", parseLong(s.substring(16)));
            } else if (s.startsWith("mUpdateTimeMs=")) {
                r.put("updated", parseLong(s.substring(14)));
            } else if (s.startsWith("flags=") && flags == null) {
                flags = find(s, "flags=(0x[0-9a-fA-F]+)");
            } else if (s.equals("actions={") && !seenActions) {
                seenActions = true;
                int ind = indent(line);
                for (i++; i < body.size(); i++) {
                    String l2 = body.get(i);
                    if (l2.trim().equals("}") && indent(l2) <= ind + 2) break;
                    String t = find(l2, "^\\s*\\[\\d+\\] \"(.*)\" -> ");
                    if (t != null) actions.add(t);
                }
            } else if (s.equals("extras={") && !seenExtras) {
                seenExtras = true;
                int ind = indent(line);
                int entryIndent = -1;
                String curKey = null;
                StringBuilder curRaw = new StringBuilder();
                List<String> items = new ArrayList<>();
                for (i++; i < body.size(); i++) {
                    String l2 = body.get(i);
                    int ind2 = indent(l2);
                    if (l2.trim().equals("}") && ind2 == ind) break;
                    Matcher em = Pattern.compile("^(\\s+)([A-Za-z_][\\w.$:-]*)=(.*)$").matcher(l2);
                    Matcher im = Pattern.compile("^(\\s+)\\[(\\d+)\\] ?(.*)$").matcher(l2);
                    if (em.matches() && (entryIndent < 0 || em.group(1).length() == entryIndent) && ind2 > ind) {
                        if (curKey != null) extras.put(curKey, typed(curRaw.toString(), items));
                        entryIndent = em.group(1).length();
                        curKey = em.group(2);
                        curRaw = new StringBuilder(em.group(3));
                        items = new ArrayList<>();
                    } else if (im.matches() && entryIndent >= 0 && im.group(1).length() > entryIndent) {
                        items.add(im.group(3));
                    } else if (curKey != null) {
                        if (!items.isEmpty()) items.set(items.size() - 1, items.get(items.size() - 1) + "\n" + l2);
                        else curRaw.append('\n').append(l2);
                    }
                }
                if (curKey != null) extras.put(curKey, typed(curRaw.toString(), items));
            }
        }
        long f = flags == null ? 0 : Long.parseLong(flags.substring(2), 16);
        r.put("ongoing", (f & (0x2 | 0x40)) != 0);
        r.put("group_summary", (f & 0x200) != 0);
        r.put("title", str(extras.get("android.title")));
        r.put("text", str(extras.get("android.text")));
        r.put("big_text", str(extras.get("android.bigText")));
        r.put("sub_text", str(extras.get("android.subText")));
        r.put("conversation", str(extras.get("android.conversationTitle")));
        Object lines = extras.get("android.textLines");
        r.put("lines", lines instanceof List ? lines : new ArrayList<String>());
        List<String[]> msgs = new ArrayList<>();
        Object raw = extras.get("android.messages");
        if (raw instanceof List) {
            for (Object o : (List<?>) raw) {
                String it = String.valueOf(o).trim();
                Matcher m = Pattern.compile("^Bundle\\[\\{(.*)\\}\\]$", Pattern.DOTALL).matcher(it);
                if (!m.matches()) continue;
                String b = m.group(1);
                String sender = field(b, "sender"), txt = field(b, "text");
                if (txt != null) msgs.add(new String[]{sender, txt});
            }
        }
        r.put("messages", msgs);
        r.put("actions", actions);
        return r;
    }

    private static String field(String bundle, String key) {
        String keys = "extras|sender_person|sender|text|time|type|uri";
        Matcher m = Pattern.compile("(?:^|, )" + key + "=(.*?)(?=, (?:" + keys + ")=|$)", Pattern.DOTALL).matcher(bundle);
        return m.find() ? m.group(1) : null;
    }

    private static Object typed(String raw, List<String> items) {
        raw = raw.replaceAll("\\n$", "");
        if (raw.equals("null")) return null;
        Matcher m = Pattern.compile("^([\\w.$<>]+(?:\\[\\])?) \\((.*)\\)$", Pattern.DOTALL).matcher(raw);
        if (!m.matches()) return raw;
        if (m.group(1).endsWith("[]")) return new ArrayList<>(items);
        return m.group(2);
    }

    private static String str(Object o) {
        return o instanceof String && !((String) o).isEmpty() ? (String) o : null;
    }

    private static int indent(String l) {
        int i = 0;
        while (i < l.length() && l.charAt(i) == ' ') i++;
        return i;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.replaceAll("\\D", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
