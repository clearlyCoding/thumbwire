package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;

/**
 * What became of actions whose answer never reached Claude, because the phone's connection dropped.
 * The relay can only say "it may or may not have been done", so Claude had to guess, and a repeat
 * could tap Send twice. The phone knows: the next answer says what happened, and the next action is
 * held once, with that report, instead of being done on top of it.
 *
 * Kept in memory only: a fingerprint of the arguments and the first line of the (masked) result.
 */
public final class Journal implements RelayClient.Calls {
    /** After this long a lost answer no longer holds anything up. */
    static final int KEEP_MS = 10 * 60 * 1000;
    /** No tool runs this long (the relay gives up after 150 seconds): one that hangs holds nothing up after it. */
    static final int HUNG_MS = 3 * 60 * 1000;
    /** Calls sent together with the one that brought the report were decided without it. */
    static final int TOGETHER_MS = 700;
    static final int MAX = 40, MAX_LINE = 400;

    static final class Entry {
        final String call, tool, print;
        final long began = System.nanoTime();
        boolean done, failed, lost;
        String line = "";
        /** When Claude first had an answer that carries the report (0: not yet). */
        long knownAt;
        /** Calls whose answers carry the report and aren't confirmed yet, with the chat (see key) that repeats this action, or null. */
        final java.util.HashMap<String, String> telling = new java.util.HashMap<>();
        /** Chats that sent this same action again and were told what became of it: for them, once more means once more. */
        final java.util.HashSet<String> toldAgain = new java.util.HashSet<>();

        Entry(String call, String tool, String print) {
            this.call = call;
            this.tool = tool;
            this.print = print;
        }
    }

    private final ArrayList<Entry> entries = new ArrayList<>();
    /** Calls the connection dropped under before begin() got to them. */
    private final java.util.LinkedHashSet<String> early = new java.util.LinkedHashSet<>();

    // ------------------------------------------------------------------ which calls change something

    /** Whether a call does something on the phone. Unknown tools count as doing something. */
    static boolean acts(String tool, JSONObject a) {
        String action = a.optString("action", "");
        switch (tool) {
            case "phone_status": case "screen": case "list_apps": case "phone_data": case "wait": case "reveal_masked":
                return false;
            case "notifications": return !(action.isEmpty() || action.equals("list") || action.equals("new") || action.equals("history"));
            case "files": return !(action.equals("list") || action.equals("recent") || action.equals("find") || action.equals("read") || action.equals("info"));
            case "clipboard": return !action.equals("get");
            case "media": return !(action.isEmpty() || action.equals("status"));
            case "device_setting": return !a.isNull("value");
            default: return true;
        }
    }

    /** Never held up: answering, ending or an emergency call can't wait, and a second one does no harm. */
    static boolean urgent(String tool) { return tool.equals("call"); }

