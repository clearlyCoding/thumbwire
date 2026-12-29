package dev.phonebridge.app.a11y;

import java.util.List;

/**
 * Where the guide's bubble goes: beside the button it points at, never over it, nor over anything else
 * on the page that can be read or pressed. Boxes are {left, top, right, bottom}. Plain Java, for tests.
 */
final class GuidePlace {
    /** The bubble's left and top corner, and which way its arrow points: -1 up (it sits below), 1 down, 0 none. */
    final int x, y, arrow;

    private GuidePlace(int x, int y, int arrow) {
        this.x = x;
        this.y = y;
        this.arrow = arrow;
    }

    /**
     * Below the target, else above it, else along the bottom without an arrow, else null: then there is
     * no room, and no bubble is better than one over the page's own words. The top isn't tried: that's
     * where a browser shows which site this is.
     * @param area   the part of the screen the page has
     * @param target the button, or null when it wasn't found
     * @param clear  boxes to keep clear
     */
    static GuidePlace beside(int[] area, int[] target, List<int[]> clear, int w, int h, int gap) {
        if (w > area[2] - area[0] || h > area[3] - area[1]) return null;
        if (target != null) {
            int x = Math.max(area[0], Math.min(area[2] - w, (target[0] + target[2]) / 2 - w / 2));
            GuidePlace below = new GuidePlace(x, target[3] + gap, -1), above = new GuidePlace(x, target[1] - gap - h, 1);
            if (below.fits(area, target, clear, w, h)) return below;
            if (above.fits(area, target, clear, w, h)) return above;
        }
        GuidePlace bottom = new GuidePlace(area[0] + (area[2] - area[0] - w) / 2, area[3] - gap - h, 0);
        return bottom.fits(area, target, clear, w, h) ? bottom : null;
    }

    private boolean fits(int[] area, int[] target, List<int[]> clear, int w, int h) {
        int[] me = {x, y, x + w, y + h};
        if (me[0] < area[0] || me[1] < area[1] || me[2] > area[2] || me[3] > area[3]) return false;
        if (target != null && meet(me, target)) return false;
        for (int[] c : clear) if (meet(me, c)) return false;
        return true;
    }

    static boolean meet(int[] a, int[] b) {
        return a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3];
    }
}
