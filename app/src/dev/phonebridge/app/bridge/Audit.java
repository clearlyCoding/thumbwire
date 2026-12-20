package dev.phonebridge.app.bridge;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/** Log of every tool call (typed text, PINs and commands are logged as lengths only). */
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
                else if ((k.equals("text") || k.equals("command") || k.equals("extras") || k.equals("url")) && v != null)
                    red.put(k, "<" + String.valueOf(v).length() + " chars>");
                else red.put(k, v);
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
