package dev.phonebridge.app.bridge;

import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Screen contents as a short numbered list (same format as the Python bridge):
 * [id] Kind "label" #resource-id {flags} [x1,y1,x2,y2] (covered by ...)
 * Input: companion JSON (accessibility, all windows) or `uiautomator dump --windows` XML.
 */
public final class UiTree {
    static final Pattern BOUNDS = Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");
    static final String[] EDIT = {"EditText", "AutoCompleteTextView", "SearchAutoComplete", "ExtractEditText"};
    static final String[][] KIND = {{"EditText", "Field"}, {"AutoCompleteTextView", "Field"}, {"SearchAutoComplete", "Field"},
            {"ImageButton", "Button"}, {"FloatingActionButton", "Button"}, {"Button", "Button"}, {"CheckBox", "Checkbox"},
            {"Switch", "Switch"}, {"ToggleButton", "Toggle"}, {"RadioButton", "Radio"}, {"CheckedTextView", "Option"},
            {"SeekBar", "Slider"}, {"RatingBar", "Rating"}, {"ProgressBar", "Progress"}, {"Spinner", "Dropdown"},
            {"TabView", "Tab"}, {"Tab", "Tab"}, {"WebView", "Web"}, {"ImageView", "Image"}, {"TextView", "Text"},
            {"RecyclerView", "List"}, {"ListView", "List"}, {"GridView", "Grid"}, {"ScrollView", "Scroll"},
            {"ViewPager", "Pager"}, {"NestedScrollView", "Scroll"}};

    static final class Node {
        Map<String, String> a = new HashMap<>();
        List<Node> kids = new ArrayList<>();
        String get(String k) { String v = a.get(k); return v == null ? "" : v; }
        boolean is(String k) { return "true".equals(a.get(k)); }
    }

    static final class Win {
        String title = "", type = "", pkg = "";
        int[] bounds;
        boolean active, focused, pip; // pip: a picture-in-picture (floating) window
        int layer;
        Node root;
    }

    public static final class Element {
        public int id;
        public String kind, cls, text, desc, rid, pkg, window, hint = "", hiddenBy = "", nodeId = "";
        public int[] b;
        public List<String> flags = new ArrayList<>();
        public List<Object[]> parts = new ArrayList<>(); // {String text, int[] bounds}
        public boolean interactive = true;
        /** hiddenBy is another app's floating window (not the keyboard or a system window). */
        public boolean underFloating;
        /** The app offers a click (or a hold) on it as an accessibility action, so it can be pressed without a touch. */
        public boolean canPress, canHold;
        /** Only as an action, because its list handles touches itself (see where they are set). */
        public boolean pressOnly, holdOnly;
        /** The element is itself inside a floating window. */
        public boolean inFloating;
        /** The window it is in. */
        Win win;
        /** What this was before {@link Shield} left out what is private; null when nothing was. Never shown. */
        Element whole;

        Element whole() { return whole != null ? whole : this; }

        public Element copy() {
            Element c = new Element();
            c.id = id; c.kind = kind; c.cls = cls; c.text = text; c.desc = desc; c.rid = rid; c.pkg = pkg; c.window = window;
            c.hint = hint; c.hiddenBy = hiddenBy; c.underFloating = underFloating; c.inFloating = inFloating; c.nodeId = nodeId;
            c.canPress = canPress; c.canHold = canHold; c.pressOnly = pressOnly; c.holdOnly = holdOnly; c.b = b; c.interactive = interactive;
            c.win = win; c.whole = whole;
            c.flags = new ArrayList<>(flags);
            c.parts = new ArrayList<>(parts);
            return c;
        }

        public int cx() { return (b[0] + b[2]) / 2; }
        public int cy() { return (b[1] + b[3]) / 2; }

        public String label() {
            List<String> bits = new ArrayList<>();
            String own = !text.isEmpty() ? text : desc;
            if (!own.isEmpty()) bits.add(own);
            if (!desc.isEmpty() && !text.isEmpty() && !desc.equals(text)) bits.add(desc);
            for (Object[] p : parts) if (!bits.contains((String) p[0])) bits.add((String) p[0]);
            String s = String.join(" | ", bits).replace('\n', ' ');
            return s.length() <= 160 ? s : s.substring(0, 157) + "…";
        }

