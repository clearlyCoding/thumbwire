package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The small card Claude shows over the home screen and other apps during a voice call. It sits on
 * top of what Claude is working on, so Thumbwire swipes it out of the way before it touches the
 * screen, and never touches the screen through it.
 *
 * Only Claude's own card counts: other apps' floating windows (a video, a map) are left alone. The
 * swipe never closes anything or presses a button, so it doesn't hang up the call itself: a
 * floating window goes to the side of the screen, where Android tucks it away (Android 12 and
 * later), and a pop-up call notification goes up, back into the shade.
 */
final class CallCard {
    /** The apps whose call card this is: Claude, Claude Duet and ChatGPT. */
    static final Set<String> CALL_APPS = new HashSet<>();
    static {
        for (Assistant a : Assistant.values()) CALL_APPS.addAll(a.apps);
    }
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final Pattern CALL_WORDS = Pattern.compile("\\b(call|voice|listening)\\b", Pattern.CASE_INSENSITIVE);

    /** How long to watch for the card to leave after a swipe, and how long to leave one that won't go. */
    static long goneMs = 1500, stuckMs = 120_000;

    static final class Card {
        final String pkg;
        /** The part of the card that is on the screen. */
        final int[] b;
        /** A pop-up notification (swiped up) rather than a floating window (swiped to the side). */
        final boolean popUp;
        final int screenW;

        Card(String pkg, int[] b, boolean popUp, int screenW) {
            this.pkg = pkg;
            this.b = b;
            this.popUp = popUp;
            this.screenW = screenW;
        }

        boolean same(Card o) { return o != null && o.popUp == popUp && o.pkg.equals(pkg); }
    }

    private final Device dev;
    /** False for apps the user blocked in Thumbwire's privacy settings: their card isn't touched either. */
    private final Predicate<String> mayTouch;
    /** A card that wouldn't move, and until when not to try again. */
    private volatile Card stuck;
    private volatile long stuckUntil;
    /** Where cards were that the current tool call swiped away. */
    private final ThreadLocal<List<int[]>> swept = ThreadLocal.withInitial(ArrayList::new);
    private final ThreadLocal<Boolean> met = ThreadLocal.withInitial(() -> false);

    CallCard(Device dev, Predicate<String> mayTouch) {
        this.dev = dev;
        this.mayTouch = mayTouch;
    }

    /** The last card met, for its name in replies. */
    private volatile Card last;

    /** Whose card it is, by the name people know: "Claude" or "ChatGPT". */
    String whose() {
        Card c = stuck != null ? stuck : last;
        Assistant a = c == null ? null : Assistant.ofPackage(c.pkg);
        return a == null ? Assistant.now().title : a.title;
    }

    // ------------------------------------------------------------------ spotting it

    /** Claude's floating card in a /windows or /tree answer, or null. */
    static Card floating(JSONObject data) {
        int[] screen = screen(data);
        String front = front(data);
        JSONArray ws = data.optJSONArray("windows");
        for (int i = 0; ws != null && i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            String pkg = pkg(w), type = w.optString("type");
            if (!CALL_APPS.contains(pkg) || pkg.equals(front)) continue;
            // A picture-in-picture window, or a window drawn over other apps (Android lists those as system windows).
            if (!w.optBoolean("pip") && !(type.equals("TYPE_SYSTEM") && !w.optBoolean("focused"))) continue;
            int[] b = visible(w, screen);
            // Tucked away at the side already (a sliver stays), or too big to be a card.
            if (b == null || (b[2] - b[0]) * 100 < screen[2] * 12 || UiTree.area(b) > UiTree.area(screen) / 2) continue;
            return new Card(pkg, b, false, screen[2]);
        }
        return null;
    }

