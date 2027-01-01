package dev.phonebridge.app.a11y;

import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;

/**
 * Looks for a sign that a web page got the text pasted into its key catcher, before Enter follows. The
 * page's own answer is no sign: it can paste late, and when Android keeps the clipboard from the page
 * for a moment, it pastes nothing, or what it remembers, and still says that it pasted. Nor is the box
 * itself: a terminal can be handed an empty paste while Chrome still puts the text in its hidden box.
 * The one sign: the page shows the text, outside that box, once more than before.
 * Lives only while one paste is awaited, and keeps nothing it reads.
 */
final class Arrival {
    /** A longer text is known by its end, which is what the box or the page shows last. */
    private static final int ENOUGH = 60;
    private static final int MAX_NODES = 1500;

    private final String want;
    private final AccessibilityNodeInfo box, page;
    private final int before;

    /** page: the top of the page as it is before the paste, or null when Android doesn't give it. */
    Arrival(AccessibilityNodeInfo box, String text, AccessibilityNodeInfo page) {
        this.box = box;
        String p = plain(text);
        want = p.substring(Math.max(0, p.length() - ENOUGH)).trim();
        this.page = page;
        before = times();
    }

    boolean seen() {
        return times() > before;
    }

    /** How often the page shows the text now, the box left out. */
    private int times() {
        if (page == null || want.isEmpty()) return 0;
        page.refresh();
        StringBuilder all = new StringBuilder();
        ArrayDeque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(page);
        for (int i = 0; i < MAX_NODES && !stack.isEmpty(); i++) {
            AccessibilityNodeInfo n = stack.pop();
            if (n.equals(box)) continue;
            CharSequence t = n.getText();
            if (t != null && t.length() > 0) all.append(t).append('\n');
            else if (n.getContentDescription() != null) all.append(n.getContentDescription()).append('\n');
            for (int c = n.getChildCount() - 1; c >= 0; c--) {
                AccessibilityNodeInfo k = n.getChild(c);
                if (k != null) stack.push(k);
            }
        }
        String shown = plain(all);
        int found = 0;
        for (int at = shown.indexOf(want); at >= 0; at = shown.indexOf(want, at + want.length())) found++;
        return found;
    }

    /** Line ends and other gaps count as one space: a terminal wraps its lines. */
    static String plain(CharSequence s) {
        return s.toString().replaceAll("[\\s\\u00a0\\u200b]+", " ").trim();
    }
}
