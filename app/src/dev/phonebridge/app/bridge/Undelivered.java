package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Actions whose answer may not have reached Claude because the connection dropped. Claude then only
 * sees an error and can't tell whether the tap happened, so it may do it twice. The next answer
 * that goes out says what already ran.
 *
 * An answer counts as delivered once the relay has answered a ping sent after it. Kept in memory
 * only, for a few minutes; the text is the answer's own (already masked) first lines.
 */
final class Undelivered {
    static final long KEEP_MS = 5 * 60_000L;
    private static final int MAX = 8, TEXT = 240;

    /** Tools that do something. Reading again is harmless, so reads aren't reported. */
    static final Set<String> ACTIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("tap", "type_text", "swipe", "scroll",
            "press_key", "open_app", "open_intent", "fill_masked", "device_setting", "media", "call", "timer", "unlock")));
    private static final Set<String> NOTIFICATION_ACTIONS = new HashSet<>(Arrays.asList("open", "dismiss", "reply", "press", "snooze"));

    /** One answer on its way out. */
    static final class Sent {
        final WebSocket ws;
        final long at;
        /** The tool, or null for an answer that isn't an action's. */
        final String tool;
        final String text;
        /** Earlier lost actions this answer reports; lost again with it. */
        final List<Sent> carries;
        /** The ping that proves delivery when answered; 0 until it is sent. */
        volatile int ping;

        Sent(WebSocket ws, long at, String tool, String text, List<Sent> carries) {
            this.ws = ws;
            this.at = at;
            this.tool = tool;
            this.text = text;
            this.carries = carries;
        }
    }

    private final ArrayDeque<Sent> out = new ArrayDeque<>();
    private final ArrayDeque<Sent> lost = new ArrayDeque<>();

    /** The action tool a request calls, or null. */
    static String action(byte[] request) {
        try {
            JSONObject m = new JSONObject(new String(request, StandardCharsets.UTF_8));
            if (!"tools/call".equals(m.optString("method"))) return null;
            JSONObject p = m.optJSONObject("params");
            String name = p == null ? "" : p.optString("name");
            JSONObject a = p == null ? null : p.optJSONObject("arguments");
            if (name.equals("notifications")) return a != null && NOTIFICATION_ACTIONS.contains(a.optString("action")) ? name : null;
            return ACTIONS.contains(name) ? name : null;
        } catch (Exception e) {
            return null; // not one JSON-RPC message
        }
    }

    /** What the action's answer says it did, without the screen that follows. */
    static String said(byte[] answer) {
        try {
            JSONArray c = new JSONObject(new String(answer, StandardCharsets.UTF_8)).getJSONObject("result").getJSONArray("content");
            for (int i = 0; i < c.length(); i++) {
                JSONObject part = c.optJSONObject(i);
                if (part == null || !"text".equals(part.optString("type"))) continue;
                String t = part.optString("text");
                int cut = t.indexOf("Screen now:");
                t = (cut >= 0 ? t.substring(0, cut) : t).trim().replaceAll("\\s*\\n\\s*", " ");
                return t.length() > TEXT ? t.substring(0, TEXT) + "…" : t;
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    synchronized void sending(Sent s) {
        prune(s.at);
        out.addLast(s);
    }

    /** The connection is gone: whatever the relay hadn't confirmed may be lost. */
    synchronized void dropped(WebSocket ws, int lastPong) {
        for (Iterator<Sent> it = out.iterator(); it.hasNext(); ) {
            Sent s = it.next();
            if (s.ws != ws) continue;
            it.remove();
            if (s.ping == 0 || s.ping > lastPong) lose(s);
        }
    }

    /** An answer that finished after its connection was already gone. */
    synchronized void missed(Sent s) {
        if (out.remove(s)) lose(s);
    }

    private void lose(Sent s) {
        lost.addAll(s.carries);
        if (s.tool != null) lost.addLast(s);
        while (lost.size() > MAX) lost.removeFirst();
    }

    /** Takes the lost actions, to report them in the next answer. */
    synchronized List<Sent> take(long now) {
        prune(now);
        List<Sent> r = new ArrayList<>(lost);
        lost.clear();
        return r;
    }

    synchronized void giveBack(List<Sent> l) {
        for (int i = l.size() - 1; i >= 0; i--) lost.addFirst(l.get(i));
    }

    private void prune(long now) {
        lost.removeIf(s -> now - s.at > KEEP_MS);
        // Confirmed ones go; an unconfirmed one stays until its connection ends.
        out.removeIf(s -> s.ping != 0 && s.ws != null && s.ws.lastPong() >= s.ping);
    }

    /** locked: name the tools only, since what they said can hold words from the screen. */
    static String note(List<Sent> l, long now, boolean locked) {
        StringBuilder s = new StringBuilder("(The connection dropped and Claude may not have seen these answers. They already ran, so don't repeat them without checking the screen:");
        for (Sent x : l) {
            s.append("\n- ").append(x.tool).append(", ").append(Math.max(0, (now - x.at) / 1000)).append(" s ago");
            if (!locked && !x.text.isEmpty()) s.append(": ").append(x.text);
        }
        return s.append(")").toString();
    }

    /** The answer with the note in front, or null when the answer isn't a tool's. */
    static byte[] withNote(byte[] answer, String note) {
        try {
            JSONObject m = new JSONObject(new String(answer, StandardCharsets.UTF_8));
            JSONObject r = m.optJSONObject("result");
            JSONArray c = r == null ? null : r.optJSONArray("content");
            if (c == null) return null;
            JSONArray n = new JSONArray().put(new JSONObject().put("type", "text").put("text", note));
            for (int i = 0; i < c.length(); i++) n.put(c.get(i));
            r.put("content", n);
            return m.toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
