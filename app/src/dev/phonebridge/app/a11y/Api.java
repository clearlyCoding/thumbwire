package dev.phonebridge.app.a11y;

import dev.phonebridge.app.bridge.Step;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Request routing for the in-app accessibility API (formerly the helper's HTTP API). Keys mirror `uiautomator dump` attribute names. */
class Api {
    static final int VERSION = 1;
    private static final int MAX_NODES = 4000;
    private static final int MAX_DEPTH = 80;
    private final ThumbwireA11yService svc;

    Api(ThumbwireA11yService svc) {
        this.svc = svc;
    }

    Call.Response dispatch(Call.Request r) throws Exception {
        String route = r.method + " " + r.path;
        JSONObject body = r.body.length > 0 ? new JSONObject(new String(r.body, StandardCharsets.UTF_8)) : new JSONObject();
        switch (route) {
            case "GET /ping": return ok(ping());
            case "GET /state": return ok(state());
            case "GET /tree": return ok(tree());
            case "GET /windows": return ok(windows());
            case "POST /key": return ok(key(body));
            case "POST /unlock_pin": return ok(unlockPin(body));
            case "POST /action": return ok(nodeAction(body));
            case "POST /type": return ok(type(body));
            case "POST /gesture": return ok(gesture(body));
            case "POST /global": return ok(global(body));
            case "GET /screenshot": return screenshot(r);
            case "POST /clipboard":
                return ok(new JSONObject().put("ok", svc.setClipboard(body.optString("text", ""))));
            case "GET /clipboard": {
                String t = svc.getClipboard();
                return ok(new JSONObject().put("ok", t != null).put("text", t == null ? JSONObject.NULL : t));
            }
            case "GET /apps": return ok(apps());
            case "POST /start": return ok(startIntent(body));
            case "GET /notifications": return ok(notifications());
            case "POST /notification": return ok(notificationAction(body));
            case "POST /torch": {
                Boolean on = body.has("on") && !body.isNull("on") ? body.getBoolean("on") : null;
                Boolean st = svc.torch(on);
                return ok(new JSONObject().put("ok", true).put("on", st == null ? JSONObject.NULL : st));
            }
            case "GET /events":
                return ok(new JSONObject().put("events", svc.eventsSince(Long.parseLong(r.param("since", "0")))));
            default:
                return Call.Response.json(404, new JSONObject().put("error", "no such endpoint " + route));
        }
    }

    private static Call.Response ok(JSONObject o) {
        return Call.Response.json(200, o);
    }

    private JSONObject ping() throws JSONException {
        Point p = svc.displaySize();
        return new JSONObject().put("ok", true).put("version", VERSION).put("accessibility", true)
                .put("listener", NotifListener.instance != null).put("sdk", Build.VERSION.SDK_INT)
                .put("size", new JSONArray().put(p.x).put(p.y));
    }

    // ------------------------------------------------------------------ state

    /**
     * What's in front, cheaply: the foreground app (the top application window, preferring the
     * active or focused one), the active window's title, a system window (shade, lock screen,
     * dialog) if one has focus, and whether the keyboard is showing.
     */
    private JSONObject state() throws JSONException {
        AccessibilityWindowInfo app = null, active = null;
        boolean keyboard = false;
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            int t = w.getType();
            boolean act = w.isActive() || w.isFocused();
            if (t == AccessibilityWindowInfo.TYPE_INPUT_METHOD) keyboard = true;
            if (act && (active == null || w.getLayer() > active.getLayer())) active = w;
            if (t == AccessibilityWindowInfo.TYPE_APPLICATION && !w.isInPictureInPictureMode()) { // a floating video or call isn't the app in front
                boolean appAct = app != null && (app.isActive() || app.isFocused());
                if (app == null || (act && !appAct) || (act == appAct && w.getLayer() > app.getLayer())) app = w;
            }
        }
        JSONObject o = new JSONObject().put("ok", true).put("keyboard", keyboard);
        AccessibilityNodeInfo appRoot = app == null ? null : app.getRoot();
        String pkg = windowPackage(app);
        // The window shows no content now, so its app comes from memory (WindowOwners). Launch
        // detection reads this as the window going blank, as an app's start does on the home screen.
        if (pkg != null && (appRoot == null || appRoot.getPackageName() == null)) o.put("package_remembered", true);
        if (pkg == null) {
            AccessibilityNodeInfo r = svc.getRootInActiveWindow();
            if (r != null && r.getPackageName() != null) pkg = r.getPackageName().toString();
        }
        if (pkg != null) o.put("package", pkg);
        if (active != null) {
            int t = active.getType();
            o.put("type", ThumbwireA11yService.windowType(t));
            if (active.getTitle() != null) o.put("window", active.getTitle().toString());
            if (t != AccessibilityWindowInfo.TYPE_APPLICATION && t != AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                String title = active.getTitle() != null ? active.getTitle().toString() : windowPackage(active);
                o.put("system_window", title == null ? "system window" : title);
            }
        }
        return o;
    }

    /** The window's app: from its content, or for a page that hides its content, from WindowOwners. */
    private String windowPackage(AccessibilityWindowInfo w) {
        if (w == null) return null;
        AccessibilityNodeInfo r = w.getRoot();
        if (r != null && r.getPackageName() != null) {
            svc.owners.seen(w.getId(), r.getPackageName().toString());
            return r.getPackageName().toString();
        }
        return svc.owners.owner(w.getId(), System.currentTimeMillis());
    }

    // ------------------------------------------------------------------ keys

    /**
     * Keys pressed through accessibility: global actions (back, home, recents, the shade, lock,
     * power menu, screenshot) and editing keys on the focused text field. Anything else answers
     * unsupported=true, and the app reports that Android doesn't let apps press that key.
     */
    private JSONObject key(JSONObject b) throws Exception {
        String k = b.getString("key");
        int times = Math.max(1, Math.min(b.optInt("times", 1), 50));
        int global = -1;
        switch (k) {
            case "back": global = AccessibilityService.GLOBAL_ACTION_BACK; break;
            case "home": global = AccessibilityService.GLOBAL_ACTION_HOME; break;
            case "recents": case "app_switch": global = AccessibilityService.GLOBAL_ACTION_RECENTS; break;
            case "notifications": global = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick_settings": global = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS; break;
            case "collapse":
                global = Build.VERSION.SDK_INT >= 31 ? AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
                        : AccessibilityService.GLOBAL_ACTION_BACK;
                break;
            case "lock": case "sleep": global = AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN; break;
            case "power_menu": global = AccessibilityService.GLOBAL_ACTION_POWER_DIALOG; break;
            case "screenshot": global = AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT; break;
            // The launcher's app drawer (GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS, Android 12+)
            case "all_apps": if (Build.VERSION.SDK_INT >= 31) global = 14; break;
            default: break;
        }
        if (global >= 0) {
            for (int i = 0; i < times; i++) {
                if (!perform(global)) {
                    // System UI offers "dismiss the shade" only while the shade is open.
                    if (k.equals("collapse")) return new JSONObject().put("ok", true).put("note", "the shade wasn't open");
                    return new JSONObject().put("ok", false).put("error", "Android refused the " + k + " action");
                }
                if (i < times - 1) nap(300);
            }
            return new JSONObject().put("ok", true);
        }
        switch (k) {
            case "enter": case "delete": case "backspace": case "forward_delete": case "copy": case "paste": case "cut":
            case "select_all": case "move_home": case "move_end": case "left": case "right": case "space":
                break;
            default:
                return new JSONObject().put("ok", false).put("unsupported", true);
        }
        // Enter right after typing: only in the app that got the text, never in one that has come in front since.
        String app = b.optString("app", "");
        AccessibilityNodeInfo n = app.isEmpty() ? focusedInput() : focusedIn(app);
        if (n == null) return new JSONObject().put("ok", false).put("error", app.isEmpty() ? "no text field is focused (tap one first)"
                : "the app that got the text has no text field with the cursor any more");
        if (n.isPassword() && !k.equals("enter") && !k.equals("paste"))
            return new JSONObject().put("ok", false).put("error", "a password field can't be edited key by key here; type the whole value with type_text");
        for (int i = 0; i < times; i++) {
            String why = k.equals("enter") ? pressEnter(n) : k.equals("paste") ? pasteKey(n) : editKey(n, k) ? null : "the field refused " + k;
            if (why == null) continue;
            if (i > 0) why += " (after " + i + " of " + times + " presses)";
            return new JSONObject().put("ok", false).put("error", why);
        }
        return new JSONObject().put("ok", true);
    }

    /** How long Enter keeps looking for its field, and how long an answer may take and still be a plain "no". */
    static final long ENTER_TRIES_MS = 2500, ENTER_NO_MS = 1500;

    /**
     * Presses Enter in the focused field; null when it went in, else why not. After a tap or after text
     * arrives, Android can name the browser's outer frame as the focused item instead of the box in the
     * page, for seconds on end. That frame isn't a text field, so look inside it for the box that has
     * the focus, and press nothing until the field itself shows up. A refusal by a box in a web page
     * also means nothing was pressed, so forget what Android remembered and try again for a moment.
     * Never after a slow answer, which can hide an Enter that did go in, and never after a refusal by a
     * field outside web pages, where an app can act on Enter and still answer no: either would press it
     * twice.
     */
    private String pressEnter(AccessibilityNodeInfo n) throws InterruptedException {
        long end = System.currentTimeMillis() + ENTER_TRIES_MS;
        long pause = 100;
        boolean refused = false;
        CharSequence app = n.getPackageName();
        while (true) {
            n.refresh();
            if (!takesEnter(n)) {
                AccessibilityNodeInfo in = focusedInside(n);
                if (in != null && (!refused || inWebPage(in))) n = in;
            }
            boolean last = System.currentTimeMillis() + pause > end;
            if (takesEnter(n) || last) {
                long asked = System.currentTimeMillis();
                if (act(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) return null;
                if (System.currentTimeMillis() - asked >= ENTER_NO_MS)
                    return "the app took too long to answer Enter, so it may have been pressed: check the screen before pressing it again";
                if (last || !inWebPage(n)) return "the field refused enter";
                refused = true;
            }
            nap(pause);
            pause = Math.min(pause * 2, 500);
            svc.forgetScreen();
            AccessibilityNodeInfo f = focusedInput();
            // Only the same app, and after a refusal only its web page: focus that has moved elsewhere
            // isn't where Enter was meant to go.
            if (f != null && (!refused || inWebPage(f)) && android.text.TextUtils.equals(app, f.getPackageName())) n = f;
        }
    }

    /** A text field, or anything else that says it takes Enter; a browser's outer frame is neither. */
    private static boolean takesEnter(AccessibilityNodeInfo n) {
        return n.isEditable() || n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
    }

    /** The text field with input focus somewhere inside this item, or null. */
    private static AccessibilityNodeInfo focusedInside(AccessibilityNodeInfo top) {
        long end = System.currentTimeMillis() + 800;
        java.util.ArrayDeque<AccessibilityNodeInfo> queue = new java.util.ArrayDeque<>();
        queue.add(top);
        for (int seen = 0; !queue.isEmpty() && seen < 4000 && System.currentTimeMillis() < end; seen++) {
            AccessibilityNodeInfo n = queue.poll();
            if (n.isFocused() && n.isEditable()) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) queue.add(c);
            }
        }
        return null;
    }

    private static boolean editKey(AccessibilityNodeInfo n, String k) {
        n.refresh();
        CharSequence cs = n.getText();
        String t = cs == null || isPlaceholder(n, cs, false) ? "" : cs.toString();
        int s = n.getTextSelectionStart(), e = n.getTextSelectionEnd();
        if (s < 0 || s > t.length()) s = t.length();
        if (e < s || e > t.length()) e = s;
        java.text.BreakIterator bi = java.text.BreakIterator.getCharacterInstance();
        bi.setText(t);
        switch (k) {
            case "copy": return act(n, AccessibilityNodeInfo.ACTION_COPY);
            case "cut": return act(n, AccessibilityNodeInfo.ACTION_CUT);
            case "select_all": return select(n, 0, t.length());
            case "move_home": return select(n, 0, 0);
            case "move_end": return select(n, t.length(), t.length());
            case "left": {
                int c = s != e ? s : (s == 0 ? 0 : Math.max(0, bi.preceding(s)));
                return select(n, c, c);
            }
            case "right": {
                int c = s != e ? e : (e >= t.length() ? t.length() : bi.following(e));
                return select(n, c, c);
            }
            case "space": return replaceRange(n, t, s, e, " ");
            case "delete": case "backspace":
                if (s != e) return replaceRange(n, t, s, e, "");
                return s == 0 || replaceRange(n, t, Math.max(0, bi.preceding(s)), s, "");
            case "forward_delete":
                if (s != e) return replaceRange(n, t, s, e, "");
                return e >= t.length() || replaceRange(n, t, e, bi.following(e), "");
            default: return false;
        }
    }

    private static boolean replaceRange(AccessibilityNodeInfo n, String t, int s, int e, String with) {
        String next = t.substring(0, s) + with + t.substring(e);
        if (!act(n, AccessibilityNodeInfo.ACTION_SET_TEXT, ThumbwireA11yService.textArgs(next))) return false;
        int c = s + with.length();
        select(n, c, c);
        return true;
    }

    // ------------------------------------------------------------------ unlock (best effort)

    /**
     * Enters a PIN or password on the lock screen's bouncer: taps the keypad keys for a PIN (each
     * carries its digit as text or description), or sets the password field's text, then presses
     * Enter if there is such a key. The caller checks afterwards whether the phone unlocked.
     */
    private List<AccessibilityNodeInfo> lockScreenNodes() {
        List<AccessibilityNodeInfo> system = systemUiNodes();
        if (!system.isEmpty()) return system;
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        collect(svc.getRootInActiveWindow(), nodes, 0);
        return nodes;
    }

    private boolean appWindowShown(String pkg) {
        if (pkg == null) return false;
        for (AccessibilityWindowInfo w : svc.getWindows())
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && pkg.equals(windowPackage(w))) return true;
        return false;
    }

    /** The apps of the application windows Android lists now (a floating video or call left out). */
    private List<String> shownAppPackages() {
        List<String> out = new ArrayList<>();
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || w.isInPictureInPictureMode()) continue;
            String pkg = windowPackage(w);
            if (pkg != null) out.add(pkg);
        }
        return out;
    }

    /** Only the system UI's windows (lock screen, PIN screen, status bar), never an app's. */
    private List<AccessibilityNodeInfo> systemUiNodes() {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            String pkg = windowPackage(w);
            if ("com.android.systemui".equals(pkg)) collect(w.getRoot(), nodes, 0);
        }
        return nodes;
    }

    private static boolean pinScreen(List<AccessibilityNodeInfo> nodes) {
        if (digitKey(nodes, '1') != null && digitKey(nodes, '0') != null) return true;
        for (AccessibilityNodeInfo n : nodes) if (n.isEditable() && n.isPassword()) return true;
        return false;
    }

    /**
     * Brings up the lock screen's PIN or password screen: taps the lock icon where there is one
     * (Pixel and AOSP open it that way), otherwise swipes up (Samsung and older Pixels).
     */
    private List<AccessibilityNodeInfo> showPinScreen() throws Exception {
        List<AccessibilityNodeInfo> nodes = lockScreenNodes();
        if (pinScreen(nodes)) return nodes;
        // Right after waking, the lock icon can take a moment to accept clicks: try a few times.
        for (int attempt = 0; attempt < 3; attempt++) {
            AccessibilityNodeInfo icon = null;
            for (AccessibilityNodeInfo n : nodes) {
                String id = n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName();
                if (n.isVisibleToUser() && (id.endsWith("device_entry_icon_view") || id.endsWith("lock_icon_view") || id.endsWith("lock_icon"))) {
                    icon = n;
                    break;
                }
            }
            if (icon == null) break;
            act(clickable(icon), AccessibilityNodeInfo.ACTION_CLICK);
            for (int i = 0; i < 8; i++) {
                nap(250);
                nodes = lockScreenNodes();
                if (pinScreen(nodes)) return nodes;
            }
        }
        Point p = svc.displaySize();
        Path path = new Path();
        path.moveTo(p.x / 2f, p.y * 0.85f);
        path.lineTo(p.x / 2f, p.y * 0.3f);
        svc.runGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path, 0, 300)).build(), 4000);
        for (int i = 0; i < 8; i++) {
            nap(250);
            nodes = lockScreenNodes();
            if (pinScreen(nodes)) return nodes;
        }
        return nodes;
    }

    private JSONObject unlockPin(JSONObject b) throws Exception {
        String pin = b.getString("pin");
        AccessibilityNodeInfo active = svc.getRootInActiveWindow();
        String activePkg = active == null || active.getPackageName() == null ? null : active.getPackageName().toString();
        // Right after waking, the active window can still name the app that was open before the lock;
        // it only counts as in front when Android lists a window of that app right now.
        String cover = LockScreen.coveringApp(activePkg, appWindowShown(activePkg), shownAppPackages(), svc.getPackageName());
        boolean covered = cover != null;
        List<AccessibilityNodeInfo> nodes;
        if (covered) {
            // Another app is in front of the lock screen: look only at the system UI's windows, so a
            // number pad in that app (a call's keypad, the Clock's timer keys) is never taken for the
            // PIN keypad, and never swipe on that app.
            List<AccessibilityNodeInfo> system = systemUiNodes();
            if (LockScreen.next(true, pinScreen(system)) == LockScreen.Step.OCCLUDED)
                return new JSONObject().put("ok", false).put("pressed", 0).put("occluded", true)
                        .put("error", "another app is showing over the lock screen (" + cover + ")");
            nodes = system;
        } else {
            nodes = showPinScreen();
        }
        AccessibilityNodeInfo field = null;
        for (AccessibilityNodeInfo n : nodes) if (n.isEditable() && n.isPassword()) { field = n; break; }
        int pressed = 0;
        String via;
        if (pin.matches("\\d+") && digitKey(nodes, pin.charAt(0)) != null) {
            for (char c : pin.toCharArray()) {
                AccessibilityNodeInfo key = digitKey(nodes, c);
                if (key == null || !act(key, AccessibilityNodeInfo.ACTION_CLICK))
                    return new JSONObject().put("ok", false).put("pressed", pressed)
                            .put("error", "couldn't press keypad key " + (pressed + 1) + " of " + pin.length());
                pressed++;
                nap(150);
            }
            via = "keypad";
        } else if (field != null) {
            if (!act(field, AccessibilityNodeInfo.ACTION_SET_TEXT, ThumbwireA11yService.textArgs(pin)))
                return new JSONObject().put("ok", false).put("pressed", 0).put("error", "the password field refused the text");
            via = "password field";
        } else {
            return new JSONObject().put("ok", false).put("pressed", 0).put("error", "no PIN keypad or password field on screen");
        }
        nap(250);
        AccessibilityNodeInfo enter = enterKey(nodes);
        boolean entered = false;
        if (enter != null) entered = act(enter, AccessibilityNodeInfo.ACTION_CLICK);
        else if (field != null) entered = act(field, AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        return new JSONObject().put("ok", true).put("via", via).put("enter", entered);
    }

    private static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 40 || out.size() > 3000) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, depth + 1);
    }

    private static final java.util.regex.Pattern KEY_WITH_LETTERS = java.util.regex.Pattern.compile("^(\\d)[\\s,]+[A-Za-z+]{1,5}$");

    private static AccessibilityNodeInfo digitKey(List<AccessibilityNodeInfo> nodes, char d) {
        String ds = String.valueOf(d);
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser()) continue;
            for (CharSequence cs : new CharSequence[]{n.getText(), n.getContentDescription()}) {
                if (cs == null) continue;
                String t = cs.toString().trim();
                java.util.regex.Matcher m = KEY_WITH_LETTERS.matcher(t);
                if (t.equals(ds) || (m.matches() && m.group(1).equals(ds))) {
                    AccessibilityNodeInfo c = clickable(n);
                    if (c.isClickable()) return c;
                }
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo enterKey(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser()) continue;
            String id = n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName().toLowerCase(java.util.Locale.ROOT);
            CharSequence lc = n.getContentDescription() != null ? n.getContentDescription() : n.getText();
            String label = lc == null ? "" : lc.toString().trim().toLowerCase(java.util.Locale.ROOT);
            if (id.endsWith("key_enter") || id.endsWith(":id/enter") || id.contains("ok_button")
                    || label.equals("enter") || label.equals("ok") || label.equals("done")) {
                AccessibilityNodeInfo c = clickable(n);
                if (c.isClickable()) return c;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ tree

    private JSONObject tree() throws JSONException {
        JSONObject out = new JSONObject();
        JSONArray wins = new JSONArray();
        List<AccessibilityWindowInfo> windows = svc.getWindows();
        int[] budget = {MAX_NODES};
        for (AccessibilityWindowInfo w : windows) {
            JSONObject wo = window(w);
            AccessibilityNodeInfo root = w.getRoot();
            if (root != null) {
                if (root.getPackageName() != null) svc.owners.seen(w.getId(), root.getPackageName().toString());
                wo.put("root", node(root, w.getId() + ":", 0, budget));
            } else {
                String owner = svc.owners.owner(w.getId(), System.currentTimeMillis());
                if (owner != null) wo.put("package", owner);
            }
            wins.put(wo);
        }
        if (wins.length() == 0) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null) {
                JSONObject wo = new JSONObject();
                Rect b = new Rect();
                root.getBoundsInScreen(b);
                wo.put("id", -1).put("title", "").put("type", "TYPE_APPLICATION").put("bounds", bounds(b))
                        .put("active", true).put("focused", true).put("layer", 0);
                wo.put("root", node(root, "-1:", 0, budget));
                wins.put(wo);
            }
        }
        Point p = svc.displaySize();
        out.put("windows", wins);
        out.put("size", new JSONArray().put(p.x).put(p.y));
        out.put("rotation", svc.rotation());
        out.put("truncated", budget[0] <= 0);
        return out;
    }

    private static JSONObject window(AccessibilityWindowInfo w) throws JSONException {
        Rect b = new Rect();
        w.getBoundsInScreen(b);
        JSONObject o = new JSONObject();
        o.put("id", w.getId());
        o.put("title", w.getTitle() == null ? "" : w.getTitle().toString());
        o.put("type", ThumbwireA11yService.windowType(w.getType()));
        o.put("bounds", bounds(b));
        o.put("active", w.isActive());
        o.put("focused", w.isFocused());
        o.put("layer", w.getLayer());
        if (w.isInPictureInPictureMode()) o.put("pip", true);
        return o;
    }

    /** The windows on the screen without their content: quick enough to check before every touch. */
    private JSONObject windows() throws JSONException {
        JSONArray wins = new JSONArray();
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            String pkg = windowPackage(w);
            wins.put(window(w).put("package", pkg == null ? "" : pkg));
        }
        Point p = svc.displaySize();
        return new JSONObject().put("ok", true).put("windows", wins).put("size", new JSONArray().put(p.x).put(p.y));
    }

    private static String bounds(Rect b) {
        return "[" + b.left + "," + b.top + "][" + b.right + "," + b.bottom + "]";
    }

    private JSONObject node(AccessibilityNodeInfo n, String path, int depth, int[] budget) throws JSONException {
        budget[0]--;
        JSONObject o = new JSONObject();
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        CharSequence text = n.getText();
        boolean hintShowing = isPlaceholder(n, text, false);
        o.put("class", n.getClassName() == null ? "" : n.getClassName().toString());
        o.put("text", text == null || hintShowing || n.isPassword() ? "" : text.toString()); // never read password fields
        o.put("content-desc", n.getContentDescription() == null ? "" : n.getContentDescription().toString());
        o.put("resource-id", n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName());
        o.put("package", n.getPackageName() == null ? "" : n.getPackageName().toString());
        if (n.getHintText() != null) o.put("hint", n.getHintText().toString());
        else if (hintShowing && text != null) o.put("hint", text.toString());
        o.put("bounds", bounds(b));
        o.put("clickable", n.isClickable());
        o.put("long-clickable", n.isLongClickable());
        // Some lists handle touches themselves: their rows aren't "clickable", but offer the click as an action.
        if (offers(n, AccessibilityNodeInfo.ACTION_CLICK) && !webNode(n)) o.put("click-action", true);
        if (offers(n, AccessibilityNodeInfo.ACTION_LONG_CLICK) && !webNode(n)) o.put("long-action", true);
        o.put("scrollable", n.isScrollable());
        o.put("checkable", n.isCheckable());
        o.put("checked", n.isChecked());
        o.put("enabled", n.isEnabled());
        o.put("focusable", n.isFocusable());
        o.put("focused", n.isFocused());
        o.put("selected", n.isSelected());
        o.put("password", n.isPassword());
        if (n.isEditable()) o.put("editable", true);
        if (!n.isVisibleToUser()) o.put("invisible", true);
        o.put("node-id", path);
        int count = n.getChildCount();
        if (count > 0 && depth < MAX_DEPTH && budget[0] > 0) {
            JSONArray kids = new JSONArray();
            for (int i = 0; i < count && budget[0] > 0; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c == null) continue;
                kids.put(node(c, path + (path.endsWith(":") ? "" : ".") + i, depth + 1, budget));
            }
            o.put("children", kids);
        }
        return o;
    }

    private AccessibilityNodeInfo resolve(String nodeId) {
        int colon = nodeId.indexOf(':');
        if (colon < 0) return null;
        int winId = Integer.parseInt(nodeId.substring(0, colon));
        String rest = nodeId.substring(colon + 1);
        AccessibilityNodeInfo cur = null;
        if (winId == -1) {
            cur = svc.getRootInActiveWindow();
        } else {
            for (AccessibilityWindowInfo w : svc.getWindows()) {
                if (w.getId() == winId) {
                    cur = w.getRoot();
                    break;
                }
            }
        }
        if (cur == null || rest.isEmpty()) return cur;
        for (String part : rest.split("\\.")) {
            int idx = Integer.parseInt(part);
            if (idx >= cur.getChildCount()) return null;
            cur = cur.getChild(idx);
            if (cur == null) return null;
        }
        return cur;
    }

    private static boolean offers(AccessibilityNodeInfo n, int action) {
        for (AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) if (a.getId() == action) return true;
        return false;
    }

    /** A part of a web page: browsers offer actions there far more freely than apps do. */
    private static boolean webNode(AccessibilityNodeInfo n) {
        android.os.Bundle x = n.getExtras();
        return x != null && x.containsKey("AccessibilityNodeInfo.chromeRole");
    }

    /**
     * Clicks (or holds) exactly this control through its own accessibility action, once. "at" is the
     * middle of the control as it was read: if something else is there by now, nothing is pressed.
     */
    private JSONObject press(AccessibilityNodeInfo n, JSONObject b, boolean hold) throws JSONException {
        int action = hold ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        JSONArray at = b.getJSONArray("at");
        CharSequence cls = n.getClassName();
        if (!r.contains(at.getInt(0), at.getInt(1)) || !b.optString("class", "").contentEquals(cls == null ? "" : cls)
                || !n.isVisibleToUser() || !n.isEnabled() || !offers(n, action))
            return new JSONObject().put("ok", false).put("error", "the control moved or changed");
        long t0 = android.os.SystemClock.uptimeMillis();
        boolean ok = act(n, action);
        // Android waits about 5 seconds for the app's answer, then says no although the app may still do it.
        boolean late = !ok && android.os.SystemClock.uptimeMillis() - t0 > 2500;
        return new JSONObject().put("ok", ok).put("late", late);
    }

    private JSONObject nodeAction(JSONObject b) throws JSONException {
        AccessibilityNodeInfo n = resolve(b.getString("node"));
        if (n == null) return new JSONObject().put("ok", false).put("error", "element not found (screen changed?)");
        String action = b.optString("action", "click");
        boolean ok;
        switch (action) {
            case "click": ok = act(clickable(n), AccessibilityNodeInfo.ACTION_CLICK); break;
            case "long_click": ok = act(clickable(n), AccessibilityNodeInfo.ACTION_LONG_CLICK); break;
            case "press": return press(n, b, false);
            case "press_hold": return press(n, b, true);
            case "focus": ok = act(n, AccessibilityNodeInfo.ACTION_FOCUS); break;
            case "scroll_forward": ok = act(n, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); break;
            case "scroll_backward": ok = act(n, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD); break;
            case "show_on_screen": ok = act(n, AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId()); break;
            case "set_text": ok = act(n, AccessibilityNodeInfo.ACTION_SET_TEXT,
                    ThumbwireA11yService.textArgs(b.optString("text", ""))); break;
            case "clear": ok = act(n, AccessibilityNodeInfo.ACTION_SET_TEXT, ThumbwireA11yService.textArgs("")); break;
            default: return new JSONObject().put("ok", false).put("error", "unknown action " + action);
        }
        return new JSONObject().put("ok", ok);
    }

    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable() || cur.isLongClickable()) return cur;
            cur = cur.getParent();
        }
        return n;
    }

    // ------------------------------------------------------------------ typing

    /**
     * Every press, every text and every selection goes through here: nothing once the user has paused
     * Thumbwire, however far this call has got. What Android is already doing by then can't be called back.
     */
    private static boolean act(AccessibilityNodeInfo n, int action) {
        return act(n, action, null);
    }

    private static boolean act(AccessibilityNodeInfo n, int action, Bundle args) {
        Step step = Step.begin(action == AccessibilityNodeInfo.ACTION_PASTE ? "paste" : action == AccessibilityNodeInfo.ACTION_SET_TEXT ? "text"
                : action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId() ? "enter" : "press");
        boolean done = args == null ? n.performAction(action) : n.performAction(action, args);
        step.done();
        return done;
    }

    /** What a paste came to. */
    private static final int PASTED = 0, REFUSED = 1, AWAY = 2, UNSURE = 3, NO_CLIP = 4;

    /** How long a paste waits for the field's app to be in front. */
    static final long FRONT_MS = 1500;

    /**
     * Waits until the field's app is in front; false when it isn't. Android lets only that app read the
     * clipboard: any other gets an empty paste, or the one it remembers, and still answers that it pasted.
     */
    private boolean comesInFront(AccessibilityNodeInfo n) throws InterruptedException {
        long end = System.currentTimeMillis() + FRONT_MS;
        for (boolean waited = false; ; waited = true) {
            svc.forgetScreen();
            Boolean in = svc.inFront(n);
            if (in == null) return true; // Android doesn't say
            if (in) {
                // A browser that has just come in front needs a moment to forget the clipboard it remembers.
                if (waited || svc.focusMovedSince(System.currentTimeMillis() - 300)) nap(300);
                return true;
            }
            if (System.currentTimeMillis() >= end) return false;
            nap(100);
        }
    }

    /**
     * One paste into a field whose app is in front (see comesInFront). text: what to put on the clipboard
     * first, or null to paste what is there. PASTED only when the app stayed in front all along, since
     * the app's own answer doesn't tell whether Android let it have the text.
     */
    private int paste(AccessibilityNodeInfo n, String text) throws InterruptedException {
        dev.phonebridge.app.bridge.Device.mayGoOn();
        long from = System.currentTimeMillis();
        if (text != null) {
            boolean set = svc.setClipboard(text);
            nap(150); // first, so that a pause ends the call here
            if (!set) return NO_CLIP;
        }
        svc.forgetScreen();
        if (Boolean.FALSE.equals(svc.inFront(n))) return AWAY;
        if (!act(n, AccessibilityNodeInfo.ACTION_PASTE)) return REFUSED;
        // The app reads the clipboard a moment after it answers.
        nap(250);
        svc.forgetScreen();
        return Boolean.FALSE.equals(svc.inFront(n)) || svc.focusMovedSince(from) ? UNSURE : PASTED;
    }

    private static JSONObject nothingPasted(int how) throws JSONException {
        return new JSONObject().put("ok", false).put("away", how == AWAY).put("error", how == AWAY ? dev.phonebridge.app.bridge.Device.AWAY
                : "Android didn't take the text onto the clipboard in time, so nothing was typed; try again");
    }

    /**
     * The paste key: null when the clipboard went in, else why not. As with Enter, Android can name the
     * browser's outer frame as the item with the cursor. That frame takes no paste, so look inside it for
     * the box itself, and after a plain no from a web page look again for a moment. Never after a paste
     * that may have gone in, nor after a slow answer: either would put the text in twice.
     */
    private String pasteKey(AccessibilityNodeInfo n) throws InterruptedException {
        long end = System.currentTimeMillis() + ENTER_TRIES_MS;
        long pause = 100;
        boolean refused = false;
        CharSequence app = n.getPackageName();
        while (true) {
            n.refresh();
            if (!takesPaste(n)) {
                AccessibilityNodeInfo in = focusedInside(n);
                if (in != null && (!refused || inWebPage(in))) n = in;
            }
            boolean last = System.currentTimeMillis() + pause > end;
            if (takesPaste(n) || last) {
                if (!comesInFront(n)) return dev.phonebridge.app.bridge.Device.AWAY;
                long asked = System.currentTimeMillis();
                switch (paste(n, null)) {
                    case PASTED: return null;
                    case AWAY: return dev.phonebridge.app.bridge.Device.AWAY;
                    case UNSURE: return "another app came in front during the paste, so it may be missing: check on the screen before pasting again";
                    default: break;
                }
                if (System.currentTimeMillis() - asked >= ENTER_NO_MS)
                    return "the app took too long to answer the paste, so it may be there: check on the screen before pasting again";
                if (last || !inWebPage(n)) return "the field refused paste";
                refused = true;
            }
            nap(pause);
            pause = Math.min(pause * 2, 500);
            svc.forgetScreen();
            AccessibilityNodeInfo f = focusedInput();
            if (f != null && (!refused || inWebPage(f)) && android.text.TextUtils.equals(app, f.getPackageName())) n = f;
        }
    }

    /** A text field, or anything else that says it takes a paste; a browser's outer frame is neither. */
    private static boolean takesPaste(AccessibilityNodeInfo n) {
        return n.isEditable() || offers(n, AccessibilityNodeInfo.ACTION_PASTE);
    }

    /** A wait that ends at once when the user pauses Thumbwire. */
    private static void nap(long ms) throws InterruptedException {
        dev.phonebridge.app.bridge.Device.sleep(ms);
    }

    /** The field with the cursor in this app, also when another app is in front. */
    private AccessibilityNodeInfo focusedIn(String app) {
        AccessibilityNodeInfo f = focusedInput();
        if (f == null || app.contentEquals(f.getPackageName() == null ? "" : f.getPackageName())) return f;
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            AccessibilityNodeInfo r = w.getRoot();
            if (r == null || r.getPackageName() == null || !app.contentEquals(r.getPackageName())) continue;
            f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null) return f;
        }
        return null;
    }

    private AccessibilityNodeInfo focusedInput() {
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        AccessibilityNodeInfo f = root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f != null) return f;
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            AccessibilityNodeInfo r = w.getRoot();
            if (r == null) continue;
            f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null) return f;
        }
        return null;
    }

    /**
     * Types into the focused field. mode "replace" (what the app sends by default) swaps the field's
     * content for the text; "append" adds the text after what the field holds. A placeholder such
     * as "Message" or "Search" is never kept, even when the app reports it as the field's text.
     */
    private JSONObject type(JSONObject b) throws Exception {
        AccessibilityNodeInfo[] into = new AccessibilityNodeInfo[1];
        JSONObject r = type(b, into);
        // Enter afterwards goes to this app only.
        if (into[0] != null && into[0].getPackageName() != null) r.put("app", into[0].getPackageName().toString());
        return r;
    }

    private JSONObject type(JSONObject b, AccessibilityNodeInfo[] into) throws Exception {
        String text = b.optString("text", "");
        boolean replace = "replace".equals(b.optString("mode", "append"));
        // With the target field's bounds, type into that field itself: focus it, and use it even if
        // the app is slow to report it focused. Relying on whatever had input focus failed when the
        // box hadn't been tapped yet, or when a web page reported focus a moment after the tap.
        AccessibilityNodeInfo n = null;
        JSONArray tb = b.optJSONArray("bounds");
        if (tb != null && tb.length() == 4)
            n = focusTarget(new Rect(tb.getInt(0), tb.getInt(1), tb.getInt(2), tb.getInt(3)));
        if (n == null) n = waitFocusedInput(1000);
        if (n == null) return new JSONObject().put("ok", false).put("error", "no focused text field");
        into[0] = n;
        CharSequence cur = n.getText();
        String existing = cur == null ? "" : cur.toString();
        boolean placeholder = !replace && isPlaceholder(n, existing, true);
        if (placeholder) existing = "";
        String next = replace ? text : existing + text;
        if (!text.isEmpty() && n.isEditable() && !n.isPassword() && isKeyCatcher(n)) return typeOnce(n, text, replace);
        boolean accepted = n.isEditable() && act(n, AccessibilityNodeInfo.ACTION_SET_TEXT, ThumbwireA11yService.textArgs(next));
        if (accepted) {
            if (text.isEmpty() || n.isPassword()) {
                select(n, next.length(), next.length());
                return new JSONObject().put("ok", true).put("method", "accessibility set-text")
                        .put("placeholder_ignored", placeholder);
            }
            // Many fields (Jetpack Compose, web pages, React Native) show the new text a frame or
            // more after set-text. Reading it back at once used to see the old text, decide set-text
            // had failed and paste the text again next to the first copy. Wait for it to show.
            AccessibilityNodeInfo now = settle(n, next, 1200, true);
            if (now != null) n = now;
            if (now != null && TextMatch.shows(shown(n), next, true)) {
                select(n, next.length(), next.length());
                return new JSONObject().put("ok", true).put("method", "accessibility set-text")
                        .put("placeholder_ignored", placeholder);
            }
        }
        // The field ignored set-text (some web, React Native and custom fields): select, then paste.
        // Read the field again first: what it holds now, not what it held before set-text, decides
        // what to select, and if the text has shown up after all, pasting would add a second copy.
        AccessibilityNodeInfo same = fresh(n, next);
        // The app took the text and went on by itself (many do after the last digit of a code). The
        // text must not be pasted into whatever field the next page has.
        if (same == null) return accepted
                ? new JSONObject().put("ok", true).put("method", "accessibility set-text").put("went_on", true)
                        .put("placeholder_ignored", placeholder)
                : new JSONObject().put("ok", false).put("error", "the field went away as it was filled; read the screen before typing again");
        n = same;
        String now = fieldText(n);
        if (!text.isEmpty() && TextMatch.shows(shown(n), next, accepted)) {
            select(n, now.length(), now.length());
            return new JSONObject().put("ok", true).put("method", "accessibility set-text")
                    .put("placeholder_ignored", placeholder);
        }
        // A box with a limit (a six-digit code, a short name) keeps what fits. Pasting the whole text over
        // that can't put in more, and in a box for digits it wiped what was there.
        int max = n.getMaxTextLength();
        if (accepted && !now.isEmpty() && next.length() > now.length() && next.startsWith(now)
                && (!now.equals(existing) || max > 0 && now.length() >= max))
            return new JSONObject().put("ok", true).put("method", "accessibility set-text").put("fits", now.length()).put("of", next.length())
                    .put("placeholder_ignored", placeholder);
        if (!text.isEmpty() && !comesInFront(n)) return nothingPasted(AWAY);
        if (replace) {
            if (!now.isEmpty()) select(n, 0, now.length());
            if (text.isEmpty()) {
                act(n, AccessibilityNodeInfo.ACTION_CUT);
                return new JSONObject().put("ok", true).put("method", "select-all + cut");
            }
        } else if (!now.isEmpty()) {
            select(n, now.length(), now.length());
        }
        int how = paste(n, text);
        if (how == AWAY || how == NO_CLIP) return nothingPasted(how);
        boolean pasted = how != REFUSED;
        // Some apps paste but report failure; counting that as a failure made the bridge type again.
        AccessibilityNodeInfo after = settle(n, next, 400, true);
        boolean shows = after != null && TextMatch.shows(shown(after), next, true);
        boolean ok = pasted || shows;
        // Gone with the field: the app went on by itself, and Enter would press something on the next page.
        return new JSONObject().put("ok", ok).put("method", "clipboard paste").put("went_on", ok && after == null)
                .put("unseen", ok && !shows && after != null && (how == UNSURE || !n.isPassword()))
                .put("error", ok ? JSONObject.NULL : "the field refused both set-text and paste");
    }

    /**
     * For a web page's key catcher (see KeyCatcher): pressed as keys where Android lets Thumbwire, else
     * one paste, and nothing else. The page takes the text and usually empties the box, so what the box
     * shows afterwards proves nothing either way; typing again on that basis would put the text in twice.
     */
    private JSONObject typeOnce(AccessibilityNodeInfo n, String text, boolean replace) throws Exception {
        if (!comesInFront(n)) return nothingPasted(AWAY);
        JSONObject r = pressKeys(n, text, replace);
        return r != null ? r : pasteOnce(n, text, replace);
    }

    /** How long Android gets to open its line to the box after the cursor went there. */
    static final long LINE_MS = 600;

    /** The text as key presses; null when nothing was pressed and it has to be pasted. */
    private JSONObject pressKeys(AccessibilityNodeInfo n, String text, boolean replace) throws Exception {
        KeyLine line = svc.keyLine();
        List<android.view.KeyEvent[]> keys = line == null || n.getPackageName() == null ? null : line.keysFor(text);
        if (keys == null) return null;
        String app = n.getPackageName().toString();
        for (long end = System.currentTimeMillis() + LINE_MS; !app.equals(line.app()); nap(50))
            if (System.currentTimeMillis() >= end) return null;
        // The line goes to the box with the cursor, so that has to be this one.
        svc.forgetScreen();
        if (!n.refresh() || !n.isFocused() || Boolean.FALSE.equals(svc.inFront(n))) return null;
        int len = fieldText(n).length();
        if (len > 0) select(n, replace ? 0 : len, len);
        int turns = line.turns();
        if (!line.caughtUp() || line.turns() != turns || !app.equals(line.app())) return null;
        boolean all = true;
        for (int i = 0; i < keys.size() && all; i++) {
            Step step = Step.begin("key");
            for (android.view.KeyEvent k : keys.get(i)) line.send(k);
            step.done();
            // One character at a time: what Android already has can't be called back, so a pause leaves one at most.
            // And when the cursor went elsewhere, or the page stopped answering, the rest isn't sent after it.
            all = taken(line, turns);
        }
        if (!all) android.util.Log.i(ThumbwireA11yService.TAG, "keys: the page didn't take them all, so no Enter; the cursor " + (line.turns() == turns ? "stayed" : "moved"));
        return new JSONObject().put("ok", true).put("unseen", !all)
                .put("method", "keys (this web page handles typing itself, as a terminal does: check on the screen that the text arrived)");
    }

    /** Whether the page has the last key, with the cursor still in the same box. One missed answer is asked for again: that sends nothing. */
    private static boolean taken(KeyLine line, int turns) throws InterruptedException {
        if (line.turns() != turns) return false;
        boolean yes = line.caughtUp();
        if (!yes && line.turns() == turns) {
            nap(50);
            yes = line.caughtUp();
        }
        return yes && line.turns() == turns;
    }

    private JSONObject pasteOnce(AccessibilityNodeInfo n, String text, boolean replace) throws Exception {
        // The page's own yes is no proof: now and then it pastes nothing, or late, also alone on the
        // screen. So only a sign that the text is there counts, every time. Text that is only gaps leaves none.
        Arrival arrival = Arrival.plain(text).isEmpty() ? null : new Arrival(n, text, pageOf(n));
        if (!comesInFront(n)) return nothingPasted(AWAY); // reading the page took a moment
        int len = fieldText(n).length();
        if (len > 0) select(n, replace ? 0 : len, len);
        int how = paste(n, text);
        if (how == AWAY || how == NO_CLIP) return nothingPasted(how);
        boolean ok = how != REFUSED;
        return new JSONObject().put("ok", ok).put("unseen", ok && !(how == PASTED && arrival != null && arrives(arrival)))
                .put("method", "paste (this web page handles typing itself, as a terminal does: check on the screen that the text arrived)")
                .put("error", ok ? JSONObject.NULL : "the web page didn't confirm the paste; check the screen before typing again");
    }

    /** How long a paste may take to show. */
    static final long ARRIVES_MS = 2000;

    /** Waits for the text to show up in the page; false when it doesn't. */
    private boolean arrives(Arrival a) throws InterruptedException {
        long end = System.currentTimeMillis() + ARRIVES_MS;
        while (true) {
            svc.forgetScreen();
            if (a.seen()) return true;
            if (System.currentTimeMillis() >= end) {
                android.util.Log.i(ThumbwireA11yService.TAG, "paste: no sign of the text in the page after " + ARRIVES_MS + " ms, so no Enter; the focus last moved at " + svc.focusMovedAt);
                return false;
            }
            nap(150);
        }
    }

    /** The web page this box is in: the highest item above it that still belongs to the page. */
    private static AccessibilityNodeInfo pageOf(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo top = n;
        for (int i = 0; i < 60; i++) {
            AccessibilityNodeInfo p = top.getParent();
            if (p == null) break;
            top = p;
            if (p.getClassName() != null && "android.webkit.WebView".contentEquals(p.getClassName())) break;
        }
        return top;
    }

    private boolean isKeyCatcher(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        // Cheap checks first: most fields are neither tiny nor named like one.
        if (!KeyCatcher.is(true, r.width(), r.height(), svc.density(), n.getContentDescription(), n.getHintText())) return false;
        return inWebPage(n);
    }

    private static boolean inWebPage(AccessibilityNodeInfo n) {
        android.os.Bundle x = n.getExtras();
        if (x != null && x.containsKey("AccessibilityNodeInfo.chromeRole")) return true;
        AccessibilityNodeInfo p = n;
        for (int i = 0; i < 60 && p != null; i++, p = p.getParent())
            if (p.getClassName() != null && "android.webkit.WebView".contentEquals(p.getClassName())) return true;
        return false;
    }

    /** The focused field, waiting up to maxMs for one: after a tap, focus can show up a moment later. */
    private AccessibilityNodeInfo waitFocusedInput(long maxMs) throws InterruptedException {
        long end = System.currentTimeMillis() + maxMs;
        long pause = 50;
        while (true) {
            AccessibilityNodeInfo f = focusedInput();
            if (f != null || System.currentTimeMillis() >= end) return f;
            nap(pause);
            pause = Math.min(pause * 2, 200);
        }
    }

    /**
     * The editable field at these screen bounds, given input focus if it hasn't got it: ACTION_FOCUS
     * first, then a click (web fields often take focus only on a click). Returns the field even if it
     * never reports focus, since set-text on the field itself works without it. Null if none matches.
     */
    private AccessibilityNodeInfo focusTarget(Rect want) throws InterruptedException {
        AccessibilityNodeInfo t = editableAt(want);
        if (t == null) return null;
        if (t.isFocused()) return t;
        int[] tries = {AccessibilityNodeInfo.ACTION_FOCUS, AccessibilityNodeInfo.ACTION_CLICK};
        for (int action : tries) {
            act(t, action);
            long end = System.currentTimeMillis() + 800;
            long pause = 50;
            while (System.currentTimeMillis() < end) {
                nap(pause);
                pause = Math.min(pause * 2, 200);
                if (t.refresh() && t.isFocused()) return t;
                AccessibilityNodeInfo f = focusedInput();
                if (f != null && sameBounds(f, want)) return f;
            }
        }
        return t;
    }

    /** The editable node whose bounds equal want, else the smallest one holding want's centre. */
    private AccessibilityNodeInfo editableAt(Rect want) {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        AccessibilityNodeInfo active = svc.getRootInActiveWindow();
        if (active != null) roots.add(active);
        List<AccessibilityWindowInfo> wins = svc.getWindows();
        if (wins != null) for (AccessibilityWindowInfo w : wins) {
            AccessibilityNodeInfo r = w.getRoot();
            if (r != null) roots.add(r);
        }
        AccessibilityNodeInfo best = null;
        long bestArea = Long.MAX_VALUE;
        Rect r = new Rect();
        int visited = 0;
        for (AccessibilityNodeInfo root : roots) {
            List<AccessibilityNodeInfo> queue = new ArrayList<>();
            queue.add(root);
            for (int i = 0; i < queue.size() && visited < 4000; i++, visited++) {
                AccessibilityNodeInfo n = queue.get(i);
                if (n.isEditable()) {
                    n.getBoundsInScreen(r);
                    if (r.equals(want)) return n;
                    long area = (long) r.width() * r.height();
                    if (r.contains(want.centerX(), want.centerY()) && area < bestArea) { best = n; bestArea = area; }
                }
                for (int c = 0; c < n.getChildCount(); c++) {
                    AccessibilityNodeInfo k = n.getChild(c);
                    if (k != null) queue.add(k);
                }
            }
        }
        return best;
    }

    private static boolean sameBounds(AccessibilityNodeInfo n, Rect want) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r.equals(want);
    }

    /** The field's text, or "" when what it reports is only a placeholder ("Message", "Search"). */
    private static String fieldText(AccessibilityNodeInfo n) {
        CharSequence cs = n.getText();
        if (cs == null || isPlaceholder(n, cs, false)) return "";
        return cs.toString();
    }

    /**
     * The text the field shows, for checking what was typed. Unlike fieldText, text equal to the
     * hint counts: typing "Search" into a field whose hint is "Search" must not look like nothing.
     */
    private static String shown(AccessibilityNodeInfo n) {
        CharSequence cs = n.getText();
        return cs == null || n.isShowingHintText() ? "" : cs.toString();
    }

    /**
     * The node re-read from the app. When the app drew the field again, the focused field, but only
     * if it is that same field; null when the field is gone and the focus is somewhere else.
     * want: the text the field is getting.
     */
    private AccessibilityNodeInfo fresh(AccessibilityNodeInfo n, String want) {
        if (n.refresh()) return n;
        AccessibilityNodeInfo f = focusedInput();
        return f != null && sameField(n, f, want) ? f : null;
    }

    /**
     * Whether b, on the screen now, is the field a was: same window, place, kind and name, and the
     * same hint or already the wanted text (some fields drop their hint once they hold text).
     */
    private static boolean sameField(AccessibilityNodeInfo a, AccessibilityNodeInfo b, String want) {
        Rect r = new Rect();
        a.getBoundsInScreen(r);
        return a.getWindowId() == b.getWindowId() && sameBounds(b, r) && b.isEditable() == a.isEditable()
                && same(a.getClassName(), b.getClassName()) && same(a.getViewIdResourceName(), b.getViewIdResourceName())
                && (same(a.getHintText(), b.getHintText()) || !want.isEmpty() && TextMatch.shows(shown(b), want, true));
    }

    private static boolean same(CharSequence a, CharSequence b) {
        return (a == null ? "" : a.toString()).equals(b == null ? "" : b.toString());
    }

    /** Re-reads the field until it shows want, for up to maxMs; returns the freshest node, or null when the field is gone. */
    private AccessibilityNodeInfo settle(AccessibilityNodeInfo n, String want, long maxMs, boolean loose) throws InterruptedException {
        long end = System.currentTimeMillis() + maxMs;
        long pause = 50;
        while (true) {
            AccessibilityNodeInfo now = fresh(n, want);
            if (now != null) n = now;
            if (now != null && TextMatch.shows(shown(now), want, loose) || System.currentTimeMillis() >= end) return now;
            nap(pause);
            pause = Math.min(pause * 2, 200);
        }
    }

    /**
     * Whether the text a field reports is a placeholder ("Message", "Search") rather than its content.
     * Android flags most placeholders, but some apps report them as plain text. So it also counts as a
     * placeholder when it equals the field's hint; when an Android text field reports text but offers
     * no cursor (they offer one whenever they hold text); or, with probe=true, when the cursor can't be
     * put after the text because the field is really empty. The probe moves the cursor.
     */
    static boolean isPlaceholder(AccessibilityNodeInfo n, CharSequence reported, boolean probe) {
        if (reported == null || reported.length() == 0) return false;
        if (n.isShowingHintText()) return true;
        CharSequence hint = n.getHintText();
        if (hint != null && hint.toString().equals(reported.toString())) return true;
        if (!n.isEditable()) return false;
        java.util.List<AccessibilityNodeInfo.AccessibilityAction> actions = n.getActionList();
        boolean canSelect = actions != null && actions.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION);
        if (!canSelect) {
            String cls = n.getClassName() == null ? "" : n.getClassName().toString();
            boolean androidTextField = cls.startsWith("android.widget.")
                    && (cls.endsWith("EditText") || cls.endsWith("AutoCompleteTextView"));
            return androidTextField && n.getTextSelectionStart() < 0;
        }
        if (!probe || n.getTextSelectionStart() > 0 || n.getTextSelectionEnd() > 0) return false;
        if (!select(n, reported.length(), reported.length())) return true;
        n.refresh();
        int s = n.getTextSelectionStart();
        return s >= 0 && s < reported.length();
    }

    private static boolean select(AccessibilityNodeInfo n, int start, int end) {
        Bundle sel = new Bundle();
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
        sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end);
        return act(n, AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
    }

    // ------------------------------------------------------------------ gestures / global

    private JSONObject gesture(JSONObject b) throws Exception {
        JSONArray strokes = b.getJSONArray("strokes");
        GestureDescription.Builder g = new GestureDescription.Builder();
        long end = 0;
        int max = Math.min(strokes.length(), GestureDescription.getMaxStrokeCount());
        for (int i = 0; i < max; i++) {
            JSONObject s = strokes.getJSONObject(i);
            long start = Math.max(0, s.optLong("start", 0));
            long dur = Math.max(1, Math.min(s.optLong("duration", 100), GestureDescription.getMaxGestureDuration()));
            g.addStroke(new GestureDescription.StrokeDescription(ThumbwireA11yService.pathOf(s.getJSONArray("points")), start, dur));
            end = Math.max(end, start + dur);
        }
        String outcome = svc.runGesture(g.build(), end + 4000);
        return new JSONObject().put("ok", outcome.equals("completed")).put("outcome", outcome);
    }

    private JSONObject global(JSONObject b) throws JSONException {
        String a = b.optString("action");
        int code;
        switch (a) {
            case "back": code = AccessibilityService.GLOBAL_ACTION_BACK; break;
            case "home": code = AccessibilityService.GLOBAL_ACTION_HOME; break;
            case "recents": code = AccessibilityService.GLOBAL_ACTION_RECENTS; break;
            case "notifications": code = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick_settings": code = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS; break;
            case "power_dialog": code = AccessibilityService.GLOBAL_ACTION_POWER_DIALOG; break;
            case "lock_screen": code = AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN; break;
            case "screenshot": code = AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT; break;
            case "split_screen": code = AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN; break;
            default: return new JSONObject().put("ok", false).put("error", "unknown global action " + a);
        }
        return new JSONObject().put("ok", perform(code));
    }

    /** A global action; Android's own screenshot is taken without Thumbwire's status line too, since Claude can open the file. */
    private boolean perform(int code) {
        boolean picture = code == AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT;
        try {
            if (picture) svc.strip.blank();
            Step step = Step.begin("system key");
            boolean done = svc.performGlobalAction(code);
            step.done();
            return done;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (picture) svc.strip.unblank(1500);
        }
    }

    private Call.Response screenshot(Call.Request r) throws Exception {
        int max = Integer.parseInt(r.param("max", "1280"));
        int q = Integer.parseInt(r.param("q", "70"));
        JSONObject meta = new JSONObject();
        byte[] jpg = svc.screenshot(max, q, meta);
        Call.Response resp = new Call.Response();
        resp.type = "image/jpeg";
        resp.body = jpg;
        resp.headers.put("X-Scale", String.valueOf(meta.getDouble("scale")));
        resp.headers.put("X-Width", String.valueOf(meta.getInt("width")));
        resp.headers.put("X-Height", String.valueOf(meta.getInt("height")));
        resp.headers.put("X-Device-Width", String.valueOf(meta.getInt("device_width")));
        resp.headers.put("X-Device-Height", String.valueOf(meta.getInt("device_height")));
        resp.headers.put("X-Blank", meta.getBoolean("blank") ? "1" : "0");
        return resp;
    }

    // ------------------------------------------------------------------ intents

    /** Start an activity with this app's permissions. */
    private JSONObject startIntent(JSONObject b) throws Exception {
        Intent i = dev.phonebridge.app.bridge.Intents.forActivity(dev.phonebridge.app.bridge.Intents.build(b), b);
        List<Integer> open = new java.util.ArrayList<>();
        for (AccessibilityWindowInfo w : svc.getWindows()) open.add(w.getId());
        svc.owners.launched(targetPackage(i), settingsPackage(), open, System.currentTimeMillis());
        Step step = Step.begin("open");
        svc.startActivity(i);
        step.done();
        return new JSONObject().put("ok", true);
    }

    /** The phone's Settings app as Android resolves it (some phone makers use their own), or null. */
    private String settingsPackage() {
        return targetPackage(new Intent(android.provider.Settings.ACTION_SETTINGS));
    }

    /** The app an activity intent opens, or null when Android would show a chooser or nothing handles it. */
    private String targetPackage(Intent i) {
        if (i.getComponent() != null) return i.getComponent().getPackageName();
        if (i.getPackage() != null) return i.getPackage();
        try {
            ResolveInfo ri = svc.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri == null || ri.activityInfo == null) return null;
            String p = ri.activityInfo.packageName;
            return "android".equals(p) ? null : p;   // "android" is the chooser
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ apps

    private JSONObject apps() throws JSONException {
        PackageManager pm = svc.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
        JSONArray arr = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : list) {
            String pkg = ri.activityInfo.packageName;
            if (!seen.add(pkg)) continue;
            JSONObject o = new JSONObject();
            o.put("package", pkg);
            o.put("label", String.valueOf(ri.activityInfo.applicationInfo.loadLabel(pm)));
            o.put("activity", ri.activityInfo.name);
            o.put("system", (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
            arr.put(o);
        }
        return new JSONObject().put("apps", arr);
    }

    // ------------------------------------------------------------------ notifications

    private static String cs(Bundle e, String k) {
        CharSequence v = e.getCharSequence(k);
        return v == null ? null : v.toString();
    }

    private JSONObject notifications() throws JSONException {
        NotifListener l = NotifListener.instance;
        if (l == null) return new JSONObject().put("ok", false).put("error", "notification access not granted");
        JSONArray arr = new JSONArray();
        StatusBarNotification[] list = l.getActiveNotifications();
        if (list != null) {
            for (StatusBarNotification sbn : list) {
                Notification n = sbn.getNotification();
                Bundle e = n.extras;
                JSONObject o = new JSONObject();
                o.put("key", sbn.getKey());
                o.put("package", sbn.getPackageName());
                o.put("post_time", sbn.getPostTime());
                o.put("ongoing", (n.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE)) != 0);
                o.put("clearable", sbn.isClearable());
                o.put("group_summary", (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0);
                if (n.category != null) o.put("category", n.category);
                if (n.when > 0) o.put("when", n.when);
                CharSequence[] lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                if (lines != null) {
                    JSONArray la = new JSONArray();
                    for (CharSequence line : lines) if (line != null) la.put(line.toString());
                    o.put("lines", la);
                }
                o.put("title", cs(e, Notification.EXTRA_TITLE));
                o.put("text", cs(e, Notification.EXTRA_TEXT));
                o.put("big_text", cs(e, Notification.EXTRA_BIG_TEXT));
                o.put("sub_text", cs(e, Notification.EXTRA_SUB_TEXT));
                o.put("conversation", cs(e, Notification.EXTRA_CONVERSATION_TITLE));
                Parcelable[] msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES);
                if (msgs != null) {
                    JSONArray ma = new JSONArray();
                    for (Parcelable p : msgs) {
                        if (p instanceof Bundle) {
                            Bundle mb = (Bundle) p;
                            JSONObject m = new JSONObject();
                            m.put("sender", cs(mb, "sender"));
                            m.put("text", cs(mb, "text"));
                            m.put("time", mb.getLong("time"));
                            ma.put(m);
                        }
                    }
                    o.put("messages", ma);
                }
                JSONArray actions = new JSONArray();
                if (n.actions != null) {
                    for (int i = 0; i < n.actions.length; i++) {
                        Notification.Action a = n.actions[i];
                        RemoteInput[] ri = a.getRemoteInputs();
                        actions.put(new JSONObject().put("index", i).put("title", String.valueOf(a.title))
                                .put("reply", ri != null && ri.length > 0));
                    }
                }
                o.put("actions", actions);
                arr.put(o);
            }
        }
        return new JSONObject().put("ok", true).put("notifications", arr);
    }

    private android.content.Context ctx(NotifListener l) {
        return svc != null ? svc : l;
    }

    private static String appLabel(android.content.Context c, String pkg) {
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) {
            return "the notification";
        }
    }

    private static Bundle balOptions() {
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions opts = ActivityOptions.makeBasic();
            // Android 16+ ignores ALLOWED for a sender without a visible window, even one holding "Display over
            // other apps"; ALLOW_ALWAYS (3, API 36) passes that permission on. Tested on Android 17.
            opts.setPendingIntentBackgroundActivityStartMode(Build.VERSION.SDK_INT >= 36 ? 3
                    : ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            return opts.toBundle();
        }
        return null;
    }

    private JSONObject notificationAction(JSONObject b) throws Exception {
        NotifListener l = NotifListener.instance;
        if (l == null) return new JSONObject().put("ok", false).put("error", "notification access not granted");
        String key = b.getString("key");
        String action = b.optString("action", "open");
        StatusBarNotification target = null;
        StatusBarNotification[] list = l.getActiveNotifications();
        if (list != null) for (StatusBarNotification s : list) if (key.equals(s.getKey())) target = s;
        if (target == null) return new JSONObject().put("ok", false).put("error", "notification not found (already gone?)");
        Notification n = target.getNotification();
        Step step = Step.begin("notification");
        try {
            return onNotification(l, key, action, target, n, b);
        } finally {
            step.done();
        }
    }

    private JSONObject onNotification(NotifListener l, String key, String action, StatusBarNotification target, Notification n, JSONObject b)
            throws Exception {
        switch (action) {
            case "dismiss":
                l.cancelNotification(key);
                return new JSONObject().put("ok", true);
            case "snooze":
                l.snoozeNotification(key, Math.max(1, b.optLong("minutes", 60)) * 60000L);
                return new JSONObject().put("ok", true);
            case "open":
                if (n.contentIntent == null) return new JSONObject().put("ok", false).put("error", "it has nothing to open");
                if (svc != null) {
                    n.contentIntent.send(ctx(l), 0, null, null, null, null, balOptions());
                    return new JSONObject().put("ok", true);
                }
                // No accessibility service: open it if Android allows, else a notice the user taps.
                return new JSONObject().put("ok", true).put("opened", dev.phonebridge.app.Notify.send(ctx(l), n.contentIntent,
                        balOptions(), appLabel(ctx(l), target.getPackageName())).name());
            case "press": {
                int idx = b.optInt("index", -1);
                if (n.actions == null || idx < 0 || idx >= n.actions.length)
                    return new JSONObject().put("ok", false).put("error", "no button with that index");
                n.actions[idx].actionIntent.send(ctx(l), 0, null, null, null, null, balOptions());
                return new JSONObject().put("ok", true).put("pressed", String.valueOf(n.actions[idx].title));
            }
            case "reply": {
                String text = b.optString("text", "");
                if (n.actions != null) {
                    for (Notification.Action a : n.actions) {
                        RemoteInput[] ris = a.getRemoteInputs();
                        if (ris == null || ris.length == 0) continue;
                        Intent fill = new Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                        Bundle results = new Bundle();
                        for (RemoteInput ri : ris) results.putCharSequence(ri.getResultKey(), text);
                        RemoteInput.addResultsToIntent(ris, fill, results);
                        a.actionIntent.send(ctx(l), 0, fill, null, null, null, balOptions());
                        return new JSONObject().put("ok", true).put("via", String.valueOf(a.title));
                    }
                }
                return new JSONObject().put("ok", false).put("error", "this notification has no reply box");
            }
            default:
                return new JSONObject().put("ok", false).put("error", "unknown action " + action);
        }
    }

    static final PendingIntent.OnFinished NO_CALLBACK = null;
}
