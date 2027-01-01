package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * What the assistant has just done on the phone, so that it can pick a job back up. After a
 * dropped connection, or in a long voice chat, an assistant loses its place: it starts over,
 * repeats steps or asks the user what to do. phone_status lists the last steps, the first answer
 * after a drop carries them, and the same step sent again and again without effect is called out.
 *
 * Kept in memory only, for ten minutes: the first line of each (masked) result, never what was typed.
 * Each assistant is told its own steps only.
 */
final class Steps {
    static final int KEEP_MS = 10 * 60 * 1000, MAX = 6, MAX_LINE = 160;
    /** From this many times on, the same step without effect is called out. */
    static final int STUCK = 3;

    private static final class Step {
        final long nano = System.nanoTime(), at = System.currentTimeMillis();
        final Assistant who;
        final String line;

        Step(Assistant who, String line) {
            this.who = who;
            this.line = line;
        }
    }

    private final ArrayDeque<Step> done = new ArrayDeque<>();
    /** Steps that changed nothing since the last one that did. */
    private final List<String> nothing = new ArrayList<>();
    private long downAt, upAt;
    private final java.util.EnumSet<Assistant> toldBack = java.util.EnumSet.noneOf(Assistant.class);

    /** How the first line starts when the phone didn't do it, or nothing came of it. */
    static boolean cameToNothing(String line) {
        return line.contains("NOTHING CHANGED") || line.contains("NOT DONE: ") || line.contains("NOT OPENED") || line.contains("NOT CLOSED");
    }

    /** After each call: remembers it, and returns what to add to its answer when it keeps coming to nothing, or null. */
    synchronized String did(String tool, JSONObject args, JSONObject result) {
        if (result == null || !Journal.acts(tool, args)) return null;
        String line = Journal.firstLines(result);
        if (result.optBoolean("isError") || cameToNothing(line)) {
            // Elements get new numbers on every read of the screen: the same button must count as the same.
            String same = tool + " " + line.replaceAll("\\[\\d+\\] ", "");
            nothing.add(same);
            while (nothing.size() > 20) nothing.remove(0);
            int times = 0;
            for (String n : nothing) if (n.equals(same)) times++;
            return times < STUCK ? null : "(This is try " + times + " of the same " + tool + " and it still comes to nothing. Don't send it again. Look with screen "
                    + "mode=screenshot and take another way: another button, scroll, press_key back, open_app or open_intent. "
                    + "Only if no other way is left, tell the user what is stuck.)";
        }
        nothing.clear();
        if (tool.equals("type_text")) line = "Typed text" + (args.isNull("field") ? "" : " into \"" + args.optString("field") + "\"") + (args.optBoolean("submit") ? " and pressed Enter" : "") + ".";
        else if (tool.equals("clipboard")) line = "Copied text to the clipboard.";
        if (line.length() > MAX_LINE) line = line.substring(0, MAX_LINE) + "…";
        if (line.isEmpty()) line = tool;
        done.addLast(new Step(Assistant.now(), line));
        while (done.size() > 40) done.removeFirst();
        return null;
    }

    private List<Step> recent() {
        while (!done.isEmpty() && RelayClient.ms(System.nanoTime() - done.peekFirst().nano) > KEEP_MS) done.removeFirst();
        List<Step> mine = new ArrayList<>();
        for (Step s : done) if (s.who == Assistant.now()) mine.add(s);
        return mine.size() <= MAX ? mine : mine.subList(mine.size() - MAX, mine.size());
    }

    private static String list(List<Step> steps) {
        StringBuilder s = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.US);
        for (Step x : steps) s.append("\n- ").append(f.format(new Date(x.at))).append(' ').append(x.line);
        return s.toString();
    }

    /** For phone_status: the last steps, or null when there are none. */
    synchronized String recap() {
        List<Step> r = recent();
        return r.isEmpty() ? null : "Already done in the last 10 minutes, oldest first (carry on after these, don't do them again):" + list(r);
    }

    /** The relay connection went down or came back. */
    synchronized void link(boolean up) {
        long now = System.nanoTime();
        if (!up && downAt == 0) downAt = now;
        else if (up && downAt != 0) {
            gone = RelayClient.ms(now - downAt);
            downAt = 0;
            upAt = now;
            toldBack.clear();
        }
    }

    private long gone;

    /** For the first answer to each assistant after a drop in the middle of its work: that it is back, and what was done. Otherwise null. */
    synchronized String back() {
        if (upAt == 0 || RelayClient.ms(System.nanoTime() - upAt) > KEEP_MS || !toldBack.add(Assistant.now())) return null;
        List<Step> r = new ArrayList<>();
        for (Step s : recent()) if (s.nano < upAt) r.add(s);
        if (r.isEmpty()) return null;
        return "(The phone's connection dropped for about " + Math.max(1, (gone + 500) / 1000) + " s and is back. Carry on with the job by yourself, "
                + "there is no need to ask the user. Already done before the drop:" + list(r) + ")";
    }
}
