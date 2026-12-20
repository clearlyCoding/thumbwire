package dev.phonebridge.app.a11y;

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
            case "GET /tree": return ok(tree());
            case "POST /action": return ok(nodeAction(body));
            case "POST /type": return ok(type(body));
            case "POST /gesture": return ok(gesture(body));
            case "POST /global": return ok(global(body));
            case "GET /screenshot": return screenshot(r);
            case "POST /clipboard":
                svc.setClipboard(body.optString("text", ""));
                return ok(new JSONObject().put("ok", true));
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

    // ------------------------------------------------------------------ tree

    private JSONObject tree() throws JSONException {
        JSONObject out = new JSONObject();
        JSONArray wins = new JSONArray();
        List<AccessibilityWindowInfo> windows = svc.getWindows();
        int[] budget = {MAX_NODES};
        for (AccessibilityWindowInfo w : windows) {
            JSONObject wo = new JSONObject();
            Rect b = new Rect();
            w.getBoundsInScreen(b);
            wo.put("id", w.getId());
            wo.put("title", w.getTitle() == null ? "" : w.getTitle().toString());
            wo.put("type", ThumbwireA11yService.windowType(w.getType()));
            wo.put("bounds", bounds(b));
            wo.put("active", w.isActive());
            wo.put("focused", w.isFocused());
            wo.put("layer", w.getLayer());
            AccessibilityNodeInfo root = w.getRoot();
            if (root != null) {
                wo.put("root", node(root, w.getId() + ":", 0, budget));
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
        o.put("text", text == null || hintShowing ? "" : text.toString());
        o.put("content-desc", n.getContentDescription() == null ? "" : n.getContentDescription().toString());
        o.put("resource-id", n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName());
        o.put("package", n.getPackageName() == null ? "" : n.getPackageName().toString());
        if (n.getHintText() != null) o.put("hint", n.getHintText().toString());
        else if (hintShowing && text != null) o.put("hint", text.toString());
        o.put("bounds", bounds(b));
        o.put("clickable", n.isClickable());
        o.put("long-clickable", n.isLongClickable());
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

    private JSONObject nodeAction(JSONObject b) throws JSONException {
        AccessibilityNodeInfo n = resolve(b.getString("node"));
        if (n == null) return new JSONObject().put("ok", false).put("error", "element not found (screen changed?)");
        String action = b.optString("action", "click");
        boolean ok;
        switch (action) {
            case "click": ok = clickable(n).performAction(AccessibilityNodeInfo.ACTION_CLICK); break;
            case "long_click": ok = clickable(n).performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK); break;
            case "focus": ok = n.performAction(AccessibilityNodeInfo.ACTION_FOCUS); break;
            case "scroll_forward": ok = n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); break;
            case "scroll_backward": ok = n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD); break;
            case "show_on_screen": ok = n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId()); break;
            case "set_text": ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
                    ThumbwireA11yService.textArgs(b.optString("text", ""))); break;
            case "clear": ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, ThumbwireA11yService.textArgs("")); break;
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
        String text = b.optString("text", "");
        boolean replace = "replace".equals(b.optString("mode", "append"));
        AccessibilityNodeInfo n = focusedInput();
        if (n == null) return new JSONObject().put("ok", false).put("error", "no focused text field");
        CharSequence cur = n.getText();
        String existing = cur == null ? "" : cur.toString();
        boolean placeholder = !replace && isPlaceholder(n, existing, true);
        if (placeholder) existing = "";
        String next = replace ? text : existing + text;
        if (n.isEditable() && n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, ThumbwireA11yService.textArgs(next))) {
            n.refresh();
            CharSequence after = n.getText();
            boolean applied = after != null && after.toString().contains(text);
            if (applied || text.isEmpty() || n.isPassword()) {
                select(n, next.length(), next.length());
                return new JSONObject().put("ok", true).put("method", "accessibility set-text")
                        .put("placeholder_ignored", placeholder);
            }
        }
        // The field ignored set-text (some web, React Native and custom fields): select, then paste.
        if (replace) {
            if (!existing.isEmpty()) select(n, 0, existing.length());
            if (text.isEmpty()) {
                n.performAction(AccessibilityNodeInfo.ACTION_CUT);
                return new JSONObject().put("ok", true).put("method", "select-all + cut");
            }
        } else if (!existing.isEmpty()) {
            select(n, existing.length(), existing.length());
        }
        svc.setClipboard(text);
        Thread.sleep(150);
        boolean pasted = n.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        return new JSONObject().put("ok", pasted).put("method", "clipboard paste")
                .put("error", pasted ? JSONObject.NULL : "the field refused both set-text and paste");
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
        return n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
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
        boolean ok = svc.runGesture(g.build(), end + 4000);
        return new JSONObject().put("ok", ok);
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
        return new JSONObject().put("ok", svc.performGlobalAction(code));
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

    /** Start an activity with this app's permissions (fallback when the adb shell lacks one). */
    private JSONObject startIntent(JSONObject b) throws Exception {
        Intent i = new Intent();
        if (b.has("action") && !b.isNull("action")) i.setAction(b.getString("action"));
        String data = b.has("data") && !b.isNull("data") ? b.getString("data") : null;
        String type = b.has("mime_type") && !b.isNull("mime_type") ? b.getString("mime_type") : null;
        if (data != null && type != null) i.setDataAndType(Uri.parse(data), type);
        else if (data != null) i.setData(Uri.parse(data));
        else if (type != null) i.setType(type);
        if (b.has("category") && !b.isNull("category")) i.addCategory(b.getString("category"));
        if (b.has("component") && !b.isNull("component")) {
            ComponentName cn = ComponentName.unflattenFromString(b.getString("component"));
            if (cn != null) i.setComponent(cn);
        } else if (b.has("package") && !b.isNull("package")) {
            i.setPackage(b.getString("package"));
        }
        JSONObject ex = b.optJSONObject("extras");
        if (ex != null) {
            JSONArray names = ex.names();
            for (int k = 0; names != null && k < names.length(); k++) {
                String key = names.getString(k);
                putExtra(i, key, ex.get(key));
            }
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        svc.startActivity(i);
        return new JSONObject().put("ok", true);
    }

    private static void putExtra(Intent i, String key, Object v) throws JSONException {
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
                    java.util.ArrayList<Integer> l = new java.util.ArrayList<>();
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
                java.util.ArrayList<Integer> l = new java.util.ArrayList<>();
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
                o.put("ongoing", sbn.isOngoing());
                o.put("clearable", sbn.isClearable());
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

    private static Bundle balOptions() {
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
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
        switch (action) {
            case "dismiss":
                l.cancelNotification(key);
                return new JSONObject().put("ok", true);
            case "open":
                if (n.contentIntent == null) return new JSONObject().put("ok", false).put("error", "it has nothing to open");
                n.contentIntent.send(svc, 0, null, null, null, null, balOptions());
                return new JSONObject().put("ok", true);
            case "press": {
                int idx = b.optInt("index", -1);
                if (n.actions == null || idx < 0 || idx >= n.actions.length)
                    return new JSONObject().put("ok", false).put("error", "no button with that index");
                n.actions[idx].actionIntent.send(svc, 0, null, null, null, null, balOptions());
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
                        a.actionIntent.send(svc, 0, fill, null, null, null, balOptions());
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