        public String line() {
            StringBuilder s = new StringBuilder("[" + id + "] " + kind);
            String lab = label();
            if (!lab.isEmpty()) s.append(" \"").append(lab).append('"');
            if (!hint.isEmpty() && !hint.equals(lab)) s.append(" hint=\"").append(hint).append('"');
            if (!rid.isEmpty()) s.append(" #").append(rid);
            if (!flags.isEmpty()) s.append(" {").append(String.join(",", flags)).append('}');
            s.append(" [").append(b[0]).append(',').append(b[1]).append(',').append(b[2]).append(',').append(b[3]).append(']');
            if (!hiddenBy.isEmpty()) s.append(" (covered by ").append(hiddenBy).append(')');
            return s.toString();
        }
    }

    public static final class Screen {
        public List<Element> elements = new ArrayList<>();
        public List<Win> windows = new ArrayList<>();
        public int width, height, rotation;
        public int[] keyboard;
        public String focusPkg = "";
        /**
         * Title of the window in front when Android gives Thumbwire no content for it (empty when
         * it does). Android 14 and later let an app keep a page from accessibility services that
         * aren't declared accessibility tools; Settings' Internet page on Android 17 does this.
         */
        public String hiddenWindow = "";
        public long takenAt = System.currentTimeMillis();
        public String source = "uiautomator";
        /** The reading before {@link Shield} left out private apps, only to compare with; null when nothing was left out. */
        Screen raw;
        /** Private apps' notifications, icons and cards, and everything to black out on a picture for them. */
        List<Shield.Area> areas = new ArrayList<>();
        List<int[]> black = new ArrayList<>();

        /** The same screen, with its elements still to be filled in. */
        Screen like() {
            Screen s = new Screen();
            s.windows = windows; s.width = width; s.height = height; s.rotation = rotation; s.keyboard = keyboard;
            s.focusPkg = focusPkg; s.hiddenWindow = hiddenWindow; s.takenAt = takenAt; s.source = source;
            s.raw = raw; s.areas = areas; s.black = black;
            return s;
        }

        public Element byId(int id) {
            for (Element e : elements) if (e.id == id) return e;
            return null;
        }

        /** Why the window in front shows nothing, and what to do instead. */
        public String hiddenNote() {
            String why = "\"" + hiddenWindow + "\" hides its content from Thumbwire: Android 14 and later let a page keep itself "
                    + "from accessibility services, so its buttons and text can't be listed.";
            if (focusPkg.isEmpty())
                return why + " Thumbwire also can't tell which app it belongs to, so it can't show a screenshot of it either. "
                        + "Ask the user what the page shows, or go back and try another route.";
            return why + " Look at it with screen mode=screenshot and tap what you see there with coords='screenshot'.";
        }

        public String header() {
            StringBuilder s = new StringBuilder("app: " + (focusPkg.isEmpty() ? "?" : focusPkg) + " | screen: " + width + "x" + height);
            if (rotation != 0) s.append(" rot ").append(rotation * 90).append('°');
            s.append(keyboard != null ? " | keyboard: SHOWN, covers y " + keyboard[1] + "-" + keyboard[3] : " | keyboard: hidden");
            return s.toString();
        }