    /** The window ids where a pop-up notification may be showing: small, at the top, from the system, not the open shade. */
    static List<Integer> popUps(JSONObject data) {
        int[] screen = screen(data);
        List<Integer> out = new ArrayList<>();
        JSONArray ws = data.optJSONArray("windows");
        for (int i = 0; ws != null && i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            int[] b = visible(w, screen);
            if (b == null || w.optBoolean("focused") || w.optBoolean("pip") || !w.optString("type").equals("TYPE_SYSTEM")
                    || !SYSTEM_UI.equals(pkg(w))) continue;
            int h = b[3] - b[1];
            if (b[1] * 100 <= screen[3] * 15 && h * 100 >= screen[3] * 6 && h * 100 <= screen[3] * 45) out.add(w.optInt("id"));
        }
        return out;
    }

    /** A Claude app's notification for an ongoing voice call (never its messages or approval requests). */
    static boolean isCall(Map<String, Object> n) {
        if (!CALL_APPS.contains(String.valueOf(n.get("pkg")))) return false;
        if ("call".equals(n.get("category"))) return true;
        return Boolean.TRUE.equals(n.get("ongoing")) && CALL_WORDS.matcher(n.get("title") + " " + n.get("text")).find();
    }

    /** Claude's call notification popped up over the screen, from a /tree answer, or null. */
    static Card popUp(JSONObject tree, List<Map<String, Object>> notes) {
        List<Integer> ids = popUps(tree);
        JSONArray ws = tree.optJSONArray("windows");
        for (int i = 0; ws != null && i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            if (!ids.contains(w.optInt("id"))) continue;
            Set<String> texts = new HashSet<>();
            texts(w.optJSONObject("root"), texts);
            for (Map<String, Object> n : notes) {
                if (!isCall(n)) continue;
                String title = str(n.get("title")), text = str(n.get("text"));
                // All of its own words must be in the pop-up: another app's may share a title.
                if (title.isEmpty() && text.isEmpty()) continue;
                if ((title.isEmpty() || texts.contains(title)) && (text.isEmpty() || texts.contains(text)))
                    return new Card((String) n.get("pkg"), visible(w, screen(tree)), true, screen(tree)[2]);
            }
        }
        return null;
    }

    /** x1, y1, x2, y2, ms of the swipe that moves the card out of the way. */
    static int[] swipe(Card c) {
        int cx = (c.b[0] + c.b[2]) / 2, cy = (c.b[1] + c.b[3]) / 2, w = c.b[2] - c.b[0];
        if (c.popUp) return new int[]{cx, cy, cx, 0, 150};
        // Held near its inner edge, so most of the card is past the side of the screen when let go:
        // that is what makes Android tuck it away instead of putting it back.
        return cx < c.screenW / 2 ? new int[]{c.b[2] - w / 4, cy, 0, cy, 350} : new int[]{c.b[0] + w / 4, cy, c.screenW - 1, cy, 350};
    }

    private static String pkg(JSONObject w) {
        JSONObject r = w.optJSONObject("root");
        return r != null ? r.optString("package") : w.optString("package");
    }

    /** The app in front: the focused (or active, or topmost) application window that isn't picture-in-picture. */
    private static String front(JSONObject data) {
        JSONArray ws = data.optJSONArray("windows");
        JSONObject best = null;
        int bestRank = 0;
        for (int i = 0; ws != null && i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            if (!w.optString("type").equals("TYPE_APPLICATION") || w.optBoolean("pip")) continue;
            int rank = (w.optBoolean("focused") ? 2_000_000 : w.optBoolean("active") ? 1_000_000 : 0) + w.optInt("layer");
            if (best == null || rank > bestRank) { best = w; bestRank = rank; }
        }
        return best == null ? "" : pkg(best);
    }

    private static int[] screen(JSONObject data) {
        JSONArray s = data.optJSONArray("size");
        return new int[]{0, 0, s == null ? 1080 : s.optInt(0, 1080), s == null ? 2400 : s.optInt(1, 2400)};
    }

    private static int[] visible(JSONObject w, int[] screen) {
        int[] b = UiTree.parseBounds(w.optString("bounds"));
        return b == null ? null : UiTree.intersect(b, screen);
    }

