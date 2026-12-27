package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A verification code asked for one character per box: 4 to 8 small text fields of one size, side by
 * side. fill_masked puts one character in each, and what they hold is hidden from Claude, because a
 * single digit in a box doesn't look like a code to the Redactor.
 */
final class CodeBoxes {
    static final String HIDDEN = "\u2022";

    private CodeBoxes() {}

    /**
     * The ways a value can be written one character per box, best first: a code from a message can
     * come as "482-913" or "482 913" (the boxes take the six digits), and "G-482913" as either.
     */
    static List<String> spellings(String value, boolean code) {
        List<String> out = new ArrayList<>();
        String v = value.trim(), joined = v.replaceAll("[\\s\\-\u2010-\u2015]", "");
        for (String t : code ? new String[]{v, joined, v.matches("[A-Za-z]{1,3}[-\u2010-\u2015 ]\\d+") ? joined.replaceAll("\\D", "") : ""} : new String[]{v})
            if (t.matches("[0-9A-Za-z]{4,8}") && !out.contains(t)) out.add(t);
        return out;
    }

    /**
     * A code as it goes into one field. A dash or space is only there to make the message easy to read:
     * a field for six digits would take it as one of the six and lose the last digit. The letters in
     * front of "G-482913" name the sender and aren't entered either. Letters mixed with digits stay as they are.
     */
    static String oneField(String value) {
        String v = value.trim();
        return v.matches("(?:[A-Za-z]{1,3}[-\u2010-\u2015 ])?\\d+(?:[-\u2010-\u2015 ]\\d+)*") ? v.replaceAll("\\D", "") : value;
    }

    /** The text field closest to a label on the screen, or null when there is none. */
    static UiTree.Element nearestField(UiTree.Screen scr, UiTree.Element label) {
        UiTree.Element best = null;
        long bestD = Long.MAX_VALUE;
        for (UiTree.Element e : scr.elements) {
            if (!e.flags.contains("edit")) continue;
            // Between the edges, not the middles: a wide field right under its label is close.
            long dx = Math.max(0, Math.max(e.b[0] - label.b[2], label.b[0] - e.b[2])), dy = Math.max(0, Math.max(e.b[1] - label.b[3], label.b[1] - e.b[3]));
            long d = dx * dx + dy * dy;
            if (d < bestD) { bestD = d; best = e; }
        }
        return best;
    }

    /** Every such row on the screen, each from left to right. */
    static List<List<UiTree.Element>> rows(UiTree.Screen scr) {
        List<List<UiTree.Element>> out = new ArrayList<>();
        for (UiTree.Element first : scr.elements) {
            if (!box(first)) continue;
            List<UiTree.Element> row = new ArrayList<>();
            for (UiTree.Element e : scr.elements) if (box(e) && alike(e, first)) row.add(e);
            if (row.size() < 4 || row.size() > 8) continue;
            Collections.sort(row, (x, y) -> Integer.compare(x.b[0], y.b[0]));
            if (row.get(0) != first) continue; // each row once
            boolean apart = true;
            for (int i = 1; i < row.size(); i++) if (row.get(i).b[0] < row.get(i - 1).b[2] - 8) apart = false;
            if (apart) out.add(row);
        }
        return out;
    }

    /** The one row of n boxes that nothing covers; null when there is none, or several, or when the field Claude named isn't in it. */
    static List<UiTree.Element> find(UiTree.Screen scr, int n, UiTree.Element named) {
        List<UiTree.Element> found = null;
        for (List<UiTree.Element> row : rows(scr)) {
            if (row.size() != n) continue;
            if (found != null) return null;
            found = row;
        }
        if (found == null) return null;
        boolean in = named == null;
        for (UiTree.Element e : found) {
            if (!e.hiddenBy.isEmpty()) return null;
            if (named != null && Arrays.equals(e.b, named.b)) in = true;
        }
        return in ? found : null;
    }

    /** The boxes of a row that hold something, when no box holds more than one character. */
    static List<UiTree.Element> filled(UiTree.Screen scr) {
        List<UiTree.Element> out = new ArrayList<>();
        for (List<UiTree.Element> row : rows(scr)) {
            List<UiTree.Element> f = new ArrayList<>();
            boolean single = true;
            for (UiTree.Element e : row) {
                if (e.text.trim().length() > 1) single = false;
                else if (!e.text.trim().isEmpty()) f.add(e);
            }
            if (single) out.addAll(f);
        }
        return out;
    }

    /** A code entered in one hidden field that is drawn as separate characters: the text views that show them. */
    static List<Object[]> drawn(UiTree.Element e) {
        List<Object[]> out = new ArrayList<>();
        if (e.flags.contains("edit")) for (Object[] p : e.parts) if (((String) p[0]).trim().matches("[0-9A-Za-z]")) out.add(p);
        return out.size() >= 3 ? out : new ArrayList<>();
    }

    static void hide(UiTree.Screen scr) {
        for (UiTree.Element e : scr.elements) for (Object[] p : drawn(e)) p[0] = HIDDEN;
        for (UiTree.Element e : filled(scr)) {
            String was = e.text;
            e.text = HIDDEN;
            if (e.desc.trim().equals(was.trim())) e.desc = "";
            e.parts.removeIf(p -> ((String) p[0]).trim().equals(was.trim()));
        }
    }

    private static boolean box(UiTree.Element e) {
        int w = e.b[2] - e.b[0], h = e.b[3] - e.b[1];
        return e.flags.contains("edit") && w > 0 && h > 0 && w <= h * 3 / 2;
    }

    private static boolean alike(UiTree.Element a, UiTree.Element b) {
        return Math.abs(a.b[1] - b.b[1]) <= 8 && Math.abs(a.b[3] - b.b[3]) <= 8
                && Math.abs((a.b[2] - a.b[0]) - (b.b[2] - b.b[0])) <= 8;
    }
}