        public String format(int max, String query) {
            List<Element> els = new ArrayList<>();
            for (Element e : elements) {
                if (query == null || query.isEmpty() || e.label().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))
                        || e.rid.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) els.add(e);
            }
            StringBuilder out = new StringBuilder(header());
            String curWin = null;
            int n = 0;
            for (Element e : els) {
                if (n++ >= max) break;
                if (!e.window.equals(curWin)) {
                    curWin = e.window;
                    out.append("\n-- window: ").append(e.window);
                }
                out.append('\n').append(e.line());
            }
            if (els.size() > max) out.append("\n(+").append(els.size() - max).append(" more elements not listed: scroll, or call screen with query=...)");
            if (!hiddenWindow.isEmpty()) out.append("\n(").append(hiddenNote()).append(')');
            else if (elements.isEmpty()) out.append("\n(no accessible elements: this screen may be a game, video, canvas, map, Flutter/WebView "
                    + "without accessibility, a secure screen, or still loading. Use screen with mode=screenshot to look at it.)");
            return out.toString();
        }

        /** Ranked matches for text: {score, element, x, y}. */
        public List<Object[]> find(String text, boolean exact) {
            String t = text.trim(), tl = t.toLowerCase(Locale.ROOT);
            List<Object[]> res = new ArrayList<>();
            for (Element e : elements) {
                int best = 0;
                int px = e.cx(), py = e.cy();
                List<Object[]> cands = new ArrayList<>();
                cands.add(new Object[]{e.text, e.b});
                cands.add(new Object[]{e.desc, e.b});
                cands.add(new Object[]{e.hint, e.b});
                cands.addAll(e.parts);
                for (Object[] c : cands) {
                    String s = (String) c[0];
                    if (s == null || s.isEmpty()) continue;
                    String sl = s.trim().toLowerCase(Locale.ROOT);
                    int sc;
                    if (s.trim().equals(t)) sc = 100;
                    else if (sl.equals(tl)) sc = 90;
                    else if (exact) continue;
                    else if (sl.startsWith(tl)) sc = 70;
                    else if (sl.contains(tl)) sc = 50;
                    else continue;
                    if (sc > best) {
                        best = sc;
                        int[] bb = (int[]) c[1];
                        px = (bb[0] + bb[2]) / 2;
                        py = (bb[1] + bb[3]) / 2;
                    }
                }
                if (!e.rid.isEmpty() && e.rid.equalsIgnoreCase(t) && best < 80) {
                    best = 80;
                    px = e.cx();
                    py = e.cy();
                }
                if (best > 0) {
                    if (e.interactive) best += 5;
                    if (e.hiddenBy.isEmpty()) best += 10;
                    if (!e.flags.contains("disabled")) best += 2;
                    res.add(new Object[]{best, e, px, py});
                }
            }
            res.sort((x, y) -> {
                int c = Integer.compare((Integer) y[0], (Integer) x[0]);
                if (c != 0) return c;
                Element ex = (Element) x[1], ey = (Element) y[1];
                return ex.b[1] != ey.b[1] ? Integer.compare(ex.b[1], ey.b[1]) : Integer.compare(ex.b[0], ey.b[0]);
            });
            return res;
        }

        /** The same for two readings that show the same. What floats over the app (a moving map, a video) doesn't count. */
        /** So many controls are compared; what changes after them isn't seen. */
        static final int COMPARED = 400;

        /** Whether the screen can change without signature() showing it: a password field, or a very long page. */
        boolean mayHideChanges() {
            if (raw != null) return raw.mayHideChanges();
            if (elements.size() > COMPARED) return true;
            for (Element e : elements) if (e.flags.contains("password")) return true;
            return false;
        }

        public String signature() {
            if (raw != null) return raw.signature();
            StringBuilder s = new StringBuilder(focusPkg);
            int n = 0;
            for (Element e : elements) {
                if (e.inFloating) continue;
                if (n++ >= COMPARED) break;
                s.append('\n').append(e.kind).append(':').append(e.label()).append(':')
                        .append(e.b[0]).append(',').append(e.b[1]).append(':').append(String.join(",", e.flags));
            }
            return Integer.toHexString(s.toString().hashCode());
        }
    }

    // ------------------------------------------------------------------ helpers

    static int[] parseBounds(String s) {
        if (s == null) return null;
        Matcher m = BOUNDS.matcher(s);
        if (!m.find()) return null;
        return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))};
    }

    static int area(int[] b) { return Math.max(0, b[2] - b[0]) * Math.max(0, b[3] - b[1]); }

    static int[] intersect(int[] a, int[] b) {
        int x1 = Math.max(a[0], b[0]), y1 = Math.max(a[1], b[1]), x2 = Math.min(a[2], b[2]), y2 = Math.min(a[3], b[3]);
        return (x2 > x1 && y2 > y1) ? new int[]{x1, y1, x2, y2} : null;
    }

    static String kindOf(String cls) {
        String s = cls.substring(cls.lastIndexOf('.') + 1);
        s = s.substring(s.lastIndexOf('$') + 1);
        for (String[] k : KIND) if (s.contains(k[0])) return k[1];
        return s.equals("View") || s.equals("ComposeView") || s.equals("AndroidComposeView") ? "View" : "Item";
    }

    static boolean isEdit(String cls, Node n) {
        if (n.is("editable")) return true;
        for (String e : EDIT) if (cls.contains(e)) return true;
        return false;
    }

    // ------------------------------------------------------------------ builder

    private static final class Builder {
        final List<Element> out = new ArrayList<>();
        int next = 1;

        void walk(Node n, String window, int[] clip, Element owner) {
            int[] b = parseBounds(n.get("bounds"));
            String cls = n.get("class");
            int[] vis = (b != null && area(b) > 0) ? intersect(b, clip) : null;
            if (n.is("invisible")) vis = null;
            String text = n.get("text").trim(), desc = n.get("content-desc").trim(), hint = n.get("hint").trim();
            if (n.is("password")) text = ""; // never read what a password field holds
            boolean click = n.is("clickable"), lng = n.is("long-clickable"), scroll = n.is("scrollable"),
                    check = n.is("checkable"), edit = isEdit(cls, n);
            // A list that handles touches itself (Android's file picker): its rows offer the hold only as an action, and some
            // the click too. The picker does call its rows clickable (seen on Android's own), so the hold gives them away.
            boolean canPress = n.is("click-action"), canHold = n.is("long-action"), holdOnly = canHold && !lng, pressOnly = canPress && (!click || holdOnly);
            click |= canPress;
            lng |= canHold;
            boolean interactive = click || lng || scroll || check || edit;
            Element me = owner;
            if (vis != null && interactive) {
                Element e = new Element();
                e.id = next++;
                e.kind = kindOf(cls);
                e.cls = cls;
                e.text = text;
                e.desc = desc;
                e.hint = hint;
                String rid = n.get("resource-id");
                rid = rid.contains(":id/") ? rid.substring(rid.indexOf(":id/") + 4) : rid;
                e.rid = rid.length() <= 40 ? rid : "";
                e.b = vis;
                e.pkg = n.get("package");
                e.window = window;
                e.nodeId = n.get("node-id");
                e.canPress = canPress;
                e.canHold = canHold;
                e.pressOnly = pressOnly;
                e.holdOnly = holdOnly;
                if (click) e.flags.add("click");
                if (lng) e.flags.add("long");
                if (scroll) e.flags.add("scroll");
                if (edit) e.flags.add("edit");
                if (check) e.flags.add(n.is("checked") ? "checked" : "unchecked");
                if (n.is("focused")) e.flags.add("focused");
                if (n.is("selected")) e.flags.add("selected");
                if (n.is("password")) e.flags.add("password");
                if ("false".equals(n.a.get("enabled"))) e.flags.add("disabled");
                out.add(e);
                if (!(scroll && !click && !lng && !edit)) me = e;
            } else if (vis != null && (!text.isEmpty() || !desc.isEmpty())) {
                if (owner != null) {
                    String t = !text.isEmpty() ? text : desc;
                    if (!t.equals(owner.text) && !t.equals(owner.desc) && owner.parts.size() < 6) owner.parts.add(new Object[]{t, vis});
                } else {
                    Element e = new Element();
                    e.id = next++;
                    String k = kindOf(cls);
                    e.kind = k.equals("Item") ? "Text" : k;
                    e.cls = cls;
                    e.text = text;
                    e.desc = desc.equals(text) ? "" : desc;
                    String rid = n.get("resource-id");
                    rid = rid.contains(":id/") ? rid.substring(rid.indexOf(":id/") + 4) : rid;
                    e.rid = rid.length() <= 40 ? rid : "";
                    e.b = vis;
                    e.pkg = n.get("package");
                    e.window = window;
                    e.interactive = false;
                    if (n.is("selected")) e.flags.add("selected");
                    out.add(e);
                }
            }
            int[] childClip = (vis != null && scroll) ? vis : clip;
            for (Node k : n.kids) walk(k, window, childClip, me);
        }
    }

    /**
     * The focused (or active) window's title when Android returned no content for it, or "" when
     * it did. Keyboards, accessibility overlays and windows with no area don't count.
     */
    static String hiddenTitle(Win w) {
        if (w == null || w.root != null) return "";
        if (w.type.equals("TYPE_INPUT_METHOD") || w.type.equals("TYPE_ACCESSIBILITY_OVERLAY")) return "";
        if (w.bounds != null && area(w.bounds) <= 0) return "";
        return !w.title.isEmpty() ? w.title : "the window in front";
    }

    static Screen build(List<Win> wins, int dw, int dh, int rotation, boolean includeSystem) {
        Screen scr = new Screen();
        scr.windows = wins;
        scr.width = dw;
        scr.height = dh;
        scr.rotation = rotation;
        int[] screen = {0, 0, dw, dh};
        for (Win w : wins) if (w.type.equals("TYPE_INPUT_METHOD") && w.bounds != null && area(w.bounds) > 0) scr.keyboard = w.bounds;
        Win focus = null;
        for (Win w : wins) if (w.focused) { focus = w; break; }
        if (focus == null) for (Win w : wins) if (w.active && !w.pip) { focus = w; break; }
        Map<Element, Win> windowOf = new java.util.IdentityHashMap<>();
        scr.focusPkg = focus != null ? focus.pkg : "";
        scr.hiddenWindow = hiddenTitle(focus);
        List<Win> order = new ArrayList<>(wins);
        order.sort((x, y) -> {
            if (x.focused != y.focused) return x.focused ? -1 : 1;
            if (x.active != y.active) return x.active ? -1 : 1;
            return Integer.compare(y.layer, x.layer);
        });
        Builder bld = new Builder();
        for (Win w : order) {
            if (w.type.equals("TYPE_INPUT_METHOD") || w.type.equals("TYPE_ACCESSIBILITY_OVERLAY")) continue;
            boolean app = w.type.equals("TYPE_APPLICATION");
            if (!app && !w.type.equals("") && !(includeSystem || w.active || w.focused)) continue;
            if (w.type.equals("TYPE_SPLIT_SCREEN_DIVIDER") || w.type.equals("TYPE_MAGNIFICATION_OVERLAY")) continue;
            int[] clip = w.bounds != null ? intersect(w.bounds, screen) : screen;
            if (clip == null || w.root == null) continue;
            String name = !w.title.isEmpty() ? w.title : (!w.pkg.isEmpty() ? w.pkg : w.type);
            if (!(w.focused || w.active)) name += " (not focused)";
            int before = bld.out.size();
            bld.walk(w.root, name, clip, null);
            for (Element e : bld.out.subList(before, bld.out.size())) {
                windowOf.put(e, w);
                e.win = w;
                e.inFloating = w.pip;
            }
        }
        scr.elements = bld.out;
        // what the keyboard, a system window on top or another app's floating window covers
        Map<String, Integer> layerOf = new HashMap<>();
        for (Win w : wins) layerOf.put(!w.title.isEmpty() ? w.title : (!w.pkg.isEmpty() ? w.pkg : w.type), w.layer);
        for (Element e : scr.elements) {
            String base = e.window.replace(" (not focused)", "");
            int layer = layerOf.containsKey(base) ? layerOf.get(base) : 0;
            if (scr.keyboard != null && inside(e.cx(), e.cy(), scr.keyboard)) { e.hiddenBy = "keyboard"; continue; }
            // A floating window gets the touch whether or not it has the focus.
            for (Win w : wins) {
                if (floatsOver(w, windowOf.get(e), screen) && inside(e.cx(), e.cy(), w.bounds)) {
                    e.hiddenBy = "floating window " + (!w.title.isEmpty() ? w.title : w.pkg);
                    e.underFloating = true;
                    break;
                }
            }
            if (e.underFloating) continue;
            for (Win w : wins) {
                if (w.bounds == null || w.type.equals("TYPE_APPLICATION") || w.type.equals("TYPE_INPUT_METHOD")
                        || w.type.equals("TYPE_ACCESSIBILITY_OVERLAY") || !(w.active || w.focused)) continue;
                String nm = !w.title.isEmpty() ? w.title : w.type;
                if (w.layer > layer && inside(e.cx(), e.cy(), w.bounds) && !nm.equals(base)) {
                    e.hiddenBy = nm;
                    break;
                }
            }
        }
        return scr;
    }

    /**
     * top is a floating window lying over under: picture-in-picture, or another app's smaller window
     * (a pop-up view, a permission question). A split screen's other half doesn't overlap, so it
     * never covers a point of this one.
     */
    static boolean floatsOver(Win top, Win under, int[] screen) {
        if (under == null || top == under || top.bounds == null || !top.type.equals("TYPE_APPLICATION") || top.layer <= under.layer) return false;
        if (top.pip) return true;
        int[] vis = intersect(top.bounds, screen);
        return vis != null && !top.pkg.isEmpty() && !under.pkg.isEmpty() && !top.pkg.equals(under.pkg)
                && area(vis) * 10L < area(screen) * 6L;
    }

    /** The app window a touch is normally meant for: the focused or active one, else the topmost, never a picture-in-picture one. */
    static Win front(List<Win> wins) {
        Win best = null;
        long bestRank = 0;
        for (Win w : wins) {
            if (!w.type.equals("TYPE_APPLICATION") || w.pip) continue;
            long rank = (w.focused ? 2_000_000L : w.active ? 1_000_000L : 0) + w.layer;
            if (best == null || rank > bestRank) { best = w; bestRank = rank; }
        }
        return best;
    }

    static boolean inside(int x, int y, int[] b) { return b[0] <= x && x < b[2] && b[1] <= y && y < b[3]; }

    // ------------------------------------------------------------------ companion JSON

    static int[] size(JSONObject data) {
        JSONArray size = data.optJSONArray("size");
        return new int[]{size != null ? size.optInt(0, 1080) : 1080, size != null ? size.optInt(1, 2400) : 2400};
    }

    /** The windows of a /tree or /windows answer. */
    static List<Win> windows(JSONObject data) {
        List<Win> wins = new ArrayList<>();
        JSONArray ws = data.optJSONArray("windows");
        for (int i = 0; ws != null && i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            Win win = new Win();
            win.title = w.optString("title", "");
            win.type = w.optString("type", "");
            win.bounds = parseBounds(w.optString("bounds", ""));
            win.active = w.optBoolean("active");
            win.focused = w.optBoolean("focused");
            win.layer = w.optInt("layer");
            win.pip = w.optBoolean("pip");
            JSONObject r = w.optJSONObject("root");
            if (r != null) {
                win.root = fromJson(r);
                win.pkg = win.root.get("package");
            } else {
                win.pkg = w.optString("package", "");   // a page that hides its content: its app, when Thumbwire could tell
            }
            wins.add(win);
        }
        return wins;
    }

    public static Screen fromCompanion(JSONObject data, boolean includeSystem) {
        int[] size = size(data);
        Screen s = build(windows(data), size[0], size[1], data.optInt("rotation"), includeSystem);
        s.source = "companion";
        return s;
    }

    private static Node fromJson(JSONObject o) {
        Node n = new Node();
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.equals("children")) continue;
            Object v = o.opt(k);
            n.a.put(k, String.valueOf(v));
        }
        JSONArray kids = o.optJSONArray("children");
        for (int i = 0; kids != null && i < kids.length(); i++) n.kids.add(fromJson(kids.optJSONObject(i)));
        return n;
    }

    // ------------------------------------------------------------------ uiautomator XML

    public static Screen fromUiautomator(String xml, int dw, int dh, boolean includeSystem) throws Exception {
        int end = xml.lastIndexOf('>');
        if (end >= 0) xml = xml.substring(0, end + 1);
        xml = xml.replaceAll("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]", "");
        XmlPullParser p = Xml.newPullParser();
        p.setInput(new StringReader(xml));
        List<Win> wins = new ArrayList<>();
        Win cur = null;
        List<Node> stack = new ArrayList<>();
        int rotation = 0;
        boolean multi = false;
        for (int ev = p.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = p.next()) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if (tag.equals("window")) {
                    multi = true;
                    cur = new Win();
                    cur.title = attr(p, "title");
                    cur.type = attr(p, "type");
                    cur.bounds = parseBounds(attr(p, "bounds"));
                    cur.active = "true".equals(attr(p, "active"));
                    cur.focused = "true".equals(attr(p, "focused"));
                    try { cur.layer = Integer.parseInt(attr(p, "layer")); } catch (NumberFormatException ignored) {}
                    wins.add(cur);
                } else if (tag.equals("hierarchy")) {
                    try { rotation = Integer.parseInt(attr(p, "rotation")); } catch (NumberFormatException ignored) {}
                    if (!multi) {
                        cur = new Win();
                        cur.type = "TYPE_APPLICATION";
                        cur.active = cur.focused = true;
                        cur.bounds = new int[]{0, 0, dw, dh};
                        wins.add(cur);
                    }
                } else if (tag.equals("node")) {
                    Node n = new Node();
                    for (int i = 0; i < p.getAttributeCount(); i++) n.a.put(p.getAttributeName(i), p.getAttributeValue(i));
                    if (stack.isEmpty()) {
                        if (cur != null && cur.root == null) {
                            cur.root = n;
                            if (cur.pkg.isEmpty()) cur.pkg = n.get("package");
                            if (!multi) cur.title = cur.pkg;
                        }
                    } else {
                        stack.get(stack.size() - 1).kids.add(n);
                    }
                    stack.add(n);
                }
            } else if (ev == XmlPullParser.END_TAG && p.getName().equals("node")) {
                stack.remove(stack.size() - 1);
            }
        }
        return build(wins, dw, dh, rotation, includeSystem);
    }

    private static String attr(XmlPullParser p, String name) {
        String v = p.getAttributeValue(null, name);
        return v == null ? "" : v;
    }
}
