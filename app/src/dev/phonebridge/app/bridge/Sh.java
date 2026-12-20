package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Quoting and command builders for the device shell. Every untrusted value goes through q(). */
public final class Sh {
    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9_@%+=:,./-]+$");

    public static String q(Object v) {
        String s = String.valueOf(v);
        if (!s.isEmpty() && SAFE.matcher(s).matches()) return s;
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    public static String join(List<String> args) {
        StringBuilder b = new StringBuilder();
        for (String a : args) {
            if (b.length() > 0) b.append(' ');
            b.append(q(a));
        }
        return b.toString();
    }

    public static String sqlLike(String v) {
        String e = v.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace("'", "''");
        return "'%" + e + "%' ESCAPE '\\'";
    }

    /** True when `input text` can type s exactly (printable ASCII, no "%s"). */
    public static boolean inputTextOk(String s) {
        if (s.contains("%s")) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7e) return false;
        }
        return true;
    }

    public static List<String> inputTextCommands(String text) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < text.length(); i += 40) {
            String part = text.substring(i, Math.min(text.length(), i + 40)).replace(" ", "%s");
            out.add("input text " + q(part));
        }
        return out;
    }

    private static final Map<String, String> TYPED = new LinkedHashMap<>();
    static {
        String[][] t = {{"string", "--es"}, {"int", "--ei"}, {"long", "--el"}, {"float", "--ef"}, {"bool", "--ez"},
                {"uri", "--eu"}, {"component", "--ecn"}, {"int_array", "--eia"}, {"int_list", "--eial"},
                {"long_array", "--ela"}, {"long_list", "--elal"}, {"float_array", "--efa"}, {"float_list", "--efal"},
                {"string_array", "--esa"}, {"string_list", "--esal"}};
        for (String[] x : t) TYPED.put(x[0], x[1]);
    }

    private static String listValue(JSONArray a, boolean strings) throws JSONException {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length(); i++) {
            if (i > 0) b.append(',');
            String v = String.valueOf(a.get(i));
            b.append(strings ? v.replace(",", "\\,") : v);
        }
        return b.toString();
    }

    static void extraArgs(JSONObject extras, List<String> out) throws JSONException {
        Iterator<String> it = extras.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = extras.get(k);
            if (v instanceof JSONObject && ((JSONObject) v).has("type")) {
                JSONObject t = (JSONObject) v;
                String type = t.getString("type");
                String flag = TYPED.get(type);
                if (flag == null) throw new IllegalArgumentException("unknown extra type " + type);
                Object val = t.opt("value");
                out.add(flag);
                out.add(k);
                if (type.endsWith("_array") || type.endsWith("_list")) {
                    JSONArray a = val instanceof JSONArray ? (JSONArray) val : new JSONArray().put(val);
                    out.add(listValue(a, type.startsWith("string")));
                } else {
                    out.add(String.valueOf(val));
                }
            } else if (v instanceof Boolean) {
                out.add("--ez"); out.add(k); out.add(v.toString());
            } else if (v instanceof Integer) {
                out.add("--ei"); out.add(k); out.add(v.toString());
            } else if (v instanceof Long) {
                long l = (Long) v;
                out.add(l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE ? "--ei" : "--el"); out.add(k); out.add(v.toString());
            } else if (v instanceof Double || v instanceof Float) {
                out.add("--ef"); out.add(k); out.add(v.toString());
            } else if (v instanceof JSONArray) {
                JSONArray a = (JSONArray) v;
                boolean ints = a.length() > 0;
                for (int i = 0; i < a.length(); i++) if (!(a.get(i) instanceof Integer)) ints = false;
                out.add(ints ? "--eial" : "--esa"); out.add(k); out.add(listValue(a, !ints));
            } else if (v == JSONObject.NULL) {
                out.add("--esn"); out.add(k);
            } else {
                out.add("--es"); out.add(k); out.add(String.valueOf(v));
            }
        }
    }

    public static String am(String kind, String action, String data, String mime, String category, String pkg,
                            String component, JSONObject extras, JSONArray flags) throws JSONException {
        List<String> a = new ArrayList<>();
        a.add("am");
        a.add("broadcast".equals(kind) ? "broadcast" : "service".equals(kind) ? "start-foreground-service" : "start");
        if (action != null) { a.add("-a"); a.add(action); }
        if (data != null) { a.add("-d"); a.add(data); }
        if (mime != null) { a.add("-t"); a.add(mime); }
        if (category != null) { a.add("-c"); a.add(category); }
        if (component != null) { a.add("-n"); a.add(component); }
        else if (pkg != null) { a.add("-p"); a.add(pkg); }
        if (flags != null) {
            for (int i = 0; i < flags.length(); i++) {
                String f = flags.getString(i);
                if (f.matches("--[a-z][a-z-]*")) a.add(f);
                else if (f.matches("(0x)?[0-9a-fA-F]+")) { a.add("-f"); a.add(f); }
                else throw new IllegalArgumentException("unsupported intent flag " + f);
            }
        }
        if (extras != null) extraArgs(extras, a);
        return join(a);
    }

    public static String contentQuery(String uri, String[] projection, String where, String sort) {
        List<String> a = new ArrayList<>();
        a.add("content"); a.add("query"); a.add("--uri"); a.add(uri);
        if (projection != null) { a.add("--projection"); a.add(String.join(":", projection)); }
        if (where != null) { a.add("--where"); a.add(where); }
        if (sort != null) { a.add("--sort"); a.add(sort); }
        return join(a);
    }

    /** Parse `content query` rows; values may contain ", " so split only before known columns. */
    public static List<Map<String, String>> contentRows(String text, String[] cols) {
        List<Map<String, String>> rows = new ArrayList<>();
        StringBuilder alt = new StringBuilder();
        for (String c : cols) {
            if (alt.length() > 0) alt.append('|');
            alt.append(Pattern.quote(c));
        }
        Pattern split = Pattern.compile(", (?=(?:" + alt + ")=)");
        List<String> records = new ArrayList<>();
        StringBuilder cur = null;
        for (String line : text.split("\n", -1)) {
            Matcher m = Pattern.compile("^Row: \\d+ (.*)$").matcher(line);
            if (m.matches()) {
                if (cur != null) records.add(cur.toString());
                cur = new StringBuilder(m.group(1));
            } else if (cur != null && !line.isEmpty()) {
                cur.append('\n').append(line);
            }
        }
        if (cur != null) records.add(cur.toString());
        for (String r : records) {
            Map<String, String> row = new LinkedHashMap<>();
            for (String part : split.split(r)) {
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                String v = part.substring(eq + 1);
                row.put(part.substring(0, eq).trim(), "NULL".equals(v) ? "" : v);
            }
            rows.add(row);
        }
        return rows;
    }
}
