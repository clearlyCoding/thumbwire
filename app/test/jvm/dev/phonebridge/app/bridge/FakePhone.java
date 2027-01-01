package dev.phonebridge.app.bridge;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A pretend phone for the tests: windows with buttons, touches that land on whatever is on top, and
 * a picture-in-picture window that can be dragged the way Android's can. The app's real Tools run on it.
 */
final class FakePhone implements A11yApi {
    static final int W = 1080, H = 2400;

    static final class Button {
        String text;
        final String cls;
        int[] b;
        /** What a tap on it does. */
        Runnable tapped = () -> {};
        int taps;
        boolean focused, password;
        /** A row whose list handles touches itself, as in Android's file picker: not "clickable", but it offers the action. */
        boolean actionOnly;
        /** The app calls it clickable, but offers the hold only as an action: how Android's file picker really describes its rows. */
        boolean holdActionOnly;
        /** Ignores touches, as such a list does with touches that aren't a finger's. */
        boolean deaf;
        /** Offers the click and the hold as accessibility actions; takesActions false: says no to them. */
        boolean offers, takesActions = true;
        /** The app answers the action too late for Android. */
        boolean late;
        int presses, holds;
        /** Text views inside it, as an app draws a code typed into one hidden field. */
        final List<String> parts = new ArrayList<>();
        /** What typing into it does; returns the error Android gives, or null. */
        java.util.function.Function<String, String> typing;

        Button(String text, String cls, int... b) {
            this.text = text;
            this.cls = cls;
            this.b = b;
        }
    }

    static final class Window {
        String title, pkg, type = "TYPE_APPLICATION";
        int[] b;
        int layer;
        boolean pip, focused, movable = true;
        final List<Button> buttons = new ArrayList<>();
        int taps;

        Window(String title, String pkg, int layer, int... b) {
            this.title = title;
            this.pkg = pkg;
            this.layer = layer;
            this.b = b;
        }

        Window with(Button... x) { buttons.addAll(Arrays.asList(x)); return this; }
    }

    final List<Window> windows = new ArrayList<>();
    /** Every touch that reached the screen, as "tap x,y" or "drag x,y > x,y". */
    final List<String> touches = new ArrayList<>();
    /** Everything typed, field by field. */
    final List<String> typed = new ArrayList<>();
    final Device dev;
    /** Keys pressed; keysWork false: Android refuses them. */
    final List<String> keys = new ArrayList<>();
    boolean keysWork = true;
    /** What a key does to the screen. */
    java.util.function.Consumer<String> onKey = k -> {};
    /** Players the media controls see, and the media keys sent. */
    final List<Media.Player> players = new ArrayList<>();
    final List<Integer> mediaKeys = new ArrayList<>();
    boolean seesPlayers = true;
    java.util.function.IntConsumer onMediaKey = c -> {};
    volatile boolean locked;
    /** The lock screen has no PIN, pattern or password. */
    boolean swipeLock;
    final Tools tools;
    /** Apps and pages Android was asked to open. */
    final List<JSONObject> started = new ArrayList<>();
    java.util.function.Consumer<JSONObject> onStart = b -> {};
    /** What was done with notifications directly, when Thumbwire has notification access. */
    final List<JSONObject> notifActs = new ArrayList<>();
    boolean seesNotifs;
    /** The notifications there are and what acting on one does, for a phone that has some. */
    static java.util.function.Supplier<JSONObject> notifList;
    static java.util.function.Consumer<JSONObject> notifAct;
    /** Runs at the start of every gesture. */
    Runnable onGesture = () -> {};

    FakePhone() throws Exception { this(new FakeContext()); }

    FakePhone(Context ctx) throws Exception {
        dev = new Device(ctx, this);
        dev.lock = new Device.Lock() {
            @Override public boolean awake() { return true; }
            @Override public boolean keyguard() { return locked; }
            @Override public boolean secure() { return locked && !swipeLock; }
        };
        set(dev, "readyUntil", Long.MAX_VALUE);
        set(dev, "labelsAt", System.currentTimeMillis() + 3_600_000);
        Field f = Device.class.getDeclaredField("labels");
        f.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String, String> labels = (Map<String, String>) f.get(dev);
        labels.put("org.test", "Test");
        for (String l : new String[]{"Video", "Music", "Launcher"}) labels.put("org." + l.toLowerCase(java.util.Locale.ROOT), l);
        JSONObject spec = new JSONObject(new String(Files.readAllBytes(Paths.get("assets/tools.json")), StandardCharsets.UTF_8));
        tools = new Tools(ctx, dev, null, null, new Flavor(false), spec);
        dev.homeApp = () -> "org.launcher";
        tools.playersNow = () -> {
            if (!seesPlayers) throw new Tools.Bad("no notification access");
            return new ArrayList<>(players);
        };
        tools.mediaKey = c -> { mediaKeys.add(c); onMediaKey.accept(c); };
    }

