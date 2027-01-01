package dev.phonebridge.app.a11y;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Types into the box with the cursor by pressing keys, over the line that Android 13 and newer keeps open
 * from an accessibility service to that box, beside the keyboard's own. Used for a web page's key catcher
 * (see KeyCatcher), where a paste depends on the clipboard: Chrome now and then gives the page an empty one.
 * Nothing goes on the clipboard, and keys arrive in the order they were sent, so Enter can't overtake them.
 */
abstract class KeyLine {
    /** Longer texts, and those with line ends, are pasted: a terminal takes a paste as one piece, but runs each line it gets as keys. */
    static final int MAX = 200;

    /** The app whose box has the cursor, as far as Android has told the service; null when none has. */
    abstract String app();
    /** Goes up each time the cursor gets a box, or leaves one. */
    abstract int turns();
    abstract void send(KeyEvent e);
    /** Waits until the page has taken everything sent so far; false when it doesn't answer. */
    abstract boolean caughtUp();

    /** The keys for each character of a text, or null when this text has to be pasted. */
    List<KeyEvent[]> keysFor(String text) {
        if (!plain(text)) return null;
        KeyCharacterMap map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        List<KeyEvent[]> all = new ArrayList<>();
        for (char c : text.toCharArray()) {
            KeyEvent[] keys = map.getEvents(new char[]{c});
            if (keys == null || keys.length == 0) return null;
            all.add(keys);
        }
        return all;
    }

    /** Only what every keyboard has: no line ends, tabs, accents or emoji. */
    static boolean plain(String text) {
        if (text.isEmpty() || text.length() > MAX) return false;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) < ' ' || text.charAt(i) > '~') return false;
        return true;
    }

    /** Android 13 and newer only: the class is not looked at on older phones. */
    static final class Real extends InputMethod {
        private volatile int turns;

        Real(AccessibilityService s) { super(s); }

        @Override public void onStartInput(EditorInfo box, boolean restarting) { turns++; }
        @Override public void onFinishInput() { turns++; }

        KeyLine line() {
            return new KeyLine() {
                @Override String app() {
                    EditorInfo box = getCurrentInputStarted() ? getCurrentInputEditorInfo() : null;
                    return box == null || getCurrentInputConnection() == null ? null : box.packageName;
                }
                @Override int turns() { return turns; }
                @Override void send(KeyEvent e) {
                    AccessibilityInputConnection to = getCurrentInputConnection();
                    if (to != null) to.sendKeyEvent(KeyEvent.changeTimeRepeat(e, SystemClock.uptimeMillis(), 0));
                }
                @Override boolean caughtUp() {
                    AccessibilityInputConnection to = getCurrentInputConnection();
                    return to != null && to.getSurroundingText(1, 0, 0) != null;
                }
            };
        }
    }
}
