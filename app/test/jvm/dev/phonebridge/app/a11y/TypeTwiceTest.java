package dev.phonebridge.app.a11y;

import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs Api.type() (the code behind type_text) on the JVM against fake text fields, including
 * fields that show set-text a moment later, as Jetpack Compose, web and React Native fields do.
 * Run: app/test/jvm/run.sh (it says what it needs).
 */
public class TypeTwiceTest {
    static String clip = "";

    /** A text field. delayMs: how long set-text takes to show. */
    static class FakeField extends AccessibilityNodeInfo {
        String text = "", pending = null;
        long due = 0, delayMs = 0;
        int selS = 0, selE = 0;
        boolean refuseSet = false, pasteReports = true;
        java.util.function.UnaryOperator<String> format = s -> s;
        int pastes = 0;
        // Focus: focused=false fields gain focus focusDelayMs after ACTION_FOCUS (or only after
        // ACTION_CLICK when clickOnly), or at focusAt (a tap that reports focus late), or never.
        boolean focused = true, clickOnly = false, neverFocus = false;
        long focusDelayMs = 0, focusAt = 0;
        android.graphics.Rect bounds = new android.graphics.Rect(0, 0, 100, 50);

        boolean focusedNow() {
            if (!focused && focusAt > 0 && System.currentTimeMillis() >= focusAt) focused = true;
            return focused;
        }
        @Override public boolean isFocused() { return focusedNow(); }
        @Override public void getBoundsInScreen(android.graphics.Rect r) { r.set(bounds); }
        @Override public int getChildCount() { return 0; }

