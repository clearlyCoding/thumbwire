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

        String visible() {
            if (pending != null && System.currentTimeMillis() >= due) { text = pending; pending = null; }
            return text;
        }
        @Override public CharSequence getText() { return visible(); }
        @Override public boolean refresh() { return true; }
        @Override public boolean isEditable() { return true; }
        @Override public boolean isPassword() { return false; }
        @Override public boolean isShowingHintText() { return false; }
        @Override public CharSequence getHintText() { return "Message"; }
        @Override public CharSequence getClassName() { return "android.widget.EditText"; }
        @Override public int getTextSelectionStart() { return selS; }
        @Override public int getTextSelectionEnd() { return selE; }
        @Override public List<AccessibilityAction> getActionList() {
            List<AccessibilityAction> l = new ArrayList<>();
            l.add(AccessibilityAction.ACTION_SET_SELECTION);
            return l;
        }
        @Override public AccessibilityNodeInfo findFocus(int focus) { return this; }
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
                case ACTION_CUT:
                    text = cur.substring(0, s) + cur.substring(e);
                    selS = selE = s;
                    return true;
                default: return false;
            }
        }
    }

    static class FakeService extends ThumbwireA11yService {
        FakeField field;
        @Override public AccessibilityNodeInfo getRootInActiveWindow() { return field; }
        @Override void setClipboard(String t) { clip = t; }
    }

    static int failures = 0;

    static void run(String name, FakeField f, String mode, String text, String want) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        FakeService svc = (FakeService) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, FakeService.class);
        svc.field = f;
        Api api = new Api(svc);
        Method type = Api.class.getDeclaredMethod("type", JSONObject.class);
        type.setAccessible(true);
        JSONObject r = (JSONObject) type.invoke(api, new JSONObject().put("text", text).put("mode", mode));
        Thread.sleep(Math.max(0, f.delayMs) + 50); // let anything still pending show
        String got = f.visible();
        boolean pass = got.equals(want) && r.optBoolean("ok");
        if (!pass) failures++;
        System.out.println((pass ? "PASS " : "FAIL ") + name + ": field=\"" + got + "\" want=\"" + want + "\" ok=" + r.optBoolean("ok")
                + " method=" + r.optString("method") + " pastes=" + f.pastes);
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
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