    /** The same action again: same tool, same arguments, whatever Claude says it's doing. */
    static String print(String tool, JSONObject a) {
        TreeMap<String, String> m = new TreeMap<>();
        for (Iterator<String> it = a.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!k.equals("doing") && !k.equals("observe") && !a.isNull(k)) m.put(k, String.valueOf(a.opt(k)));
        }
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest((tool + "\n" + m).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ keeping track

    synchronized Entry begin(String call, String tool, JSONObject args) {
        Entry e = new Entry(call, tool, print(tool, args));
        e.lost = early.contains(call);
        entries.add(e);
        while (entries.size() > MAX) entries.remove(0);
        return e;
    }

    synchronized void end(Entry e, JSONObject result) {
        e.done = true;
        e.failed = result == null || result.optBoolean("isError");
        e.line = firstLines(result);
        notifyAll();
    }

    /** The first line of each text in a result: what was done, without the screen that follows. */
    static String firstLines(JSONObject r) {
        StringBuilder sb = new StringBuilder();
        JSONArray c = r == null ? null : r.optJSONArray("content");
        for (int i = 0; c != null && i < c.length(); i++) {
            JSONObject p = c.optJSONObject(i);
            if (p == null || !"text".equals(p.optString("type"))) continue;
            String l = p.optString("text").trim().split("\n", 2)[0].trim();
            if (!l.isEmpty()) sb.append(sb.length() > 0 ? " " : "").append(l);
        }
        return sb.length() > MAX_LINE ? sb.substring(0, MAX_LINE) + "…" : sb.toString();
    }

    @Override
    public synchronized void answered(String call) {
        long now = System.nanoTime();
        for (Iterator<Entry> it = entries.iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (e.call.equals(call)) it.remove();
            else if (e.telling.containsKey(call)) {
                String chat = e.telling.remove(call);
                if (chat != null) e.toldAgain.add(chat);
                if (e.knownAt == 0) e.knownAt = now;
            }
        }
    }

    @Override
    public synchronized void lost(String call) {
        early.add(call);
        if (early.size() > MAX) early.remove(early.iterator().next());
        for (Entry e : entries) {
            if (e.call.equals(call)) e.lost = true;
            else e.telling.remove(call); // the report itself got lost
        }
        notifyAll();
    }

    private void tidy() {
        long now = System.nanoTime();
        entries.removeIf(e -> RelayClient.ms(now - e.began) > (e.done ? KEEP_MS : HUNG_MS));
    }

    /** Whether an entry matters to a call: print is what an acting call would do, or null for a look. */
    private static boolean concerns(Entry e, String print, String chat) {
        if (!e.lost) return false;
        if (e.knownAt == 0) return true;
        if (print == null) return false;
        // The report may have gone to another chat, or to a look, while the one that lost the answer
        // still means to try again. So the same action is held until whoever repeats it was told.
        return RelayClient.ms(System.nanoTime() - e.knownAt) <= TOGETHER_MS || e.print.equals(print) && !e.toldAgain.contains(key(chat));
    }

    private static String key(String chat) { return chat == null ? "" : chat; }

    /**
     * The actions Claude has no answer about. Waits up to waitMs for one that is still running, so
     * that the report can say how it ended. print and chat: see concerns.
     */
    synchronized List<Entry> open(long waitMs, String print, String chat) {
        long end = System.nanoTime() + waitMs * 1000000L;
        while (true) {
            tidy();
            List<Entry> out = new ArrayList<>();
            boolean running = false;
            for (Entry e : entries) {
                if (!concerns(e, print, chat)) continue;
                out.add(e);
                running |= !e.done;
            }
            long left = (end - System.nanoTime()) / 1000000L;
            if (!running || left <= 0) return out;
            try {
                wait(left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return out;
            }
        }
    }

    /** The answer to this call carries the report on these. One still running gets another report later. */
    synchronized void told(List<Entry> about, String call, String print, String chat) {
        for (Entry e : about) if (e.done) e.telling.put(call, e.print.equals(print) ? key(chat) : null);
    }

    // ------------------------------------------------------------------ words

    /** details false (the phone is locked now): only which tool, and whether it worked. */
    static String report(List<Entry> es, boolean details) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : es) {
            sb.append(sb.length() > 0 ? "\n" : "").append("- ").append(e.tool).append(": ");
            if (!e.done) sb.append("still being done, look again in a moment.");
            else {
                sb.append(e.failed ? "it failed" : "it was done");
                sb.append(details && !e.line.isEmpty() ? ". " + e.line : ".");
            }
        }
        return sb.toString();
    }

    static String heldNote(List<Entry> es, String tool, String print, boolean details) {
        boolean same = false, sameRunning = false, sameFailed = false;
        for (Entry e : es) {
            if (!e.print.equals(print)) continue;
            same = true;
            sameRunning = !e.done;
            sameFailed = e.failed;
        }
        String why = sameRunning
                ? "NOT DONE AGAIN: this same " + tool + " is still being done from before the connection dropped."
                : same && !sameFailed
                ? "NOT DONE AGAIN: this same " + tool + " was already done; only its answer was lost when the phone's connection dropped."
                : "NOT DONE YET: the phone's connection dropped, and the answer to an earlier action was lost. Read what became of it first.";
        return why + "\n" + report(es, details) + "\n" + (same
                ? "If it really should happen once more, send it again and it will be done."
                : "If this " + tool + " still fits, send it again and it will be done.");
    }

    static String readNote(List<Entry> es, boolean details) {
        return "(The phone's connection dropped earlier, and an answer was lost. What became of it:\n" + report(es, details) + ")";
    }

    // ------------------------------------------------------------------ the check around each call

    interface Phone {
        JSONObject call(String tool, JSONObject args);

        /** The current screen as a result, or null where that isn't possible (locked, Lite). */
        JSONObject look();

        boolean locked();
    }

    /** How long a held call waits for the earlier one to finish. */
    int waitMs = 45000;

    /**
     * Runs one call that came over the relay, or holds it. from: RelayClient's name for the call.
     * chat: which of Claude's sessions sent it, or null when it didn't say.
     */
    JSONObject run(String from, String chat, String tool, JSONObject args, Phone phone) {
        boolean acts = acts(tool, args), hold = acts && !urgent(tool);
        String print = hold ? print(tool, args) : null;
        List<Entry> open = open(hold ? waitMs : 0, print, chat);
        if (hold && !open.isEmpty()) {
            JSONObject r = phone.look();
            boolean locked = phone.locked();
            if (r == null) r = new JSONObject();
            try {
                if (r.optJSONArray("content") == null) r.put("content", new JSONArray());
                r.remove("isError");
            } catch (JSONException ignored) {
            }
            Tools.prepend(r, heldNote(open, tool, print, !locked));
            told(open, from, print, chat);
            return r;
        }
        Entry e = acts ? begin(from, tool, args) : null;
        JSONObject r = null;
        try {
            r = phone.call(tool, args);
        } finally {
            if (e != null) end(e, r);
        }
        if (!open.isEmpty()) {
            Tools.prepend(r, readNote(open, !phone.locked()));
            told(open, from, null, chat);
        }
        return r;
    }
}