        String visible() {
            if (pending != null && System.currentTimeMillis() >= due) { text = pending; pending = null; }
            return text;
        }
        @Override public CharSequence getText() { return visible(); }
        @Override public boolean refresh() { return true; }
        @Override public boolean isEditable() { return true; }
        @Override public boolean isPassword() { return false; }
        @Override public boolean isShowingHintText() { return false; }
        @Override public Bundle getExtras() { return null; }
        @Override public AccessibilityNodeInfo getParent() { return null; }
        @Override public CharSequence getHintText() { return "Message"; }
        @Override public CharSequence getClassName() { return "android.widget.EditText"; }
        @Override public int getTextSelectionStart() { return selS; }
        @Override public int getTextSelectionEnd() { return selE; }
        @Override public List<AccessibilityAction> getActionList() {
            List<AccessibilityAction> l = new ArrayList<>();
            l.add(AccessibilityAction.ACTION_SET_SELECTION);
            return l;
        }
        @Override public AccessibilityNodeInfo findFocus(int focus) { return focusedNow() ? this : null; }
        @Override public boolean performAction(int action) { return performAction(action, null); }
        @Override public boolean performAction(int action, Bundle a) {
            String cur = visible();
            int s = Math.max(0, Math.min(selS, cur.length())), e = Math.max(s, Math.min(selE, cur.length()));
            switch (action) {
                case ACTION_SET_TEXT: {
                    if (refuseSet) return false;
                    String v = format.apply(String.valueOf(a.getCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)));
                    if (delayMs == 0) { text = v; pending = null; } else { pending = v; due = System.currentTimeMillis() + delayMs; }
                    selS = selE = v.length();
                    return true;
                }
                case ACTION_SET_SELECTION:
                    selS = a.getInt(ACTION_ARGUMENT_SELECTION_START_INT);
                    selE = a.getInt(ACTION_ARGUMENT_SELECTION_END_INT);
                    return true;
                case ACTION_PASTE:
                    pastes++;
                    text = format.apply(cur.substring(0, s) + clip + cur.substring(e));
                    selS = selE = s + clip.length();
                    return pasteReports;
                case ACTION_FOCUS:
                case ACTION_CLICK:
                    if (neverFocus || (clickOnly && action == ACTION_FOCUS)) return false;
                    if (!focused && focusAt == 0) focusAt = System.currentTimeMillis() + Math.max(1, focusDelayMs);
                    return true;
                case ACTION_CUT:
                    text = cur.substring(0, s) + cur.substring(e);
                    selS = selE = s;
                    return true;
                default: return false;
            }
        }
    }

    /** A code box on a screen that goes on by itself: once it takes the text, the box is gone and next has the focus. */
    static class LeavingField extends FakeField {
        FakeRoot screen;
        FakeField next;
        boolean gone = false, answersNo = false;
        @Override public boolean refresh() { return !gone; }
        @Override public CharSequence getText() { return gone ? "" : super.getText(); } // what was read before it went
        @Override public boolean performAction(int action, Bundle a) {
            if (gone) return false;
            boolean took = super.performAction(action, a);
            if (action != ACTION_SET_TEXT || !took) return took;
            gone = true;
            screen.kids.clear();
            if (next != null) screen.kids.add(next);
            return !answersNo;
        }
    }

    /** The box goes away as it is filled: the next page's field must stay as it was, and nothing goes on the clipboard. */
    static void leaving(String name, LeavingField f, FakeField next, String text, boolean wantOk) throws Exception {
        f.screen = new FakeRoot(); f.screen.kids.add(f); f.next = next;
        f.bounds.set(900, 700, 1010, 830);
        clip = "what the user copied";
        String had = next == null ? "" : next.text;
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        FakeService svc = (FakeService) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, FakeService.class);
        svc.field = f.screen;
        Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
        type.setAccessible(true);
        JSONObject r = (JSONObject) type.invoke(new Api(svc), new JSONObject().put("text", text).put("mode", "replace")
                .put("bounds", new org.json.JSONArray().put(900).put(700).put(1010).put(830)));
        String now = next == null ? "" : next.visible();
        check(name, now.equals(had) && (next == null || next.pastes == 0) && clip.equals("what the user copied") && r.optBoolean("ok") == wantOk && r.optBoolean("went_on") == wantOk,
                "next page's field=\"" + now + "\" clipboard=\"" + clip + "\" ok=" + r.optBoolean("ok") + " went on=" + r.optBoolean("went_on") + " " + r.optString("error"));
    }

    /** A page that draws its box again when it gets text: the new box is the same field, and still needs the text. */
    static class RedrawnField extends LeavingField {
        @Override public boolean performAction(int action, Bundle a) {
            boolean took = super.performAction(action, a);
            if (action == ACTION_SET_TEXT) next.bounds.set(bounds);
            return took;
        }
    }

    /** A web page's box: Chrome marks its nodes with chromeRole. */
    static class WebField extends FakeField {
        final Bundle extras = new Bundle();
        CharSequence label = null;
        int setTexts = 0;
        WebField() { extras.putCharSequence("AccessibilityNodeInfo.chromeRole", "textField"); }
        @Override public Bundle getExtras() { return extras; }
        @Override public CharSequence getContentDescription() { return label; }
        @Override public CharSequence getHintText() { return null; }
        @Override public boolean performAction(int action, Bundle a) {
            if (action == ACTION_SET_TEXT) setTexts++;
            return super.performAction(action, a);
        }
    }

    /** xterm.js's box: set-text only changes the box; a paste goes to the terminal and empties the box. */
    static class TerminalField extends WebField {
        String terminal = "";
        boolean refusePaste = false;
        TerminalField() { bounds.set(443, 1265, 472, 1317); } // as seen on a real phone
        @Override public boolean performAction(int action, Bundle a) {
            if (action != ACTION_PASTE) return super.performAction(action, a);
            pastes++;
            if (refusePaste) return false;
            terminal += clip; text = ""; selS = selE = 0;
            return true;
        }
    }

    static void check(String name, boolean pass, String detail) {
        if (!pass) failures++;
        System.out.println((pass ? "PASS " : "FAIL ") + name + ": " + detail);
    }

    static JSONObject typeOnly(FakeField f, String mode, String text) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        FakeService svc = (FakeService) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, FakeService.class);
        svc.field = f;
        Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
        type.setAccessible(true);
        return (JSONObject) type.invoke(new Api(svc), new JSONObject().put("text", text).put("mode", mode));
    }

    static void terminal(String name, TerminalField t, String mode, String text, String want, boolean wantOk) throws Exception {
        JSONObject r = typeOnly(t, mode, text);
        check(name, t.terminal.equals(want) && r.optBoolean("ok") == wantOk && t.pastes == 1 && t.setTexts == 0,
                "terminal=\"" + t.terminal + "\" ok=" + r.optBoolean("ok") + " pastes=" + t.pastes + " set-texts=" + t.setTexts);
    }

    /** A screen holding several fields; input focus is whichever of them reports it. */
    static class FakeRoot extends AccessibilityNodeInfo {
        List<FakeField> kids = new ArrayList<>();
        @Override public int getChildCount() { return kids.size(); }
        @Override public AccessibilityNodeInfo getChild(int i) { return kids.get(i); }
        @Override public boolean isEditable() { return false; }
        @Override public boolean refresh() { return true; }
        @Override public void getBoundsInScreen(android.graphics.Rect r) { r.set(0, 0, 1080, 2400); }
        @Override public AccessibilityNodeInfo findFocus(int focus) {
            for (FakeField k : kids) if (k.focusedNow()) return k;
            return null;
        }
    }

    static class FakeService extends ThumbwireA11yService {
        AccessibilityNodeInfo field;
        @Override public AccessibilityNodeInfo getRootInActiveWindow() { return field; }
        @Override public List<android.view.accessibility.AccessibilityWindowInfo> getWindows() { return new ArrayList<>(); }
        @Override void setClipboard(String t) { clip = t; }
        @Override void forgetScreen() { if (field instanceof TerminalScreen) ((TerminalScreen) field).remembered = false; }
        @Override float density() { return 3f; }
    }

    /**
     * A box that takes Enter, or refuses it: the first refusals times, or always (-1). slowMs: how long
     * each answer takes. actsAndRefuses: does Enter but answers no, as some apps do.
     */
    static class EnterBox extends WebField {
        int asked = 0, enters = 0, refusals = 0;
        long slowMs = 0;
        boolean web = true, actsAndRefuses = false;
        String app = "com.android.chrome";
        @Override public Bundle getExtras() { return web ? extras : null; }
        @Override public CharSequence getPackageName() { return app; }
        @Override public boolean performAction(int action, Bundle a) {
            if (action != AccessibilityAction.ACTION_IME_ENTER.getId()) return super.performAction(action, a);
            asked++;
            if (slowMs > 0) try { Thread.sleep(slowMs); } catch (InterruptedException ignored) { }
            if (actsAndRefuses) { enters++; return false; }
            if (refusals != 0) { if (refusals > 0) refusals--; return false; }
            enters++;
            return true;
        }
    }

    /** Android hands out the box it remembers until it is told to forget; the page has a new one by then. */
    static class TerminalScreen extends FakeRoot {
        final EnterBox old = new EnterBox(), now;
        boolean remembered = true;
        TerminalScreen(EnterBox now) { this.now = now; old.refusals = -1; }
        @Override public AccessibilityNodeInfo findFocus(int focus) { return remembered ? old : now; }
    }

    static void enter(String name, AccessibilityNodeInfo screen, EnterBox box, int times, boolean wantOk, int wantEnters,
                      int wantAsked, String wantWhy) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        FakeService svc = (FakeService) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, FakeService.class);
        svc.field = screen;
        Method key = Api.class.getDeclaredMethod("key", JSONObject.class);
        key.setAccessible(true);
        long t0 = System.currentTimeMillis();
        JSONObject r = (JSONObject) key.invoke(new Api(svc), new JSONObject().put("key", "enter").put("times", times));
        long took = System.currentTimeMillis() - t0;
        String why = r.optString("error", "");
        check(name, r.optBoolean("ok") == wantOk && box.enters == wantEnters && (wantAsked < 0 || box.asked == wantAsked)
                        && why.contains(wantWhy) && took < 4000,
                "ok=" + r.optBoolean("ok") + " enters=" + box.enters + " asked=" + box.asked + " took=" + took + " ms " + why);
    }

    static int failures = 0;

    static void run(String name, FakeField f, String mode, String text, String want) throws Exception {
        run(name, f, f, null, mode, text, want, null, null);
    }

    /** Types with root as the screen and the target box's bounds (or none); other must keep otherWant. */
    static void run(String name, AccessibilityNodeInfo root, FakeField f, android.graphics.Rect bounds, String mode, String text,
                    String want, FakeField other, String otherWant) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        FakeService svc = (FakeService) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, FakeService.class);
        svc.field = root;
        Api api = new Api(svc);
        Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
        type.setAccessible(true);
        JSONObject req = new JSONObject().put("text", text).put("mode", mode);
        if (bounds != null) req.put("bounds", new org.json.JSONArray().put(bounds.left).put(bounds.top).put(bounds.right).put(bounds.bottom));
        JSONObject r = (JSONObject) type.invoke(api, req);
        Thread.sleep(Math.max(0, f.delayMs) + 50); // let anything still pending show
        String got = f.visible();
        boolean pass = got.equals(want) && r.optBoolean("ok") && (other == null || other.visible().equals(otherWant));
        if (!pass) failures++;
        System.out.println((pass ? "PASS " : "FAIL ") + name + ": field=\"" + got + "\" want=\"" + want + "\" ok=" + r.optBoolean("ok")
                + " method=" + r.optString("method") + " pastes=" + f.pastes + (other == null ? "" : " other box=\"" + other.visible() + "\""));
    }

    public static void main(String[] a) throws Exception {
        FakeField f;
        f = new FakeField(); run("plain field, empty", f, "replace", "hello", "hello");
        f = new FakeField(); f.delayMs = 120; run("slow field (Compose/web), empty", f, "replace", "hello", "hello");
        f = new FakeField(); f.delayMs = 120; f.text = "old draft"; run("slow field, replacing old text", f, "replace", "hello", "hello");
        f = new FakeField(); f.delayMs = 400; run("very slow field (400 ms)", f, "replace", "hello there", "hello there");
        f = new FakeField(); f.delayMs = 120; f.text = "Hi "; f.selS = f.selE = 3; run("slow field, append", f, "append", "there", "Hi there");
        f = new FakeField(); f.refuseSet = true; run("field refuses set-text (paste fallback)", f, "replace", "hello", "hello");
        f = new FakeField(); f.refuseSet = true; f.text = "hello world"; run("refuses set-text, already holds longer text", f, "replace", "hello", "hello");
        f = new FakeField(); f.refuseSet = true; f.pasteReports = false; run("paste works but reports failure", f, "replace", "hello", "hello");
        f = new FakeField(); f.format = s -> s.replaceAll("^(\\d{3})(\\d{3})(\\d{4})$", "($1) $2-$3");
        run("field that formats phone numbers", f, "replace", "5551234567", "(555) 123-4567");
        f = new FakeField(); f.format = String::trim; run("field that trims a trailing space", f, "replace", "hello ", "hello");
        f = new FakeField(); f.delayMs = 120; run("slow field, text equal to its hint", f, "replace", "Message", "Message");
        f = new FakeField(); f.delayMs = 150; run("slow web field, filling a 6-digit code (fill_masked)", f, "replace", "482913", "482913");
        // fill_masked into a box that hasn't been tapped: the bridge passes the box's bounds.
        FakeField a1, b1; FakeRoot root;
        a1 = new FakeField(); a1.bounds.set(0, 100, 1080, 200); a1.text = "jane@example.com";
        b1 = new FakeField(); b1.bounds.set(0, 300, 1080, 400); b1.focused = false; b1.focusDelayMs = 200; b1.delayMs = 120;
        root = new FakeRoot(); root.kids.add(a1); root.kids.add(b1);
        run("code box not tapped, another field focused", root, b1, new android.graphics.Rect(b1.bounds), "replace", "482913", "482913", a1, "jane@example.com");
        b1 = new FakeField(); b1.bounds.set(0, 300, 1080, 400); b1.focused = false; b1.focusDelayMs = 300; b1.clickOnly = true;
        root = new FakeRoot(); root.kids.add(b1);
        run("web code box that takes focus only on a click", root, b1, new android.graphics.Rect(b1.bounds), "replace", "482913", "482913", null, null);
        b1 = new FakeField(); b1.bounds.set(0, 300, 1080, 400); b1.focused = false; b1.neverFocus = true;
        root = new FakeRoot(); root.kids.add(b1);
        run("box that never reports focus but takes set-text", root, b1, new android.graphics.Rect(b1.bounds), "replace", "482913", "482913", null, null);
        b1 = new FakeField(); b1.bounds.set(0, 300, 1080, 400); b1.focused = false; b1.focusAt = System.currentTimeMillis() + 400;
        root = new FakeRoot(); root.kids.add(b1);
        run("no bounds, focus shows 400 ms after the tap", root, b1, null, "replace", "482913", "482913", null, null);
        // The page goes on by itself after the last digit: that digit must not land in the next page's field.
        FakeField nx;
        nx = new FakeField(); nx.bounds.set(40, 300, 1040, 420); leaving("last digit, then the next page's empty field", new LeavingField(), nx, "3", true);
        nx = new FakeField(); nx.text = "Jane"; nx.bounds.set(40, 300, 1040, 420); leaving("last digit, then the next page's filled field", new LeavingField(), nx, "3", true);
        nx = new FakeField(); nx.bounds.set(40, 300, 1040, 420); leaving("whole code in one box, then the next page", new LeavingField(), nx, "482913", true);
        nx = new FakeField() { @Override public CharSequence getHintText() { return "Name"; } };
        nx.bounds.set(900, 700, 1010, 830); leaving("the next page's field is in the very same place", new LeavingField(), nx, "3", true);
        leaving("last digit, then a page with no field", new LeavingField(), null, "3", true);
        LeavingField no = new LeavingField(); no.answersNo = true;
        nx = new FakeField(); nx.bounds.set(40, 300, 1040, 420); leaving("the box took it but answered no, then went", no, nx, "3", false);
        RedrawnField rd = new RedrawnField(); nx = new FakeField(); root = new FakeRoot(); root.kids.add(rd); rd.screen = root; rd.next = nx;
        rd.bounds.set(0, 300, 1080, 400);
        run("a box drawn again without its text still gets it", root, nx, new android.graphics.Rect(rd.bounds), "replace", "hello", "hello", null, null);
        rd = new RedrawnField(); root = new FakeRoot(); root.kids.add(rd); rd.screen = root; rd.next = nx = new FakeField() { @Override public CharSequence getHintText() { return null; } };
        nx.text = "hello"; rd.bounds.set(0, 300, 1080, 400);
        run("a box drawn again with its text and no hint isn't pasted into", root, nx, new android.graphics.Rect(rd.bounds), "replace", "hello", "hello", null, null);
        check("and not treated as gone", nx.pastes == 0, "pastes=" + nx.pastes);
        // Web terminals: the text has to reach the terminal, once, not just the hidden box.
        TerminalField t;
        t = new TerminalField(); terminal("web terminal, replace", t, "replace", "uptime", "uptime", true);
        t = new TerminalField(); terminal("web terminal, append", t, "append", "uptime", "uptime", true);
        t = new TerminalField(); t.text = "left over"; terminal("web terminal, box holds left-over text", t, "replace", "uptime", "uptime", true);
        t = new TerminalField(); t.bounds.set(0, 0, 900, 200); t.label = "Terminal input"; terminal("web terminal known by name", t, "replace", "ls", "ls", true);
        t = new TerminalField(); t.refusePaste = true; terminal("web terminal refuses the paste: says so, no false success", t, "replace", "ls", "", false);
        // Ordinary web boxes keep set-text, whatever their size on a normal page.
        WebField w;
        w = new WebField(); w.bounds.set(40, 300, 1040, 420); w.delayMs = 120; run("ordinary web box", w, "replace", "hello", "hello");
        check("ordinary web box isn't pasted into", w.pastes == 0 && w.setTexts == 1, "pastes=" + w.pastes + " set-texts=" + w.setTexts);
        w = new WebField(); w.bounds.set(40, 300, 160, 440); run("web box for one digit (40 dp)", w, "replace", "7", "7");
        check("one-digit web box isn't pasted into", w.pastes == 0 && w.setTexts == 1, "pastes=" + w.pastes + " set-texts=" + w.setTexts);
        // A tiny but ordinary web box (a picker's search box that grows as you type) still gets the text once.
        w = new WebField(); w.bounds.set(40, 300, 46, 360); w.text = "old"; run("tiny ordinary web box", w, "replace", "blue", "blue");
        w = new WebField(); w.bounds.set(40, 300, 46, 360); w.text = "light "; run("tiny ordinary web box, append", w, "append", "blue", "light blue");
        // The same tiny size outside a web page is a normal field.
        f = new FakeField(); f.bounds.set(443, 1265, 472, 1317); run("tiny native field", f, "replace", "hello", "hello");
        check("tiny native field isn't pasted into", f.pastes == 0, "pastes=" + f.pastes);
        // Enter: a web page's refusal is tried again on the box the page has now, and nothing is ever pressed twice.
        EnterBox b;
        b = new EnterBox(); enter("Enter in a web box", b, b, 1, true, 1, 1, "");
        b = new EnterBox(); b.refusals = 2; enter("Enter refused twice by a web page, then taken", b, b, 1, true, 1, 3, "");
        b = new EnterBox(); enter("Android remembers the terminal's old box", new TerminalScreen(b), b, 1, true, 1, 1, "");
        b = new EnterBox(); enter("Enter three times, starting on the old box", new TerminalScreen(b), b, 3, true, 3, 3, "");
        b = new EnterBox(); b.refusals = -1; enter("web page that never takes Enter: gives up and says so", b, b, 1, false, 0, -1, "the field refused enter");
        b = new EnterBox(); b.actsAndRefuses = true; b.slowMs = 1600; enter("slow no from a web page isn't tried again", b, b, 1, false, 1, 1, "may have been pressed");
        b = new EnterBox(); b.web = false; b.actsAndRefuses = true; enter("app that does Enter but answers no gets it once", b, b, 1, false, 1, 1, "the field refused enter");
        b = new EnterBox(); b.app = "com.other"; enter("focus moved to another app: Enter isn't sent there", new TerminalScreen(b), b, 1, false, 0, 0, "the field refused enter");
        String said = dev.phonebridge.app.bridge.EnterWords.of(true), bare = dev.phonebridge.app.bridge.EnterWords.of(false);
        check("text typed but Enter refused: says not to type again", said.contains("don't type it again") && said.contains("the field refused enter"), said);
        check("Enter alone refused: no word of typed text", !bare.contains("typed"), bare);
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
