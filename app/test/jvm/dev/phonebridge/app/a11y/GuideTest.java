package dev.phonebridge.app.a11y;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Setup's floating guide: what it points at, what it leaves alone, and that it never covers anything. */
public class GuideTest {
    static int failed;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failed++;
    }

    static GuidePage.Item words(String s, int... box) { return new GuidePage.Item(s, box, false, true); }
    static GuidePage.Item button(String s, int... box) { return new GuidePage.Item(s, box, true, true); }
    static GuidePage.Item grey(String s, int... box) { return new GuidePage.Item(s, box, true, false); }

    static List<GuidePage.Item> page(GuidePage.Item... i) { return new ArrayList<>(Arrays.asList(i)); }

    public static void main(String[] a) {
        GuidePage.Item title = words("Add custom connector", 60, 400, 900, 470), name = button("Thumbwire Private", 60, 520, 1020, 640),
                link = button("https://relay.example/x", 60, 700, 1020, 820), warn = words("Only use connectors you trust.", 60, 860, 1020, 980),
                cancel = button("Cancel", 500, 1040, 720, 1140), add = button("Add", 760, 1040, 1020, 1140);

        // The add form.
        GuidePage.Say s = GuidePage.ADD.find(page(title, name, link, warn, cancel, add));
        check("points at Add", s != null && s.at == add && s.title.equals("Tap Add"));
        s = GuidePage.ADD.find(page(title, name, link, warn, cancel, button("Continue", 760, 1040, 1020, 1140)));
        check("or at Continue, when that comes first", s != null && s.title.equals("Tap Continue"));
        check("not at a grey Add", GuidePage.ADD.find(page(title, name, link, grey("Add", 760, 1040, 1020, 1140))) == null);
        check("not on a page about something else", GuidePage.ADD.find(page(words("Shopping cart", 0, 0, 9, 9), add)) == null);
        check("not on another connector's form", GuidePage.ADD.find(page(title, button("Other", 60, 520, 1020, 640), add)) == null);
        check("two different Add buttons: neither", GuidePage.ADD.find(page(title, name, add, button("Add", 60, 1300, 300, 1400))) == null);
        s = GuidePage.ADD.find(page(title, name, add, button("Add", 770, 1050, 1010, 1130)));
        check("a button and its own label are one button", s != null && s.at == add);
        check("not at 'Add to cart' or 'Address'", GuidePage.ADD.find(page(title, name, button("Add to cart", 0, 0, 9, 9), button("Address", 0, 20, 9, 29))) == null);

        s = GuidePage.ADD_ALLOW.find(page(title, name, warn, cancel, button("Continue", 760, 1040, 1020, 1140)));
        check("with Allow to come: nothing left to fill in", s != null && s.title.equals("Tap Continue") && s.sub.equals("Everything is already filled in"));
        s = GuidePage.ADD_ALLOW.find(page(title, name, button("Sign in now", 60, 860, 1020, 940), button("No sign in", 60, 950, 1020, 1030), add));
        check("and where the form offers the choice, which one", s != null && s.at == add && s.sub.contains("Sign in now"));

        // Always allow.
        GuidePage.Item conns = words("Connectors", 60, 300, 500, 380);
        s = GuidePage.ALWAYS_ALLOW.find(page(conns, button("Gmail", 60, 420, 1020, 540), name));
        check("points at Thumbwire in the list", s != null && s.at == name && s.title.equals("Tap Thumbwire"));
        GuidePage.Item always = button("Always allow", 60, 1300, 1020, 1400);
        s = GuidePage.ALWAYS_ALLOW.find(page(conns, name, always));
        check("then at Always allow", s != null && s.at == always);
        check("never at another connector's Always allow", GuidePage.ALWAYS_ALLOW.find(page(conns, words("Gmail", 0, 0, 9, 9), always)) == null);
        check("two Always allow buttons, one Thumbwire: the row, not a guess", GuidePage.ALWAYS_ALLOW.find(page(conns, name, always, button("Always allow", 60, 1500, 1020, 1600))).at == name);
        check("nothing on an empty page", GuidePage.ADD.find(page()) == null && GuidePage.ALWAYS_ALLOW.find(page()) == null);

        // Where it goes.
        int[] area = {0, 100, 1080, 2300};
        List<GuidePage.Item> p = page(title, name, link, warn, cancel, add);
        GuidePlace g = GuidePlace.beside(area, add.box, GuidePage.clear(p, add), 700, 170, 10);
        check("below the button, arrow up", g != null && g.y == 1150 && g.arrow == -1);
        check("inside the screen at the right edge", g != null && g.x + 700 <= 1080);
        p.add(words("Terms apply", 60, 1200, 1020, 1300));
        g = GuidePlace.beside(area, add.box, GuidePage.clear(p, add), 700, 170, 10);
        check("words below and above it: along the bottom, no arrow", g != null && g.arrow == 0 && g.y == 2300 - 10 - 170);
        g = GuidePlace.beside(new int[]{0, 100, 1080, 1320}, add.box, GuidePage.clear(p, add), 700, 170, 10);
        check("no free room: no bubble", g == null);
        g = GuidePlace.beside(area, new int[]{60, 2100, 1020, 2220}, Collections.emptyList(), 700, 170, 10);
        check("a button at the bottom: above it, arrow down", g != null && g.arrow == 1 && g.y == 2100 - 10 - 170);
        check("a box around the button isn't kept clear", GuidePage.clear(page(button("", 0, 300, 1080, 1200), add), add).isEmpty());
        check("the warning is", GuidePage.clear(p, add).contains(warn.box) && GuidePage.clear(p, add).contains(cancel.box));

        // Whatever the page looks like, the bubble never lies over the button, a word or another button.
        Random r = new Random(7);
        boolean clean = true;
        int shown = 0;
        for (int i = 0; i < 20000; i++) {
            List<int[]> clear = new ArrayList<>();
            for (int n = r.nextInt(8); n > 0; n--) clear.add(box(r));
            int[] t = box(r);
            int w = 300 + r.nextInt(700), h = 100 + r.nextInt(200);
            GuidePlace q = GuidePlace.beside(area, t, clear, w, h, 10);
            if (q == null) continue;
            shown++;
            int[] me = {q.x, q.y, q.x + w, q.y + h};
            clean &= !GuidePlace.meet(me, t) && me[0] >= 0 && me[1] >= 100 && me[2] <= 1080 && me[3] <= 2300;
            for (int[] c : clear) clean &= !GuidePlace.meet(me, c);
        }
        check("20,000 made-up pages, never over anything (" + shown + " with room)", clean && shown > 1000);

        // Its own window.
        check("knows its own window", Guide.isMine(4, Guide.TITLE) && !Guide.isMine(1, Guide.TITLE) && !Guide.isMine(4, "Other") && !Guide.isMine(4, null));

        if (failed > 0) System.exit(1);
    }

    static int[] box(Random r) {
        int x = r.nextInt(900), y = 100 + r.nextInt(2000);
        return new int[]{x, y, Math.min(1080, x + 40 + r.nextInt(900)), Math.min(2300, y + 30 + r.nextInt(200))};
    }
}
