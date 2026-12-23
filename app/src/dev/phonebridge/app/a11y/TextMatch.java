package dev.phonebridge.app.a11y;

/** Whether a text field shows the text Thumbwire put in it. Plain Java, so it can be tested off the phone. */
final class TextMatch {
    private TextMatch() {}

    /**
     * loose=true: the field contains want, or contains it once spaces and punctuation are ignored
     * (fields that format what they get, such as phone numbers, or that trim a trailing space).
     * loose=false: the field holds want and nothing else, again ignoring spaces and punctuation;
     * used when Android refused set-text, so text the field already held doesn't count as typed.
     */
    static boolean shows(String field, String want, boolean loose) {
        if (field == null || want == null) return false;
        if (want.isEmpty()) return field.isEmpty();
        if (loose ? field.contains(want) : field.equals(want)) return true;
        String f = core(field), w = core(want);
        if (w.isEmpty()) return false;
        return loose ? f.contains(w) : f.equals(w);
    }

    /** Letters and digits only. */
    static String core(String s) {
        StringBuilder b = new StringBuilder(s.length());
        s.codePoints().filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);
        return b.toString();
    }
}
