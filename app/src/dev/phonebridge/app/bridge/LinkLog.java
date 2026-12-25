package dev.phonebridge.app.bridge;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * When the phone's connection to the relay came up and went down, and why, for "Copy logs". The
 * app log only reaches back a few minutes on a busy phone, so an outage was gone from it by the
 * time anyone looked. Kept in a small file on the phone, so it also survives Android stopping the
 * app. No contents, no tools, no addresses of the phone.
 */
public final class LinkLog {
    static final int MAX = 80;
    /** "…from /10.1.2.3 (port 40000)": the phone's own address, which nobody needs here. */
    private static final Pattern OWN_ADDRESS = Pattern.compile(" from /\\S+ \\(port \\d+\\)");

    private static final class Entry {
        long first, last;
        int times = 1;
        String what;
    }

    private final File file;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private long upSince;

    /** file: where to keep it between runs, or null to keep it in memory only. */
    public LinkLog(File file) {
        this.file = file;
        if (file == null || !file.exists()) return;
        try {
            for (String l : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String[] p = l.split("\t", 4);
                if (p.length < 4) continue;
                Entry e = new Entry();
                e.first = Long.parseLong(p[0]);
                e.last = Long.parseLong(p[1]);
                e.times = Integer.parseInt(p[2]);
                e.what = p[3];
                entries.addLast(e);
            }
        } catch (Exception ignored) {
            // a damaged file: start again from what could be read
        }
    }

    /** Something that happened; the same thing again and again becomes one line with a count. */
    public synchronized void add(String what) { add(what, System.currentTimeMillis()); }

    synchronized void add(String what, long now) {
        String w = OWN_ADDRESS.matcher(what == null ? "" : what).replaceAll("").replaceAll("\\s+", " ").trim();
        if (w.length() > 200) w = w.substring(0, 200) + "…";
        Entry l = entries.peekLast();
        if (l != null && l.what.equals(w)) {
            l.times++;
            l.last = now;
        } else {
            Entry e = new Entry();
            e.first = e.last = now;
            e.what = w;
            entries.addLast(e);
            while (entries.size() > MAX) entries.removeFirst();
        }
        save();
    }

    /** The relay accepted the phone, or the connection ended or couldn't be made (why). */
    public synchronized void state(boolean connected, String why) { state(connected, why, System.currentTimeMillis()); }

    synchronized void state(boolean connected, String why, long now) {
        if (connected) {
            upSince = now;
            add("connected", now);
        } else if (upSince > 0) {
            add("disconnected after " + length(now - upSince) + ": " + why, now);
            upSince = 0;
        } else {
            add("couldn't connect: " + why, now);
        }
    }

    /** Turned off on the phone, or restarted for a new link. */
    public synchronized void stopped() {
        upSince = 0;
        add("stopped on the phone (Thumbwire turned off, or its link changed)");
    }

    static String length(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s < 60 ? s + "s" : s < 3600 ? s / 60 + "m " + s % 60 + "s" : s / 3600 + "h " + s % 3600 / 60 + "m";
    }

    private void save() {
        if (file == null) return;
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) sb.append(e.first).append('\t').append(e.last).append('\t').append(e.times).append('\t').append(e.what).append('\n');
        try {
            Files.write(file.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // no room: it's still in memory
        }
    }

    /** One line each, newest last. */
    public synchronized String text() {
        if (entries.isEmpty()) return "(none yet)\n";
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US), t = new SimpleDateFormat("HH:mm:ss", Locale.US);
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            sb.append(f.format(new Date(e.first))).append("  ").append(e.what);
            if (e.times > 1) sb.append("  (").append(e.times).append(" times, last ").append(t.format(new Date(e.last))).append(')');
            sb.append('\n');
        }
        return sb.toString();
    }
}
