package dev.phonebridge.app.bridge;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Per-app privacy: NORMAL (masking only), LABELS (labels only: no values, text or screenshots) or
 * BLOCKED (Claude sees nothing of the app). Banking, payment, password-manager, authenticator and
 * health apps default to LABELS (assets/sensitive_apps.json); the user changes any app in Options.
 */
public final class AppPolicy {
    public enum Level { NORMAL, LABELS, BLOCKED }

    private final SharedPreferences prefs;
    private final Set<String> sensitive = new HashSet<>();
    private final Set<String> keywords = new HashSet<>();

    public AppPolicy(Context ctx) {
        prefs = ctx.getSharedPreferences("privacy", Context.MODE_PRIVATE);
        try (InputStream in = ctx.getAssets().open("sensitive_apps.json")) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            JSONObject j = new JSONObject(o.toString("UTF-8"));
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONArray a = j.optJSONArray(k);
                if (a == null) continue;
                for (int i = 0; i < a.length(); i++) (k.equals("keywords") ? keywords : sensitive).add(a.getString(i));
            }
        } catch (Exception ignored) {
        }
    }

    /** Built-in default for an app: LABELS for known sensitive apps, NORMAL otherwise. */
    public Level defaultFor(String pkg) {
        if (pkg == null || pkg.isEmpty()) return Level.NORMAL;
        if (sensitive.contains(pkg)) return Level.LABELS;
        for (String part : pkg.toLowerCase(java.util.Locale.ROOT).split("[._]"))
            for (String k : keywords) if (part.equals(k) || part.endsWith(k)) return Level.LABELS;
        return Level.NORMAL;
    }

    public Level level(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.startsWith("dev.phonebridge")) return Level.NORMAL;
        String v = prefs.getString("app:" + pkg, null);
        if (v != null) {
            try {
                return Level.valueOf(v);
            } catch (Exception ignored) {
            }
        }
        return defaultFor(pkg);
    }

    public void set(String pkg, Level l) {
        if (l == defaultFor(pkg)) prefs.edit().remove("app:" + pkg).apply();
        else prefs.edit().putString("app:" + pkg, l.name()).apply();
    }

    /** Apps the user set by hand. */
    public Map<String, Level> overrides() {
        Map<String, Level> m = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (!e.getKey().startsWith("app:")) continue;
            try {
                m.put(e.getKey().substring(4), Level.valueOf(String.valueOf(e.getValue())));
            } catch (Exception ignored) {
            }
        }
        return m;
    }

    public Redactor.Options options() {
        Redactor.Options o = new Redactor.Options();
        o.codes = prefs.getBoolean("mask_codes", true);
        o.cards = prefs.getBoolean("mask_cards", true);
        o.banks = prefs.getBoolean("mask_banks", true);
        o.ids = prefs.getBoolean("mask_ids", true);
        o.emails = prefs.getBoolean("mask_emails", false);
        o.phones = prefs.getBoolean("mask_phones", false);
        return o;
    }

    public void setOption(String key, boolean on) {
        prefs.edit().putBoolean(key, on).apply();
    }

    public boolean option(String key, boolean def) {
        return prefs.getBoolean(key, def);
    }

    public static String describe(Level l) {
        return l == Level.LABELS ? "labels only" : l == Level.BLOCKED ? "blocked" : "normal";
    }
}
