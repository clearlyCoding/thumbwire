package dev.phonebridge.app.bridge;

import org.json.JSONArray;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Keeps apps the user blocked (or set to labels only) private wherever they show, not only when they
 * are in front: beside another app, in a floating window, as a notification in the shade, or as a card
 * in recent apps. Every reading of the screen passes {@link #filter} before anything else sees it, and
 * every touch passes {@link #touch}, against the windows as they are at that moment.
 */
final class Shield implements Device.Guard {
    /** A part of the home screen, recent apps or the notification shade that belongs to a private app. */
    static final class Area {
        final int[] b;
        final String pkg;
        final UiTree.Win win;
        final AppPolicy.Level level;
        /** A notification (its words are private), else the app's icon or card (its name isn't). */
        final boolean notification;
        /** Shows something of the app: black on a picture. */
        final boolean picture;

        Area(int[] b, String pkg, UiTree.Win win, AppPolicy.Level level, boolean notification, boolean picture) {
            this.b = b;
            this.pkg = pkg;
            this.win = win;
            this.level = level;
            this.notification = notification;
            this.picture = picture;
        }
    }

    /** A notification's words, as the shade may show them. */
    private static final class Words {
        final String pkg, label;
        final AppPolicy.Level level;
        final List<String> all = new ArrayList<>();

        Words(String pkg, String label, AppPolicy.Level level) {
            this.pkg = pkg;
            this.label = label.trim().toLowerCase(Locale.ROOT);
            this.level = level;
        }

        void add(Object o) {
            String s = o == null ? "" : String.valueOf(o).trim().toLowerCase(Locale.ROOT);
            if (s.length() >= 2) all.add(s);
        }

        /** The same words, or words that hold them (or the start of them: the shade cuts long ones). */
        boolean in(String shown) {
            String s = shown == null ? "" : shown.trim().toLowerCase(Locale.ROOT);
            if (s.isEmpty()) return false;
            if (s.equals(label)) return true;
            String cut = s.replaceAll("(…|\\.\\.\\.)$", "").trim();
            for (String w : all)
                if (s.equals(w) || w.length() >= 6 && s.contains(w) || cut.length() >= 6 && w.contains(cut)) return true;
            return false;
        }
    }

    static final String SYSTEM_UI = "com.android.systemui";

    private final Tools t;

    Shield(Tools t) { this.t = t; }

    private AppPolicy.Level level(String pkg) { return t.policy.level(pkg); }

    /** Whether the user blocked any app: only then does a touch need a look first. */
    boolean anyBlocked() { return t.policy.overrides().containsValue(AppPolicy.Level.BLOCKED); }

    private static String pkg(UiTree.Win w, UiTree.Screen scr) { return w.pkg.isEmpty() && w.focused ? scr.focusPkg : w.pkg; }

    // ------------------------------------------------------------------ reading

    /** The screen without what is private on it: the same object when nothing is. */
    @Override public UiTree.Screen filter(UiTree.Screen scr) {
        List<Area> areas = areas(scr);
        List<UiTree.Element> out = new ArrayList<>();
        List<int[]> black = new ArrayList<>();
        boolean changed = !areas.isEmpty();
        Map<String, String> titles = new HashMap<>();
        for (UiTree.Win w : scr.windows) {
            if (level(pkg(w, scr)) == AppPolicy.Level.NORMAL) continue;
            changed = true;
            if (!w.title.isEmpty()) titles.put(w.title, t.dev.label(pkg(w, scr)));
            black.addAll(shown(w, scr));
        }
        for (UiTree.Element e : scr.elements) {
            AppPolicy.Level l = level(e.pkg.isEmpty() ? scr.focusPkg : e.pkg), in = e.win == null ? l : level(pkg(e.win, scr));
            if (in.compareTo(l) > 0) l = in;
            UiTree.Element c = l == AppPolicy.Level.BLOCKED ? null : l == AppPolicy.Level.LABELS ? Tools.labelOnly(e) : e;
            for (Area a : areas) {
                if (c == null) break;
                if (!a.notification || a.win != e.win || !UiTree.inside(e.cx(), e.cy(), a.b)) continue;
                c = a.level == AppPolicy.Level.BLOCKED ? null : blank(e);
            }
            if (c != null && !titles.isEmpty()) {
                String by = c.hiddenBy, win = c.window;
                for (Map.Entry<String, String> x : titles.entrySet()) {
                    by = by.replace(x.getKey(), x.getValue());
                    if (l != AppPolicy.Level.NORMAL) win = win.replace(x.getKey(), x.getValue());
                }
                if (!by.equals(c.hiddenBy) || !win.equals(c.window)) {
                    if (c == e) c = e.copy();
                    c.hiddenBy = by;
                    c.window = win;
                }
            }
            changed |= c != e;
            if (c != null) out.add(c);
        }
        if (!changed) return scr;
        UiTree.Screen s = scr.like();
        s.raw = scr;
        s.elements = out;
        s.areas = areas;
        for (Area a : areas) if (a.picture) black.add(a.b);
        s.black = black;
        for (Map.Entry<String, String> x : titles.entrySet()) s.hiddenWindow = s.hiddenWindow.replace(x.getKey(), x.getValue());
        return s;
    }

    static UiTree.Element blank(UiTree.Element e) {
        UiTree.Element c = e.copy();
        c.text = "";
        c.desc = "";
        c.hint = "";
        c.parts.clear();
        c.whole = e.whole != null ? e.whole : e;
        return c;
    }

    /** What can be seen of a window: its area without the parts under other apps' windows. */
    private List<int[]> shown(UiTree.Win w, UiTree.Screen scr) {
        List<int[]> left = new ArrayList<>();
        int[] all = w.bounds == null ? new int[]{0, 0, scr.width, scr.height} : UiTree.intersect(w.bounds, new int[]{0, 0, scr.width, scr.height});
        if (all == null) return left;
        left.add(all);
        for (UiTree.Win o : scr.windows) {
            if (o == w || o.layer <= w.layer || o.bounds == null || !o.type.equals("TYPE_APPLICATION") || level(pkg(o, scr)) != AppPolicy.Level.NORMAL) continue;
            List<int[]> next = new ArrayList<>();
            for (int[] r : left) {
                int[] x = UiTree.intersect(r, o.bounds);
                if (x == null) { next.add(r); continue; }
                for (int[] p : new int[][]{{r[0], r[1], r[2], x[1]}, {r[0], x[3], r[2], r[3]}, {r[0], x[1], x[0], x[3]}, {x[2], x[1], r[2], x[3]}})
                    if (UiTree.area(p) > 0) next.add(p);
            }
            left = next;
        }
        return left;
    }

    /** Private apps' notifications, icons and cards in the system's own windows and the home app's. */
    private List<Area> areas(UiTree.Screen scr) {
        List<Area> out = new ArrayList<>();
        String home = null;
        boolean asked = false;
        List<Words> words = null;
        Map<String, String> names = null;
        for (UiTree.Win w : scr.windows) {
            if (w.root == null) continue;
            boolean system = w.pkg.equals(SYSTEM_UI);
            // The status and navigation bars hold neither.
            if (system && w.bounds != null && (w.bounds[3] - w.bounds[1]) * 100L < scr.height * 8L) continue;
            if (!system) {
                if (!asked) { home = t.dev.homeApp.get(); asked = true; }
                if (home == null || !home.equals(w.pkg)) continue;
            }
            if (names == null) names = names();
            if (system && words == null) words = words();
            scan(w.root, null, w, system ? words : new ArrayList<>(), names, scr, out);
        }
        return out;
    }

    /** Names of the apps that aren't NORMAL, in lower case. */
    private Map<String, String> names() {
        Map<String, String> m = new HashMap<>();
        for (Map.Entry<String, String> e : new HashMap<>(t.dev.launchableApps()).entrySet())
            if (level(e.getKey()) != AppPolicy.Level.NORMAL) m.put(e.getValue().trim().toLowerCase(Locale.ROOT), e.getKey());
        return m;
    }

    @SuppressWarnings("unchecked")
    private List<Words> words() {
        List<Words> out = new ArrayList<>();
        if (t.notifs == null) return out;
        try {
            t.notifs.poll();
        } catch (Exception ignored) { // no notification access: go by what is known
        }
        List<Map<String, Object>> now;
        synchronized (t.notifs) { now = new ArrayList<>(t.notifs.current.values()); }
        for (Map<String, Object> n : now) {
            String pkg = String.valueOf(n.get("pkg"));
            AppPolicy.Level l = level(pkg);
            if (l == AppPolicy.Level.NORMAL) continue;
            Words w = new Words(pkg, t.dev.label(pkg), l);
            for (String k : new String[]{"title", "text", "big_text", "conversation", "sub_text"}) w.add(n.get(k));
            if (n.get("messages") != null) for (String[] m : (List<String[]>) n.get("messages")) for (String s : m) w.add(s);
            if (n.get("lines") != null) for (String s : (List<String>) n.get("lines")) w.add(s);
            out.add(w);
        }
        return out;
    }

    private void scan(UiTree.Node n, int[] row, UiTree.Win w, List<Words> words, Map<String, String> names, UiTree.Screen scr, List<Area> out) {
        int[] b = UiTree.parseBounds(n.get("bounds"));
        if (b != null) b = UiTree.intersect(b, new int[]{0, 0, scr.width, scr.height});
        long all = (long) scr.width * scr.height;
        if (b != null && (n.is("clickable") || n.is("long-clickable") || n.is("click-action")) && UiTree.area(b) * 10L < all * 6) row = b;
        if (b != null) {
            // A widget, or a notification the app drew itself, says whose it is.
            String own = n.get("package");
            if (!own.isEmpty() && !own.equals(w.pkg) && level(own) != AppPolicy.Level.NORMAL) out.add(new Area(row != null ? row : b, own, w, level(own), true, true));
            for (String s : new String[]{n.get("text"), n.get("content-desc")}) {
                if (s.isEmpty()) continue;
                for (Words x : words) if (x.in(s)) out.add(new Area(row != null ? row : b, x.pkg, w, x.level, true, true));
                String name = s.trim().toLowerCase(Locale.ROOT);
                String pkg = names.get(name);
                if (pkg == null && name.indexOf(',') > 0) pkg = names.get(name.substring(0, name.indexOf(',')).trim()); // "Bank, 2 notifications"
                if (pkg == null) continue;
                int[] at = row != null ? row : b;
                out.add(new Area(at, pkg, w, level(pkg), false, UiTree.area(at) * 10L >= all)); // a card shows the app's last screen
            }
        }
        for (UiTree.Node k : n.kids) scan(k, row, w, words, names, scr, out);
    }

    // ------------------------------------------------------------------ touching

    /** Before any touch: refuses one that would land on an app the user blocked. Looks only when there is such an app. */
    @Override public void touch(JSONArray strokes) throws IOException {
        if (!anyBlocked()) return;
        UiTree.Screen scr = t.dev.look();
        for (int i = 0; i < strokes.length(); i++) {
            JSONArray p = strokes.optJSONObject(i).optJSONArray("points");
            if (p == null || p.length() == 0) continue;
            JSONArray a = p.optJSONArray(0), z = p.optJSONArray(p.length() - 1);
            check(scr, a.optInt(0), a.optInt(1), z.optInt(0) - a.optInt(0), z.optInt(1) - a.optInt(1));
        }
    }

    private void check(UiTree.Screen scr, int x, int y, int dx, int dy) throws IOException {
        UiTree.Win top = null;
        for (UiTree.Win w : scr.windows) {
            if (w.type.equals("TYPE_ACCESSIBILITY_OVERLAY") || w.type.equals("TYPE_MAGNIFICATION_OVERLAY") || w.bounds == null) continue;
            if (UiTree.inside(x, y, w.bounds) && (top == null || w.layer > top.layer)) top = w;
        }
        // The keyboard types into the app in front.
        String pkg = top == null || top.type.equals("TYPE_INPUT_METHOD") ? scr.focusPkg : pkg(top, scr);
        if (level(pkg) == AppPolicy.Level.BLOCKED) throw refused(pkg);
        boolean drag = Math.abs(dx) + Math.abs(dy) > 24;
        for (Area a : scr.areas) {
            if (a.level != AppPolicy.Level.BLOCKED || a.win != top || !UiTree.inside(x, y, a.b)) continue;
            // Moving the list a private row is in is fine; swiping the row away isn't.
            if (!drag || a.notification && Math.abs(dx) > Math.abs(dy)) throw refused(a.pkg);
        }
    }

    @Override public void press(UiTree.Element e) throws IOException {
        if (!anyBlocked()) return;
        if (level(e.pkg) == AppPolicy.Level.BLOCKED) throw refused(e.pkg);
        check(t.dev.look(), e.cx(), e.cy(), 0, 0);
    }

    /** Whether something of a blocked or labels-only app shows anywhere on the screen now. */
    boolean showing() throws IOException { return !t.dev.look().black.isEmpty(); }

    private IOException refused(String pkg) { return new Device.Refused(t.blocked(pkg).getMessage()); }
}