    private static void texts(JSONObject n, Set<String> out) {
        if (n == null) return;
        out.add(n.optString("text").trim());
        out.add(n.optString("content-desc").trim());
        JSONArray k = n.optJSONArray("children");
        for (int i = 0; k != null && i < k.length(); i++) texts(k.optJSONObject(i), out);
    }

    private static String str(Object o) { return o == null ? "" : o.toString().trim(); }

    // ------------------------------------------------------------------ moving it

    private Card look() {
        try {
            JSONObject w = dev.companion.req("GET", "/windows", null, 3000);
            Card c = floating(w);
            if (c != null || popUps(w).isEmpty() || !dev.companion.notificationsAvailable()) return c;
            List<Map<String, Object>> calls = new ArrayList<>();
            for (Map<String, Object> n : dev.notificationList()) if (isCall(n)) calls.add(n);
            return calls.isEmpty() ? null : popUp(dev.companion.req("GET", "/tree", null, 10000), calls);
        } catch (Exception e) {
            return null; // can't tell (1.0's helper has no /windows): go on as before
        }
    }

    /** Starts a tool call: forgets what the last one on this thread moved. */
    void begin() {
        swept.get().clear();
        met.set(false);
    }

    /** Swipes the call card out of the way if one is showing, and checks that it went. */
    void clear() {
        if (!dev.useCompanion()) return;
        synchronized (dev.uiLock) {
            Card c = look();
            for (int tries = 0; c != null; tries++) {
                last = c;
                Card s = stuck;
                boolean known = c.same(s) && System.currentTimeMillis() < stuckUntil;
                if (known || tries == 2 || !mayTouch.test(c.pkg)) {
                    if (!known) stuckUntil = System.currentTimeMillis() + stuckMs;
                    stuck = c; // where it is now
                    met.set(true);
                    return;
                }
                Card next = c;
                try {
                    int[] g = swipe(c);
                    dev.swipe(g[0], g[1], g[2], g[3], g[4]);
                    long end = System.currentTimeMillis() + goneMs;
                    do {
                        Device.sleep(150);
                        next = look();
                    } while (c.same(next) && System.currentTimeMillis() < end);
                } catch (Exception ignored) {
                    // the swipe didn't reach the screen: counts as a try
                }
                dev.takeTouchNote(); // about this swipe, not the one asked for; the check above settles it
                if (!c.same(next)) {
                    swept.get().add(c.b);
                    tries = -1; // a different card may be next
                }
                c = next;
            }
            stuck = null;
        }
    }

    /** True where a card that wouldn't move covers the point. */
    boolean covers(int x, int y) {
        Card s = stuck;
        return s != null && UiTree.inside(x, y, s.b);
    }

    /** True where this tool call swiped a card away from the point. */
    boolean sweptFrom(int x, int y) {
        for (int[] b : swept.get()) if (UiTree.inside(x, y, b)) return true;
        return false;
    }

    /** Before every touch: never through a card that wouldn't move. */
    void notUnder(int x, int y) throws Tools.Bad {
        if (covers(x, y)) throw new Tools.Bad("The " + whose() + " call card is over that spot and wouldn't move aside, so Thumbwire didn't touch it. "
                + "Ask the user to swipe the card away, then try again.");
    }

    /** For a spot given as a position: whoever chose it was looking at the card, not at what is there now. */
    void notWhereItWas(int x, int y) throws Tools.Bad {
        notUnder(x, y);
        if (sweptFrom(x, y)) throw new Tools.Bad("The " + whose() + " call card was over that spot. Thumbwire swiped it away and touched nothing else. "
                + "Read the screen again and use what it shows now.");
    }

    /** What happened to the card during this tool call, for its reply, or null. */
    String note() {
        if (met.get() && stuck != null)
            return "(The " + whose() + " call card is on the screen and wouldn't move aside. Thumbwire won't touch anything under it: "
                    + "if it's in the way, ask the user to swipe it away.)";
        return swept.get().isEmpty() ? null : "(Swiped the " + whose() + " call card out of the way first.)";
    }
}
