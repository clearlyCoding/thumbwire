package dev.phonebridge.app.a11y;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Which button the guide points at on the assistant's own pages, and what it says there. It knows a
 * page by its words, so it points at nothing on a page it doesn't recognise. Plain Java, for tests.
 *
 * It only ever points. The person presses, and what they press is theirs to decide.
 */
public enum GuidePage {
    /** Claude's "add custom connector" form, which Thumbwire opens filled in. */
    ADD {
        @Override
        Say find(List<Item> page) {
            return addForm(page, "Your link is already filled in");
        }
    },
    /** The same form, when Thumbwire asks "Allow?" afterwards. Which choice is picked can't be read here, so where the form offers one, the label says it. */
    ADD_ALLOW {
        @Override
        Say find(List<Item> page) {
            return addForm(page, says(page, "sign in now") ? "With \"Sign in now\" picked" : "Everything is already filled in");
        }
    },
    /** Claude's list of the person's connectors, where each one's tools can be set to Always allow. */
    ALWAYS_ALLOW {
        @Override
        Say find(List<Item> page) {
            if (!says(page, "thumbwire")) return null;
            Item b = button(page, "always allow");
            if (b != null) return new Say(b, "Tap " + b.label.trim(), "Then Claude won't ask before every tap");
            if (!says(page, "connector")) return null;
            b = button(page, "thumbwire private");
            if (b == null) b = button(page, "thumbwire");
            return b == null ? null : new Say(b, "Tap Thumbwire", "Then choose Always allow");
        }
    };

    /** Something on the page: its words, where it is, and whether it can be pressed. */
    static final class Item {
        final String label;
        final int[] box;
        final boolean press, enabled;

        Item(String label, int[] box, boolean press, boolean enabled) {
            this.label = label;
            this.box = box;
            this.press = press;
            this.enabled = enabled;
        }
    }

    /** What to point at and the bubble's two lines. */
    static final class Say {
        final Item at;
        final String title, sub;

        Say(Item at, String title, String sub) {
            this.at = at;
            this.title = title;
            this.sub = sub;
        }
    }

    /** What to point at, or null when this isn't the page, or its button isn't there yet. */
    abstract Say find(List<Item> page);

    private static Say addForm(List<Item> page, String sub) {
        if (!says(page, "connector") || !says(page, "thumbwire")) return null;
        Item b = button(page, "add", "connect", "continue");
        return b == null ? null : new Say(b, "Tap " + b.label.trim(), sub);
    }

    /** Every box the bubble must stay clear of: all that can be read or pressed, apart from the target. */
    static List<int[]> clear(List<Item> page, Item target) {
        List<int[]> out = new ArrayList<>();
        for (Item i : page) {
            // A box around the target (the form itself, a whole row) isn't something to keep clear of.
            if (i == target || i.label.trim().isEmpty() && !i.press || target != null && around(i.box, target.box)) continue;
            out.add(i.box);
        }
        return out;
    }

    private static boolean around(int[] outer, int[] inner) {
        return outer[0] <= inner[0] && outer[1] <= inner[1] && outer[2] >= inner[2] && outer[3] >= inner[3];
    }

    static boolean says(List<Item> page, String word) {
        for (Item i : page) if (i.label.toLowerCase(Locale.ROOT).contains(word)) return true;
        return false;
    }

    /** The one enabled button with exactly these words. Two of them, and it can't know which: none. */
    static Item button(List<Item> page, String... words) {
        for (String w : words) {
            Item found = null;
            int n = 0;
            for (Item i : page) {
                if (!i.press || !i.enabled || !i.label.trim().toLowerCase(Locale.ROOT).equals(w)) continue;
                // A button and its own label often both count as pressable: the same spot is one button.
                if (found != null && (around(found.box, i.box) || around(i.box, found.box))) continue;
                found = i;
                n++;
            }
            if (n == 1) return found;
        }
        return null;
    }
}
