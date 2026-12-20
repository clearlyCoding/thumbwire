package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Masked values, kept only in this phone's memory: placeholder ("code·a1") to the real value. The
 * same value keeps its placeholder while it is here, so repeated screen reads look the same.
 * Entries expire after 10 minutes. Plain Java (no Android), so the corpus test runs on a computer.
 */
public final class MaskVault {
    public static final long TTL_MS = 10 * 60 * 1000L;

    public static final class Entry {
        public final String id, kind, value, source;
        public final long created;

        Entry(String id, String kind, String value, String source, long created) {
            this.id = id;
            this.kind = kind;
            this.value = value;
            this.source = source;
            this.created = created;
        }
    }

    private final Map<String, Entry> byId = new LinkedHashMap<>();
    private final Map<String, Entry> byValue = new LinkedHashMap<>();
    private int counter;
    private long now = -1; // fixed clock for tests; -1 = real time

    long now() { return now >= 0 ? now : System.currentTimeMillis(); }

    void setClock(long t) { now = t; }

    private void expire() {
        long t = now();
        for (Iterator<Entry> it = byId.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            if (t - e.created > TTL_MS) {
                it.remove();
                byValue.remove(e.value);
            }
        }
    }

    /** The placeholder id for this value ("code·a1"), creating one if needed. created[0] says whether it is new. */
    public synchronized String idFor(String kind, String value, String source, boolean[] created) {
        expire();
        Entry e = byValue.get(value);
        if (e != null) {
            if (created != null) created[0] = false;
            return e.id;
        }
        int n = counter++;
        String id = kind + "·" + (char) ('a' + (n / 9) % 26) + (1 + n % 9);
        e = new Entry(id, kind, value, source == null ? "" : source, now());
        byId.put(id, e);
        byValue.put(value, e);
        if (created != null) created[0] = true;
        return id;
    }

    /** The entry for a placeholder, with or without brackets ("[code·a1]", "code·a1", "code.a1"). */
    public synchronized Entry get(String placeholder) {
        expire();
        if (placeholder == null) return null;
        String p = placeholder.trim();
        if (p.startsWith("[") && p.endsWith("]")) p = p.substring(1, p.length() - 1);
        Entry e = byId.get(p);
        if (e == null) e = byId.get(p.replace('.', '·'));
        return e;
    }

    /** Current values, longest first (masked wherever they appear, even without context). */
    public synchronized List<Entry> entries() {
        expire();
        List<Entry> l = new ArrayList<>(byId.values());
        l.sort((a, b) -> Integer.compare(b.value.length(), a.value.length()));
        return l;
    }

    public synchronized void clear() {
        byId.clear();
        byValue.clear();
    }
}
