package dev.phonebridge.app.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds an {@link Intent} from the open_intent arguments (action, data, mime_type, category,
 * package, component, extras, flags), which Thumbwire then starts itself.
 */
public final class Intents {
    private Intents() {}

    static final Map<String, Integer> FLAGS = new HashMap<>();
    static {
        Object[][] f = {
                {"--grant-read-uri-permission", 0x1}, {"--grant-write-uri-permission", 0x2},
                {"--grant-persistable-uri-permission", 0x40}, {"--grant-prefix-uri-permission", 0x80},
                {"--exclude-stopped-packages", 0x10}, {"--include-stopped-packages", 0x20},
                {"--activity-brought-to-front", 0x400000}, {"--activity-clear-top", 0x4000000},
                {"--activity-clear-when-task-reset", 0x80000}, {"--activity-exclude-from-recents", 0x800000},
                {"--activity-launched-from-history", 0x100000}, {"--activity-multiple-task", 0x8000000},
                {"--activity-no-animation", 0x10000}, {"--activity-no-history", 0x40000000},
                {"--activity-no-user-action", 0x40000}, {"--activity-previous-is-top", 0x1000000},
                {"--activity-reorder-to-front", 0x20000}, {"--activity-reset-task-if-needed", 0x200000},
                {"--activity-single-top", 0x20000000}, {"--activity-clear-task", 0x8000},
                {"--activity-task-on-home", 0x4000}, {"--activity-new-task", 0x10000000},
                {"--receiver-registered-only", 0x40000000}, {"--receiver-replace-pending", 0x20000000},
                {"--receiver-foreground", 0x10000000}, {"--receiver-no-abort", 0x8000000},
                {"--receiver-include-background", 0x1000000},
        };
        for (Object[] x : f) FLAGS.put((String) x[0], (Integer) x[1]);
    }

    static String opt(JSONObject b, String k) {
        return b.has(k) && !b.isNull(k) ? b.optString(k, null) : null;
    }

    public static Intent build(JSONObject b) throws JSONException {
        Intent i = new Intent();
        String action = opt(b, "action");
        if (action != null) i.setAction(action);
        String data = opt(b, "data"), type = opt(b, "mime_type");
        if (data != null && type != null) i.setDataAndType(Uri.parse(data), type);
        else if (data != null) i.setData(Uri.parse(data));
        else if (type != null) i.setType(type);
        String cat = opt(b, "category");
        if (cat != null) i.addCategory(cat);
        String comp = opt(b, "component");
        if (comp != null) {
            ComponentName cn = ComponentName.unflattenFromString(comp);
            if (cn == null) throw new IllegalArgumentException("component must look like package/.Activity, got " + comp);
            i.setComponent(cn);
        } else if (opt(b, "package") != null) {
            i.setPackage(opt(b, "package"));
        }
        JSONObject ex = b.optJSONObject("extras");
        if (ex != null) {
            JSONArray names = ex.names();
            for (int k = 0; names != null && k < names.length(); k++) {
                String key = names.getString(k);
                putExtra(i, key, ex.get(key));
            }
        }
        Object fl = b.opt("flags");
        if (fl instanceof Integer || fl instanceof Long) i.addFlags(((Number) fl).intValue());
        else if (fl instanceof JSONArray) i.addFlags(flags((JSONArray) fl));
        return i;
    }

    /**
     * Flags for starting an activity from Thumbwire: always a new task. A Settings page asked for
     * with an android.settings.* action, and no flags of the caller's own, also clears Settings'
     * existing task: otherwise Android can bring back the page that was open last (say Display)
     * instead of the one asked for (Wi-Fi). open_intent adds NEW_TASK itself, so that flag alone
     * doesn't count as the caller's.
     */
    public static Intent forActivity(Intent i, JSONObject spec) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String action = i.getAction();
        if (action != null && action.startsWith("android.settings.") && !callerFlags(spec))
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return i;
    }

    /** True when spec asks for any flag other than NEW_TASK (an unreadable flag counts as asked). */
    static boolean callerFlags(JSONObject spec) {
        if (spec == null || !spec.has("flags")) return false;
        Object fl = spec.opt("flags");
        int v;
        try {
            if (fl instanceof Number) v = ((Number) fl).intValue();
            else if (fl instanceof JSONArray) v = flags((JSONArray) fl);
            else return true;
        } catch (RuntimeException | JSONException e) {
            return true;
        }
        return (v & ~Intent.FLAG_ACTIVITY_NEW_TASK) != 0;
    }

    /** am-style flags: hex numbers ("0x10000000") or names ("--activity-clear-top"). */
    public static int flags(JSONArray a) throws JSONException {
        int out = 0;
        for (int k = 0; k < a.length(); k++) {
            String f = a.getString(k).trim();
            if (f.matches("(0x)?[0-9a-fA-F]+")) out |= (int) Long.parseLong(f.replaceFirst("^0x", ""), 16);
            else if (FLAGS.containsKey(f)) out |= FLAGS.get(f);
            else throw new IllegalArgumentException("unsupported intent flag " + f);
        }
        return out;
    }

    static void putExtra(Intent i, String key, Object v) throws JSONException {
        if (v instanceof JSONObject && ((JSONObject) v).has("type")) {
            JSONObject t = (JSONObject) v;
            String type = t.getString("type");
            Object val = t.opt("value");
            switch (type) {
                case "string": i.putExtra(key, String.valueOf(val)); return;
                case "int": i.putExtra(key, t.getInt("value")); return;
                case "long": i.putExtra(key, t.getLong("value")); return;
                case "float": i.putExtra(key, (float) t.getDouble("value")); return;
                case "bool": i.putExtra(key, t.getBoolean("value")); return;
                case "uri": i.putExtra(key, Uri.parse(String.valueOf(val))); return;
                case "int_list": {
                    JSONArray a = t.getJSONArray("value");
                    ArrayList<Integer> l = new ArrayList<>();
                    for (int k = 0; k < a.length(); k++) l.add(a.getInt(k));
                    i.putIntegerArrayListExtra(key, l);
                    return;
                }
                case "string_array": {
                    JSONArray a = t.getJSONArray("value");
                    String[] arr = new String[a.length()];
                    for (int k = 0; k < a.length(); k++) arr[k] = a.getString(k);
                    i.putExtra(key, arr);
                    return;
                }
                default: i.putExtra(key, String.valueOf(val)); return;
            }
        }
        if (v instanceof Boolean) i.putExtra(key, (Boolean) v);
        else if (v instanceof Integer) i.putExtra(key, (Integer) v);
        else if (v instanceof Long) i.putExtra(key, (Long) v);
        else if (v instanceof Double) i.putExtra(key, ((Double) v).floatValue());
        else if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            boolean ints = a.length() > 0;
            for (int k = 0; k < a.length(); k++) if (!(a.get(k) instanceof Integer)) ints = false;
            if (ints) {
                ArrayList<Integer> l = new ArrayList<>();
                for (int k = 0; k < a.length(); k++) l.add(a.getInt(k));
                i.putIntegerArrayListExtra(key, l);
            } else {
                String[] arr = new String[a.length()];
                for (int k = 0; k < a.length(); k++) arr[k] = a.getString(k);
                i.putExtra(key, arr);
            }
        } else if (v == JSONObject.NULL) i.putExtra(key, (String) null);
        else i.putExtra(key, String.valueOf(v));
    }
}
