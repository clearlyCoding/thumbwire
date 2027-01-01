package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Checks the values of a call against the tool's own description before anything runs, so that a
 * wrong kind of value gets a clear answer and never reaches the phone. A number or a yes/no written
 * as text is common and harmless: it's put right in place.
 */
final class Args {
    private Args() {}

    /** What "type_text" and the clipboard may carry; everything else is a name, a word or an address. */
    private static final int LONG_TEXT = 200_000, SHORT_TEXT = 20_000;
    /** Android itself runs no gesture that is longer than a minute or has more than ten fingers. */
    private static final int LONGEST_TOUCH_MS = 60_000, FINGERS = 10, POINTS = 1_000;

    /** What is wrong with the values, or null; args is put right where that is safe. */
    static String problem(JSONObject props, JSONObject args) throws JSONException {
        List<String> names = new ArrayList<>();
        for (java.util.Iterator<String> it = args.keys(); it.hasNext(); ) names.add(it.next());
        for (String k : names) {
            JSONObject spec = props == null ? null : props.optJSONObject(k);
            if (spec == null || args.isNull(k)) continue;
            String no = one(k, spec, args);
            if (no != null) return no;
        }
        return null;
    }

    private static String one(String k, JSONObject spec, JSONObject args) throws JSONException {
        Object v = args.get(k);
        String type = spec.optString("type");
        switch (type) {
            case "string": {
                if (v instanceof JSONObject || v instanceof JSONArray) return k + " takes text.";
                String s = String.valueOf(v);
                int most = k.equals("text") ? LONG_TEXT : SHORT_TEXT;
                if (s.length() > most) return k + " is too long: " + s.length() + " characters, at most " + most + ".";
                JSONArray words = spec.optJSONArray("enum");
                // Settings also go by other names, and device_setting lists them itself.
                if (words == null || k.equals("setting")) break;
                String near = null;
                for (int i = 0; i < words.length(); i++) if (words.getString(i).equals(s.trim().toLowerCase(Locale.ROOT))) near = words.getString(i);
                if (near == null) return k + " is one of " + words.join(", ").replace("\"", "") + ".";
                args.put(k, near);
                break;
            }
            case "integer": case "number": {
                Double n = v instanceof Number ? (Double) ((Number) v).doubleValue() : v instanceof String ? number((String) v) : null;
                if (n == null || n.isNaN() || n.isInfinite()) return k + " takes a number.";
                boolean whole = type.equals("integer");
                if (whole && n != Math.rint(n)) return k + " takes a whole number.";
                if (Math.abs(n) > Integer.MAX_VALUE) return k + " is out of range.";
                if (k.equals("duration_ms") && (n < 0 || n > LONGEST_TOUCH_MS)) return k + " is out of range: 0 to " + LONGEST_TOUCH_MS + ".";
                if (k.equals("index") && n < 0) return k + " is out of range: it starts at 0.";
                if (!(v instanceof Number)) args.put(k, whole ? (Object) n.intValue() : n);
                break;
            }
            case "boolean":
                if (v instanceof Boolean) break;
                if (v instanceof String && ((String) v).trim().matches("(?i)true|false")) args.put(k, ((String) v).trim().equalsIgnoreCase("true"));
                else return k + " takes true or false.";
                break;
            case "array":
                if (!(v instanceof JSONArray)) return k + " takes a list.";
                if (k.equals("strokes")) return strokes((JSONArray) v);
                if (((JSONArray) v).length() > 100) return k + " has too many entries.";
                break;
            case "object":
                if (!(v instanceof JSONObject)) return k + " takes an object.";
                if (v.toString().length() > LONG_TEXT) return k + " is too long.";
                break;
            default: // takes any kind; device_setting reads it itself
                if (String.valueOf(v).length() > SHORT_TEXT) return k + " is too long.";
        }
        return null;
    }

    private static Double number(String s) {
        s = s.trim();
        if (!s.matches("[+-]?\\d{1,12}(\\.\\d{1,12})?")) return null;
        return Double.valueOf(s);
    }

    private static String strokes(JSONArray all) {
        String shape = "strokes takes a list of {\"points\": [[x, y], ...], \"duration\": ms, \"start\": ms}.";
        if (all.length() == 0) return shape;
        if (all.length() > FINGERS) return "strokes takes at most " + FINGERS + " fingers.";
        int points = 0;
        for (int i = 0; i < all.length(); i++) {
            JSONObject s = all.optJSONObject(i);
            JSONArray p = s == null ? null : s.optJSONArray("points");
            if (p == null || p.length() == 0) return shape;
            points += p.length();
            if (points > POINTS) return "strokes takes at most " + POINTS + " points.";
            for (int j = 0; j < p.length(); j++) {
                JSONArray xy = p.optJSONArray(j);
                if (xy == null || xy.length() < 2 || Double.isNaN(xy.optDouble(0)) || Double.isNaN(xy.optDouble(1))) return shape;
            }
            double start = s.optDouble("start", 0), ms = s.optDouble("duration", 300);
            if (!(start >= 0 && ms >= 0 && start + ms <= LONGEST_TOUCH_MS)) return "strokes: a gesture lasts at most " + LONGEST_TOUCH_MS + " ms.";
        }
        return null;
    }
}