    static void set(Object o, String field, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(o, v);
    }

    /** Controls pressed through their accessibility action, as "press Name" or "press_hold Name". */
    final List<String> pressed = new ArrayList<>();
    /** Runs before such a press, to change the screen under it. */
    Runnable onPress = () -> {};

    private JSONObject press(JSONObject b) throws Exception {
        onPress.run();
        String action = b.getString("action"), node = b.getString("node");
        JSONArray at = b.getJSONArray("at");
        Button hit = null;
        synchronized (this) {
            for (Window w : windows) for (int i = 0; i < w.buttons.size(); i++)
                if (node.equals(w.layer + ":" + i)) hit = w.buttons.get(i);
        }
        if (hit == null) return new JSONObject().put("ok", false).put("error", "element not found (screen changed?)");
        if (!hit.offers || !hit.cls.equals(b.getString("class")) || !UiTree.inside(at.getInt(0), at.getInt(1), hit.b))
            return new JSONObject().put("ok", false).put("error", "the control moved or changed");
        pressed.add(action + " " + hit.text);
        if (!hit.takesActions) return new JSONObject().put("ok", false).put("late", false);
        if (action.equals("press")) hit.presses++; else hit.holds++;
        hit.tapped.run();
        return new JSONObject().put("ok", !hit.late).put("late", hit.late);
    }

    synchronized Window add(Window w) { windows.add(w); return w; }

    synchronized Window top(int x, int y) {
        Window t = null;
        for (Window w : windows) if (UiTree.inside(x, y, w.b) && (t == null || w.layer > t.layer)) t = w;
        return t;
    }

    private static String bounds(int[] b) { return "[" + b[0] + "," + b[1] + "][" + b[2] + "," + b[3] + "]"; }

    private synchronized JSONObject state() throws Exception {
        JSONArray a = new JSONArray();
        for (Window w : windows) {
            JSONArray kids = new JSONArray();
            for (int k = 0; k < w.buttons.size(); k++) {
                Button x = w.buttons.get(k);
                JSONArray in = new JSONArray();
                for (int i = 0; i < x.parts.size(); i++)
                    in.put(new JSONObject().put("class", "android.widget.TextView").put("package", w.pkg).put("text", x.parts.get(i))
                            .put("bounds", bounds(new int[]{x.b[0] + i * 100, x.b[1], x.b[0] + i * 100 + 90, x.b[3]})));
                kids.put(new JSONObject().put("class", x.cls).put("package", w.pkg).put("text", x.text).put("clickable", !x.cls.endsWith("TextView") && !x.actionOnly)
                        .put("long-clickable", x.offers && !x.actionOnly && !x.holdActionOnly).put("click-action", x.offers).put("long-action", x.offers).put("node-id", w.layer + ":" + k)
                        .put("enabled", true).put("focused", x.focused).put("password", x.password).put("bounds", bounds(x.b)).put("children", in));
            }
            a.put(new JSONObject().put("title", w.title).put("type", w.type).put("bounds", bounds(w.b)).put("active", w.focused)
                    .put("focused", w.focused).put("layer", w.layer).put("package", w.pkg).put("pip", w.pip)
                    .put("root", new JSONObject().put("class", "android.widget.FrameLayout").put("package", w.pkg).put("bounds", bounds(w.b)).put("children", kids)));
        }
        return new JSONObject().put("ok", true).put("windows", a).put("size", new JSONArray().put(W).put(H));
    }

    private void gesture(JSONArray strokes) throws Exception {
        onGesture.run();
        JSONArray p = strokes.getJSONObject(0).getJSONArray("points");
        int x = p.getJSONArray(0).getInt(0), y = p.getJSONArray(0).getInt(1);
        JSONArray e = p.getJSONArray(p.length() - 1);
        int x2 = e.getInt(0), y2 = e.getInt(1);
        boolean drag = Math.abs(x2 - x) + Math.abs(y2 - y) > 20;
        Runnable act = null;
        synchronized (this) {
            touches.add(drag ? "drag " + x + "," + y + " > " + x2 + "," + y2 : "tap " + x + "," + y);
            Window w = top(x, y);
            if (w == null) return;
            if (drag) {
                if (!w.pip || !w.movable) return;
                if (y2 > H * 85 / 100 && Math.abs(x2 - W / 2) < 200) { windows.remove(w); return; } // dropped on Android's X
                int ww = w.b[2] - w.b[0], wh = w.b[3] - w.b[1], top = Math.max(100, Math.min(H - 100 - wh, w.b[1] + y2 - y));
                int left = x2 < W / 2 ? 27 : W - 27 - ww; // it always comes to rest at an edge
                w.b = new int[]{left, top, left + ww, top + wh};
                return;
            }
            w.taps++;
            for (Button b : w.buttons) if (UiTree.inside(x, y, b.b)) { b.taps++; act = b.deaf ? null : b.tapped; }
        }
        if (act != null) act.run();
    }

