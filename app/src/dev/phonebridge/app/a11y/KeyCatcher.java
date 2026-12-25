package dev.phonebridge.app.a11y;

/**
 * Spots a web page's hidden "key catcher": the tiny text box that web terminals (xterm.js, used by
 * most server consoles) and web code editors keep only to receive keys and pastes. Text put in it
 * with set-text stays in the box and never reaches the terminal, although the box then shows it.
 * A paste does reach the page. Plain Java, so it can be tested off the phone.
 */
final class KeyCatcher {
    private KeyCatcher() {}

    /** About one character wide, or almost flat: too small for anyone to read what they type. */
    static final float MAX_WIDTH_DP = 20, MAX_HEIGHT_DP = 8;

    /**
     * web: the box is part of a web page (native fields are never key catchers here).
     * width, height: its size on the screen in pixels. density: pixels per dp.
     * label, hint: what the page calls the box, or null.
     */
    static boolean is(boolean web, int width, int height, float density, CharSequence label, CharSequence hint) {
        if (!web) return false;
        if (named(label) || named(hint)) return true;
        return density > 0 && (width < MAX_WIDTH_DP * density || height < MAX_HEIGHT_DP * density);
    }

    /** The names xterm.js and Monaco give their box in English pages. */
    private static boolean named(CharSequence s) {
        if (s == null) return false;
        String t = s.toString().trim();
        return t.equals("Terminal input") || t.startsWith("Editor content;");
    }
}
