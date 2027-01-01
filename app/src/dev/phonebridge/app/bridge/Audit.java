package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Log of every tool call. Only what can't hold anything private is kept as it is (see {@link #kept}); the rest as a length. */
public final class Audit {
    private final File file;

    public Audit(File dir) { this.file = new File(dir, "audit.jsonl"); }

    public synchronized void log(String tool, JSONObject args, String status, long ms) {
        try {
            JSONObject red = new JSONObject();
            Iterator<String> it = args.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = args.opt(k);
                if (k.equals("pin")) red.put(k, "***");
                else if (kept(k, v)) red.put(k, v);
                else if (!NAMES.contains(k)) red.put(k, "<" + String.valueOf(v).length() + " chars>"); // no name at all reads better than a length
            }
            String line = new JSONObject().put("t", System.currentTimeMillis()).put("tool", tool).put("status", status)
                    .put("ms", ms).put("args", red).toString() + "\n";
            if (file.length() > 2_000_000) file.renameTo(new File(file.getPath() + ".1"));
            try (FileOutputStream o = new FileOutputStream(file, true)) {
                o.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static final Set<String> WORDS = new HashSet<>(Arrays.asList("action", "mode", "direction", "amount", "coords", "key", "kind", "setting"));
    private static final Set<String> NAMES = new HashSet<>(Arrays.asList("app", "package"));

    /** Safe to keep as it is: yes or no, a small number, one of Thumbwire's own words, or the name of the app that was opened. */
    static boolean kept(String key, Object v) {
        if (v instanceof Boolean) return true;
        if (v instanceof Number) return Math.abs(((Number) v).doubleValue()) < 100_000;
        if (!(v instanceof String)) return false;
        String s = (String) v;
        if (WORDS.contains(key)) return s.matches("[A-Za-z_]{1,24}");
        return NAMES.contains(key) && (s.matches("[A-Za-z]\\w*(\\.[A-Za-z]\\w*)+") && s.length() <= 100
                || s.matches("[\\p{L}\\p{N}&+'.!-]+( [\\p{L}\\p{N}&+'.!-]+){0,3}") && s.length() <= 40 && !s.matches(".*\\p{N}[\\p{N} -]{2,}.*"));
    }

    /** Changes whenever an action is logged; cheap enough to check every couple of seconds. */
    public String stamp() {
        return file.length() + ":" + file.lastModified();
    }

    public synchronized List<String> tail(int n) {
        try {
            List<String> all = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            List<String> out = new ArrayList<>(all.subList(Math.max(0, all.size() - n), all.size()));
            Collections.reverse(out);
            return out;
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }
}