    /** What typing answers besides that it went in, such as that the text can't be seen in the field. */
    JSONObject typeSays;
    /** The app each key was meant for; empty for whichever has the focus. */
    final List<String> keyApps = new ArrayList<>();

    @Override public boolean available() { return true; }
    @Override public boolean notificationsAvailable() { return seesNotifs; }
    @Override public JSONObject notif(String m, String path, JSONObject body, int t) throws IOException {
        if (m.equals("GET") && notifList != null) return notifList.get();
        notifActs.add(body);
        if (notifAct != null) notifAct.accept(body);
        try {
            return new JSONObject().put("ok", true).put("pressed", "x").put("via", "x");
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }
    @Override public void forget() {}
    @Override public Raw raw(String m, String p, JSONObject b, int t) throws IOException { throw new IOException("no such endpoint"); }

    @Override public JSONObject req(String m, String path, JSONObject body, int t) throws IOException {
        try {
            switch (path) {
                case "/windows": case "/tree": return state();
                case "/gesture": gesture(body.getJSONArray("strokes")); return new JSONObject().put("ok", true).put("outcome", "completed");
                case "/action": return press(body);
                case "/type": {
                    JSONArray at = body.getJSONArray("bounds");
                    synchronized (this) {
                        for (Window w : windows) for (Button x : w.buttons)
                            if (x.cls.endsWith("EditText") && x.b[0] == at.getInt(0) && x.b[1] == at.getInt(1)) {
                                String err = x.typing == null ? null : x.typing.apply(body.getString("text"));
                                typed.add(body.getString("text"));
                                if (err != null) return new JSONObject().put("ok", false).put("error", err);
                                x.text = body.getString("text");
                                boolean there = false; // some pages go on by themselves once a field is full
                                for (Window v : windows) there |= v.buttons.contains(x);
                                JSONObject r = new JSONObject().put("ok", true).put("method", "accessibility set-text").put("went_on", !there).put("app", "com.chat");
                                if (typeSays != null) for (String k : typeSays.keySet()) r.put(k, typeSays.get(k));
                                return r;
                            }
                    }
                    return new JSONObject().put("ok", false).put("error", "no focused text field");
                }
                case "/key":
                    if (!keysWork) return new JSONObject().put("ok", false).put("unsupported", true);
                    keys.add(body.getString("key"));
                    keyApps.add(body.optString("app"));
                    onKey.accept(body.getString("key"));
                    return new JSONObject().put("ok", true);
                case "/start":
                    started.add(body);
                    onStart.accept(body);
                    return new JSONObject().put("ok", true);
                case "/state": {
                    String pkg = "";
                    synchronized (this) { for (Window w : windows) if (w.focused) pkg = w.pkg; }
                    return new JSONObject().put("ok", true).put("package", pkg);
                }
                default: throw new IOException("no such endpoint " + path);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /** All text of a result. */
    static String text(JSONObject r) {
        StringBuilder s = new StringBuilder();
        JSONArray c = r.optJSONArray("content");
        for (int i = 0; c != null && i < c.length(); i++) s.append(c.optJSONObject(i).optString("text")).append('\n');
        return s.toString();
    }

    /** A context with settings kept in memory and nothing else. */
    static class FakeContext extends ContextWrapper {
        final Map<String, Map<String, Object>> prefs = new HashMap<>();

        FakeContext() { super(null); }

        @Override public String getPackageName() { return "dev.phonebridge.app"; }
        @Override public Context getApplicationContext() { return this; }
        @Override public Object getSystemService(String n) { return null; }
        @Override public AssetManager getAssets() { throw new IllegalStateException("no assets here"); }

        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            Map<String, Object> m = prefs.computeIfAbsent(name, k -> new HashMap<>());
            SharedPreferences.Editor[] ed = new SharedPreferences.Editor[1];
            ed[0] = (SharedPreferences.Editor) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class}, (p, me, a) -> {
                if (me.getName().startsWith("put")) m.put((String) a[0], a[1]);
                else if (me.getName().equals("remove")) m.remove(a[0]);
                else if (me.getName().equals("clear")) m.clear();
                return me.getName().equals("apply") ? null : me.getName().equals("commit") ? (Object) true : ed[0];
            });
            return (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class}, (p, me, a) -> {
                switch (me.getName()) {
                    case "edit": return ed[0];
                    case "getAll": return new HashMap<>(m);
                    case "contains": return m.containsKey(a[0]);
                    default: return me.getName().startsWith("get") ? m.getOrDefault(a[0], a[1]) : null;
                }
            });
        }
    }
}
