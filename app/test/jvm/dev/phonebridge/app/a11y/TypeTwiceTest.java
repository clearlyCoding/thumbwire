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
        @Override public AccessibilityNodeInfo getParent() { return null; }
        @Override public CharSequence getClassName() { return "android.webkit.WebView"; }
        @Override public CharSequence getText() { return null; }
        @Override public CharSequence getContentDescription() { return null; }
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
        Split split; // null: Android names no windows
        boolean clipFails;
        FakeLine line; // null: Android has no line to the box, as before Android 13
        @Override KeyLine keyLine() { return line; }
        @Override public List<android.view.accessibility.AccessibilityWindowInfo> getWindows() { return split == null ? new ArrayList<>() : split.windows(); }
        @Override CharSequence appOf(android.view.accessibility.AccessibilityWindowInfo w) { return w.getId() == 1 ? "com.android.chrome" : split.other; }
        @Override boolean setClipboard(String t) {
            if (clipFails) return false;
            clip = t;
            if (split != null) split.copied();
            return true;
        }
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

    // ---------------------------------------------------------------- split screen: another app is in front

    /**
     * Two apps side by side. Window 1 holds the page with the cursor in it; Android gives the clipboard
     * to it only while it is the one in front, and Chrome pastes what it remembers otherwise.
     */
    static class Split {
        volatile boolean pageInFront;
        long comesAt, goesAfterCopy = -1, goesAfterPaste = -1; // ms
        FakeService svc;
        String remembered = "the line before", other = "com.other";
        boolean withheld; // Android says the page is in front, but doesn't let it have the clipboard yet

        void front(boolean page) { pageInFront = page; svc.focusMovedAt = System.currentTimeMillis(); }
        void in(long ms, boolean page) {
            new Thread(() -> {
                try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
                front(page);
            }).start();
        }
        void copied() { if (goesAfterCopy >= 0) in(goesAfterCopy, false); }
        List<android.view.accessibility.AccessibilityWindowInfo> windows() {
            List<android.view.accessibility.AccessibilityWindowInfo> l = new ArrayList<>();
            boolean page = pageInFront;
            for (int id = 1; id <= 2; id++) {
                android.view.accessibility.AccessibilityWindowInfo w = window();
                w.setId(id);
                w.setType(android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION);
                w.setFocused(page == (id == 1));
                if (w.getId() != id || w.isFocused() != (page == (id == 1))) throw new IllegalStateException("the pretend window doesn't hold its settings");
                l.add(w);
            }
            return l;
        }
        private static android.view.accessibility.AccessibilityWindowInfo window() {
            try { // its constructor needs Android's own native code
                Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                return (android.view.accessibility.AccessibilityWindowInfo) unsafe.getClass().getMethod("allocateInstance", Class.class)
                        .invoke(unsafe, android.view.accessibility.AccessibilityWindowInfo.class);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
        /** What Chrome puts in when it is told to paste. */
        String pasted() {
            if (goesAfterPaste >= 0) in(goesAfterPaste, false);
            return pageInFront && !withheld ? clip : remembered;
        }
    }

    static class SplitTerminal extends TerminalField {
        final Split split;
        /** Where the page shows what it got: only in its hidden box, which proves nothing; on the page; there but late; or nowhere. */
        String shows = "page";
        /** Chrome gave the page an empty clipboard, but puts the right text in the box. */
        boolean emptyPaste;
        final FakeRoot page = new FakeRoot();
        final FakeField rows = new FakeField() {
            @Override public boolean isFocused() { return false; }
            @Override public boolean isEditable() { return false; }
        };
        @Override public AccessibilityNodeInfo getParent() { return page; }
        SplitTerminal(Split s) { split = s; page.kids.add(rows); page.kids.add(this); }
        @Override public int getWindowId() { return 1; }
        @Override public CharSequence getPackageName() { return "com.android.chrome"; }
        @Override public boolean performAction(int action, Bundle a) {
            if (action != ACTION_PASTE) return super.performAction(action, a);
            pastes++;
            String got = split.pasted();
            if (!emptyPaste) terminal += got;
            if (got.isEmpty()) return true;
            text = got;
            if (emptyPaste) return true;
            if (shows.equals("late")) new Thread(() -> {
                try { Thread.sleep(1200); } catch (InterruptedException ignored) { }
                rows.text += "\n$ " + got;
            }).start();
            if (shows.equals("page")) rows.text += "\n$ " + got;
            return true;
        }
    }

    static void split() throws Exception {
        for (String c : new String[]{"in front", "behind", "comes in front", "goes before the paste", "goes after the paste", "clipboard refused", "behind its own pop-up"}) {
            Split s = new Split();
            SplitTerminal t = new SplitTerminal(s);
            FakeService svc = service(t);
            svc.split = s; s.svc = svc;
            s.pageInFront = !c.startsWith("behind") && !c.equals("comes in front");
            if (c.equals("behind its own pop-up")) { s.other = "com.android.chrome"; s.remembered = "uptime"; }
            if (c.equals("comes in front")) s.in(400, true);
            if (c.equals("goes before the paste")) s.goesAfterCopy = 30;
            if (c.equals("goes after the paste")) s.goesAfterPaste = 60;
            svc.clipFails = c.equals("clipboard refused");
            clip = "what the user copied";
            Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
            type.setAccessible(true);
            JSONObject r = (JSONObject) type.invoke(new Api(svc), new JSONObject().put("text", "uptime").put("mode", "replace"));
            String got = "terminal=\"" + t.terminal + "\" clipboard=\"" + clip + "\" " + r;
            boolean ok = r.optBoolean("ok"), unseen = r.optBoolean("unseen");
            switch (c) {
                case "in front": case "comes in front": case "behind its own pop-up":
                    check("split screen, page " + c + ": the text goes in once", ok && !unseen && t.terminal.equals("uptime") && r.optString("app").equals("com.android.chrome"), got);
                    break;
                case "behind":
                    check("split screen, other app in front: nothing is pasted, the clipboard is left alone, and it says so", !ok && r.optBoolean("away") && t.pastes == 0
                            && clip.equals("what the user copied") && r.optString("error").contains("isn't in front"), got);
                    break;
                case "goes before the paste":
                    check("other app comes in front just before the paste: nothing is pasted", !ok && t.pastes == 0, got);
                    break;
                case "goes after the paste":
                    check("other app comes in front right after the paste: not sure it arrived", ok && unseen && t.pastes == 1, got);
                    break;
                default:
                    check("the text didn't get onto the clipboard: nothing is pasted", !ok && t.pastes == 0 && t.terminal.isEmpty(), got);
            }
        }
        arrival();
        // press_key paste
        Split s = new Split();
        SplitTerminal t = new SplitTerminal(s);
        FakeService svc = service(t);
        svc.split = s; s.svc = svc;
        Method key = Api.class.getDeclaredMethod("key", JSONObject.class);
        key.setAccessible(true);
        JSONObject r = (JSONObject) key.invoke(new Api(svc), new JSONObject().put("key", "paste"));
        check("the paste key with another app in front: nothing is pasted", !r.optBoolean("ok") && t.pastes == 0 && r.optString("error").contains("isn't in front"), r.toString());
        s.pageInFront = true;
        r = (JSONObject) key.invoke(new Api(svc), new JSONObject().put("key", "paste"));
        check("the paste key with the page in front", r.optBoolean("ok") && t.pastes == 1, r.toString());
        // Enter after typing goes to the app that got the text, or nowhere.
        EnterBox other = new EnterBox(); other.app = "com.whatsapp";
        r = (JSONObject) key.invoke(new Api(service(other)), new JSONObject().put("key", "enter").put("app", "com.android.chrome"));
        check("another app took the cursor after the text went in: Enter isn't pressed there", !r.optBoolean("ok") && other.asked == 0, r.toString());
        EnterBox same = new EnterBox();
        r = (JSONObject) key.invoke(new Api(service(same)), new JSONObject().put("key", "enter").put("app", "com.android.chrome"));
        check("Enter in the app that got the text", r.optBoolean("ok") && same.enters == 1, r.toString());
        // A box that keeps only part of the text.
        FakeField six = new FakeField(); // as Android's own length limit does: set-text is cut, a paste over it is refused by a digits filter
        six.format = x -> x.length() > 6 ? x.substring(0, 6) : x;
        r = typeOnly(six, "replace", "made up of many words");
        check("a box that keeps six characters: not pasted over, and it says how many fit", r.optBoolean("ok") && six.pastes == 0 && six.visible().equals("made u")
                && r.optInt("fits") == 6 && r.optInt("of") == 21, "field=\"" + six.visible() + "\" " + r);
        // The page goes on as it is pasted into.
        FakeRoot root = new FakeRoot();
        FakeField next = new FakeField(); next.bounds.set(40, 300, 1040, 420);
        boolean[] gone = {false};
        FakeField going = new FakeField() {
            @Override public boolean refresh() { return !gone[0]; }
            @Override public boolean performAction(int action, Bundle a) {
                boolean took = super.performAction(action, a);
                if (action == ACTION_PASTE) { gone[0] = true; text = ""; root.kids.clear(); root.kids.add(next); }
                return took;
            }
        };
        going.refuseSet = true; going.bounds.set(40, 900, 1040, 1020); root.kids.add(going);
        r = (JSONObject) typeAt(root, going, "482913");
        check("the page goes on when it gets the paste: it says so, so Enter isn't pressed on the next page", r.optBoolean("ok") && r.optBoolean("went_on") && next.visible().isEmpty(), r.toString());
    }

    /** Beside another app, just come in front, or alone all along: the text counts as typed only once there is a sign of it. */
    static void arrival() throws Exception {
        String[][] all = { // what happens | the page shows it in | what the page pasted from memory | page before | sure
                {"withheld, the line before goes in", "page", "the line before", "", "no"},
                {"withheld, nothing goes in", "page", "", "", "no"},
                {"withheld, nothing goes in, and the page still shows the same words", "page", "", "uptime ls -l", "no"},
                {"empty paste, with the text in the hidden box all the same", "page", "", "", "no"},
                {"arrives, seen on the page", "page", "", "", "yes"},
                {"arrives, the same words as before", "page", "", "uptime ls -l", "yes"},
                {"arrives, but shows in the hidden box only", "box", "", "", "no"},
                {"arrives late", "late", "", "", "yes"},
                {"arrives, but the page shows nothing of it", "nothing", "", "", "no"}};
        for (String[] c : all) for (String where : new String[]{"beside another app", "just came in front", "alone on the screen"}) {
            Split s = new Split();
            SplitTerminal t = new SplitTerminal(s);
            FakeService svc = service(t);
            svc.split = s; s.svc = svc;
            s.pageInFront = true;
            s.withheld = c[0].startsWith("withheld");
            s.remembered = c[2];
            t.shows = c[1];
            t.rows.text = c[3];
            t.emptyPaste = c[0].startsWith("empty");
            if (!where.startsWith("beside")) { s.other = "com.android.chrome"; svc.focusMovedAt = System.currentTimeMillis() - (where.startsWith("just") ? 1000 : 60_000); }
            long t0 = System.currentTimeMillis();
            JSONObject r = typeIn(svc, "uptime\nls   -l");
            if (s.withheld || c[4].equals("no")) r = r.put("took", System.currentTimeMillis() - t0);
            check(where + ", " + c[0] + ": " + (c[4].equals("yes") ? "typed" : "not sure, so no Enter"),
                    r.optBoolean("ok") && r.optBoolean("unseen") == c[4].equals("no") && t.pastes == 1 && System.currentTimeMillis() - t0 < 4000, r.toString());
        }
        // Only gaps leave no sign.
        for (boolean beside : new boolean[]{true, false}) {
            Split s = new Split();
            SplitTerminal t = new SplitTerminal(s);
            FakeService svc = service(t);
            svc.split = s; s.svc = svc; s.pageInFront = true;
            if (!beside) s.other = "com.android.chrome";
            svc.focusMovedAt = System.currentTimeMillis() - 60_000;
            long t0 = System.currentTimeMillis();
            JSONObject r = typeIn(svc, "  ");
            check("only spaces, " + (beside ? "beside another app" : "alone on the screen") + ": not sure, without a wait", r.optBoolean("ok") && r.optBoolean("unseen")
                    && t.terminal.equals("  ") && System.currentTimeMillis() - t0 < 1500, r.toString());
        }
        keys();
    }

    /** Android's line to the box with the cursor: what is sent goes to the terminal, in order. */
    static class FakeLine extends KeyLine {
        final SplitTerminal to;
        final java.util.Map<android.view.KeyEvent, Character> typed = new java.util.IdentityHashMap<>();
        String app = "com.android.chrome";
        int turns = 3, sent = 0, movesAt = -1, deafAt = -1, missAt = -1;
        int waiting = 0, mostWaiting = 0; // keys the page hasn't said it has
        long opensAt = 0;
        boolean takesFocus;
        FakeLine(SplitTerminal to) { this.to = to; }
        @Override String app() { if (takesFocus) to.focused = false; return System.currentTimeMillis() >= opensAt ? app : null; }
        @Override int turns() { return turns; }
        @Override void send(android.view.KeyEvent e) {
            if (sent == movesAt) turns++;
            if (movesAt < 0 || sent < movesAt) to.terminal += typed.get(e);
            sent++;
            mostWaiting = Math.max(mostWaiting, ++waiting);
        }
        @Override boolean caughtUp() {
            if (sent == missAt) { missAt = -1; return false; }
            boolean yes = deafAt < 0 || sent < deafAt;
            if (yes) waiting = 0;
            return yes;
        }
        @Override List<android.view.KeyEvent[]> keysFor(String text) {
            if (!plain(text)) return null;
            List<android.view.KeyEvent[]> l = new ArrayList<>();
            for (char c : text.toCharArray()) try { // its constructor needs Android's own native code
                Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                android.view.KeyEvent k = (android.view.KeyEvent) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, android.view.KeyEvent.class);
                typed.put(k, c);
                l.add(new android.view.KeyEvent[]{k});
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return l;
        }
    }

    /** With Android's line to the box, a terminal gets keys and no paste, and the clipboard is left alone. */
    static void keys() throws Exception {
        String line = "echo 'made up line 17' | tr a-z A-Z  # ~";
        String[][] all = { // what happens | goes in as | sure
                {"a line for the terminal", "keys", "yes"},
                {"the line opens a moment later", "keys", "yes"},
                {"no line comes", "paste", "no"},
                {"the line is another app's", "paste", "no"},
                {"the page doesn't answer before the first key", "paste", "no"},
                {"the page misses one answer half way", "keys", "yes"},
                {"the page stops answering half way", "keys", "no"},
                {"the cursor goes elsewhere half way", "keys", "no"},
                {"the box loses the cursor before the first key", "paste", "no"},
                {"two lines", "paste", "no"},
                {"an accent", "paste", "no"}};
        for (String[] c : all) {
            Split s = new Split();
            SplitTerminal t = new SplitTerminal(s);
            t.emptyPaste = true; // as Chrome does now and then
            FakeService svc = service(t);
            svc.split = s; s.svc = svc; s.pageInFront = true; s.other = "com.android.chrome";
            FakeLine l = svc.line = new FakeLine(t);
            String text = c[0].equals("two lines") ? "ls\npwd" : c[0].equals("an accent") ? "echo caf\u00e9" : line;
            if (c[0].startsWith("the line opens")) l.opensAt = System.currentTimeMillis() + 300;
            if (c[0].startsWith("no line")) l.app = null;
            if (c[0].startsWith("the line is")) l.app = "com.whatsapp";
            if (c[0].startsWith("the page doesn't")) l.deafAt = 0;
            if (c[0].startsWith("the page stops")) l.deafAt = 20;
            if (c[0].startsWith("the page misses")) l.missAt = 20;
            if (c[0].startsWith("the cursor goes")) l.movesAt = 20;
            l.takesFocus = c[0].startsWith("the box");
            clip = "what the user copied";
            JSONObject b = new JSONObject().put("text", text).put("mode", "replace");
            Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
            type.setAccessible(true);
            JSONObject r = (JSONObject) type.invoke(new Api(svc), b);
            boolean asKeys = c[1].equals("keys"), sure = c[2].equals("yes");
            check("terminal, " + c[0] + ": " + (asKeys ? "keys, no paste" : "pasted once") + (sure ? ", typed" : ", not sure, so no Enter"),
                    r.optBoolean("ok") && r.optBoolean("unseen") == !sure && t.pastes == (asKeys ? 0 : 1) && r.optString("method").startsWith(c[1])
                            && clip.equals("what the user copied") == asKeys && (asKeys ? l.sent > 0 : l.sent == 0) && l.sent <= 21 + (sure ? 100 : 0) && l.mostWaiting <= 1
                            && (!sure || t.terminal.equals(line)), "terminal=\"" + t.terminal + "\" sent=" + l.sent + " " + r);
        }
        check("only what every keyboard has goes as keys", KeyLine.plain("ls -l ~/a_b") && !KeyLine.plain("") && !KeyLine.plain("a\tb") && !KeyLine.plain("a\nb")
                && !KeyLine.plain("\u00fc") && KeyLine.plain(new String(new char[KeyLine.MAX]).replace('\0', 'x')) && !KeyLine.plain(new String(new char[KeyLine.MAX + 1]).replace('\0', 'x')), "");
        // A pause between the keys: nothing after it, and never more than one key that Android has and the page hasn't.
        for (int at : new int[]{1, 7, 16, 30}) {
            Split s = new Split();
            SplitTerminal t = new SplitTerminal(s);
            FakeService svc = service(t);
            svc.split = s; s.svc = svc; s.pageInFront = true; s.other = "com.android.chrome";
            FakeLine l = svc.line = new FakeLine(t);
            dev.phonebridge.app.bridge.StepPause.when(() -> l.sent >= at);
            boolean stopped = false;
            try {
                typeIn(svc, line);
            } catch (java.lang.reflect.InvocationTargetException e) {
                stopped = e.getCause() instanceof dev.phonebridge.app.bridge.Device.Stopped;
            } finally {
                dev.phonebridge.app.bridge.StepPause.off();
            }
            check("a pause after key " + at + " stops the typing there", stopped && l.sent == at && t.terminal.equals(line.substring(0, at)) && l.mostWaiting == 1 && t.pastes == 0,
                    "stopped=" + stopped + " sent=" + l.sent + " most waiting=" + l.mostWaiting);
        }
        // A pause while a touch is being made: cut short once, at once.
        java.util.concurrent.CountDownLatch over = new java.util.concurrent.CountDownLatch(1);
        long t0 = System.currentTimeMillis();
        long[] cutAt = {0};
        int[] cuts = {0};
        ThumbwireA11yService.awaitTouch(over, 2000, () -> System.currentTimeMillis() - t0 >= 100, () -> {
            cuts[0]++; cutAt[0] = System.currentTimeMillis() - t0;
            new Thread(() -> { try { Thread.sleep(90); } catch (InterruptedException ignored) { } over.countDown(); }).start();
        });
        check("a pause ends the touch under way, once", cuts[0] == 1 && cutAt[0] < 200 && System.currentTimeMillis() - t0 < 500, "cut " + cuts[0] + " time(s) at " + cutAt[0] + " ms");
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        done.countDown();
        ThumbwireA11yService.awaitTouch(done, 2000, () -> true, () -> cuts[0]++);
        check("a touch that is over isn't cut", cuts[0] == 1, "cut " + cuts[0] + " time(s)");
        // The pause also shuts the connection down, which interrupts the thread that watches the touch, often before its next look.
        int missed = 0, kept = 0;
        long slowest = 0;
        for (int i = 0; i < 100; i++) {
            java.util.concurrent.CountDownLatch touch = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicLong pausedAt = new java.util.concurrent.atomic.AtomicLong(), cut = new java.util.concurrent.atomic.AtomicLong();
            boolean[] flag = {false};
            Thread worker = new Thread(() -> {
                ThumbwireA11yService.awaitTouch(touch, 2000, () -> pausedAt.get() != 0, () -> { cut.set(System.nanoTime()); touch.countDown(); });
                flag[0] = Thread.currentThread().isInterrupted();
            });
            worker.start();
            Thread.sleep(5 + i % 23);
            pausedAt.set(System.nanoTime());
            worker.interrupt();
            worker.join(3000);
            if (cut.get() == 0) missed++;
            else slowest = Math.max(slowest, (cut.get() - pausedAt.get()) / 1_000_000);
            if (flag[0]) kept++;
        }
        check("a pause that also interrupts the call still cuts the touch, 100 times", missed == 0 && slowest < 150 && kept == 100, "missed " + missed + ", slowest " + slowest + " ms, interrupt kept " + kept);
        int[] noCut = {0};
        java.util.concurrent.CountDownLatch ends = new java.util.concurrent.CountDownLatch(1);
        new Thread(() -> { try { Thread.sleep(150); } catch (InterruptedException ignored) { } ends.countDown(); }).start();
        Thread.currentThread().interrupt();
        long t1 = System.currentTimeMillis();
        ThumbwireA11yService.awaitTouch(ends, 2000, () -> false, () -> noCut[0]++);
        check("an interrupt without a pause leaves the touch alone", noCut[0] == 0 && Thread.interrupted() && System.currentTimeMillis() - t1 >= 100, "cut " + noCut[0] + " time(s)");
    }

    static JSONObject typeIn(FakeService svc, String text) throws Exception {
        Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
        type.setAccessible(true);
        return (JSONObject) type.invoke(new Api(svc), new JSONObject().put("text", text).put("mode", "replace"));
    }

    // ---------------------------------------------------------------- the paste key

    /** A box in a web page that takes a paste after some plain nos. */
    static class PasteBox extends WebField {
        int asked, refusals;
        long slowMs;
        boolean web = true;
        String app = "com.android.chrome";
        @Override public Bundle getExtras() { return web ? extras : null; }
        @Override public CharSequence getPackageName() { return app; }
        @Override public boolean performAction(int action, Bundle a) {
            if (action != ACTION_PASTE) return super.performAction(action, a);
            asked++;
            if (slowMs > 0) try { Thread.sleep(slowMs); } catch (InterruptedException ignored) { }
            if (refusals != 0) { if (refusals > 0) refusals--; return false; }
            return super.performAction(action, a);
        }
    }

    /** Chrome's outer frame: Android says that it has the cursor, and it takes no action at all. */
    static class Frame extends FakeRoot {
        int asked;
        Frame(FakeField box) { kids.add(box); }
        @Override public boolean isFocused() { return true; }
        @Override public CharSequence getPackageName() { return "com.android.chrome"; }
        @Override public CharSequence getClassName() { return "android.webkit.WebView"; }
        @Override public Bundle getExtras() { return null; }
        @Override public AccessibilityNodeInfo getParent() { return null; }
        @Override public List<AccessibilityAction> getActionList() { return new ArrayList<>(); }
        @Override public AccessibilityNodeInfo findFocus(int focus) { return this; }
        @Override public boolean performAction(int action) { asked++; return false; }
        @Override public boolean performAction(int action, Bundle a) { asked++; return false; }
    }

    static void pasteKey(String name, AccessibilityNodeInfo screen, PasteBox b, int times, boolean wantOk, String want, int wantAsked, String wantWhy) throws Exception {
        clip = "ab";
        long t0 = System.currentTimeMillis();
        JSONObject r = (JSONObject) pressKey(screen, "paste", times);
        long took = System.currentTimeMillis() - t0;
        String why = r.optString("error", "");
        check(name, r.optBoolean("ok") == wantOk && b.visible().equals(want) && (wantAsked < 0 || b.asked == wantAsked) && why.contains(wantWhy) && took < 4500,
                "box=\"" + b.visible() + "\" asked=" + b.asked + " took=" + took + " ms " + r);
    }

    static void pasteKeys() throws Exception {
        PasteBox b;
        b = new PasteBox(); pasteKey("paste key in a web box", b, b, 1, true, "ab", 1, "");
        b = new PasteBox(); pasteKey("paste key when Android names the browser's outer frame: goes into the box inside", new Frame(b), b, 1, true, "ab", 1, "");
        b = new PasteBox(); pasteKey("three times through the outer frame", new Frame(b), b, 3, true, "ababab", 3, "");
        b = new PasteBox(); b.focused = false; b.focusAt = System.currentTimeMillis() + 500; pasteKey("the box gets the cursor half a second later", new Frame(b), b, 1, true, "ab", 1, "");
        b = new PasteBox(); b.refusals = 2; pasteKey("a web page refuses twice, then takes it: in once", new Frame(b), b, 1, true, "ab", 3, "");
        b = new PasteBox(); b.refusals = -1; pasteKey("a web page that never takes a paste: gives up and says so", b, b, 1, false, "", -1, "the field refused paste");
        b = new PasteBox(); b.focused = false; b.neverFocus = true; pasteKey("no box has the cursor: nothing goes in", new Frame(b), b, 1, false, "", 0, "the field refused paste");
        b = new PasteBox(); b.pasteReports = false; b.slowMs = 1600; pasteKey("a slow no isn't tried again", b, b, 1, false, "ab", 1, "may be there");
        b = new PasteBox(); b.web = false; b.pasteReports = false; pasteKey("an app that pastes but answers no gets it once", b, b, 1, false, "ab", 1, "the field refused paste");
        PasteBox r = new PasteBox(); r.refusals = 2; clip = "ab";
        pauseIn(50);
        boolean s = stops(() -> pressKey(r, "paste", 1));
        check("paused between two tries at a paste: it isn't tried again", s && r.asked == 1 && r.visible().isEmpty(), "stopped=" + s + " asked=" + r.asked);
        pausedNow = false;
    }

    // ---------------------------------------------------------------- paused partway

    static volatile boolean pausedNow;

    /** Pauses this many ms from now. */
    static void pauseIn(long ms) {
        pausedNow = ms == 0;
        if (ms == 0) return;
        new Thread(() -> {
            try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
            pausedNow = true;
        }).start();
    }

    static boolean stops(java.util.concurrent.Callable<?> job) throws Exception {
        return dev.phonebridge.app.bridge.PauseSwitch.stops(() -> pausedNow, job);
    }

    /** The user pauses Thumbwire while it types: nothing more reaches the app after that. */
    static void paused() throws Exception {
        clip = "what the user copied";
        FakeField f = new FakeField();
        pauseIn(0);
        boolean s = stops(() -> typeOnly(f, "replace", "hello"));
        check("paused before the text goes in: nothing is typed", s && f.visible().isEmpty() && f.pastes == 0, "stopped=" + s + " field=\"" + f.visible() + "\"");

        FakeField late = new FakeField(); // focus shows after the pause
        late.focused = false; late.focusAt = System.currentTimeMillis() + 500;
        pauseIn(150);
        s = stops(() -> typeOnly(late, "replace", "hello"));
        Thread.sleep(500);
        check("paused while waiting for the box's focus: nothing is typed", s && late.visible().isEmpty() && late.pastes == 0, "stopped=" + s + " field=\"" + late.visible() + "\"");

        FakeField target = new FakeField();
        target.focused = false; target.neverFocus = true;
        FakeRoot root = new FakeRoot(); root.kids.add(target);
        pauseIn(300);
        s = stops(() -> typeAt(root, target, "482913"));
        check("paused while a code box is given the focus: the code isn't typed", s && target.visible().isEmpty(), "stopped=" + s + " field=\"" + target.visible() + "\"");

        WebField quiet = new WebField(); // takes the text and shows it only later
        quiet.delayMs = 60_000;
        pauseIn(400);
        s = stops(() -> typeOnly(quiet, "replace", "hello"));
        check("paused while waiting for the text to show: it isn't pasted on top", s && quiet.pastes == 0 && clip.equals("what the user copied"), "stopped=" + s + " pastes=" + quiet.pastes + " clipboard=\"" + clip + "\"");

        FakeField no = new FakeField() { // pauses between emptying the box and the paste
            @Override public boolean performAction(int action, Bundle a) {
                if (action == ACTION_SET_SELECTION) pauseIn(60);
                return super.performAction(action, a);
            }
        };
        no.refuseSet = true; no.text = "old words";
        pausedNow = false;
        s = stops(() -> typeOnly(no, "replace", "hello"));
        check("paused just before the paste: what the box held stays", s && no.pastes == 0 && no.visible().equals("old words"), "stopped=" + s + " field=\"" + no.visible() + "\"");

        TerminalField t = new TerminalField();
        t.text = "x";
        pauseIn(70);
        s = stops(() -> typeOnly(t, "replace", "uptime"));
        check("web terminal, paused before the paste: nothing reaches it", s && t.terminal.isEmpty() && t.pastes == 0, "stopped=" + s + " terminal=\"" + t.terminal + "\"");

        EnterBox b = new EnterBox();
        pauseIn(0);
        s = stops(() -> pressKey(b, "enter", 1));
        check("paused before Enter: Enter isn't pressed", s && b.enters == 0 && b.asked == 0, "stopped=" + s + " enters=" + b.enters);

        EnterBox r = new EnterBox(); // the page would take Enter at the third try, after the pause
        r.refusals = 2;
        pauseIn(50);
        s = stops(() -> pressKey(r, "enter", 1));
        check("paused between two tries at Enter: it isn't tried again", s && r.enters == 0 && r.asked == 1, "stopped=" + s + " enters=" + r.enters + " asked=" + r.asked);

        EnterBox m = new EnterBox();
        m.slowMs = 60;
        pauseIn(100);
        s = stops(() -> pressKey(m, "enter", 20));
        check("paused in the middle of twenty Enters: the rest aren't pressed", s && m.enters <= 3, "stopped=" + s + " enters=" + m.enters);
        pausedNow = false;
        FakeField again = new FakeField();
        s = stops(() -> typeOnly(again, "replace", "hello"));
        check("not paused: a call types as before", !s && again.visible().equals("hello"), "field=\"" + again.visible() + "\"");
    }

    static FakeService service(AccessibilityNodeInfo screen) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        FakeService svc = (FakeService) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, FakeService.class);
        svc.field = screen;
        return svc;
    }

    static Object typeAt(AccessibilityNodeInfo screen, FakeField f, String text) throws Exception {
        Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
        type.setAccessible(true);
        return type.invoke(new Api(service(screen)), new JSONObject().put("text", text).put("mode", "replace").put("bounds",
                new org.json.JSONArray().put(f.bounds.left).put(f.bounds.top).put(f.bounds.right).put(f.bounds.bottom)));
    }

    static Object pressKey(AccessibilityNodeInfo screen, String k, int times) throws Exception {
        Method key = Api.class.getDeclaredMethod("key", JSONObject.class);
        key.setAccessible(true);
        return key.invoke(new Api(service(screen)), new JSONObject().put("key", k).put("times", times));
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
        split();
        pasteKeys();
        paused();
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
