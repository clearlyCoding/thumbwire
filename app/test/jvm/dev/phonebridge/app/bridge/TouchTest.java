package dev.phonebridge.app.bridge;

import org.json.JSONObject;

/** The real tap tool on a pretend phone: under a floating window, and when a tap changes nothing. */
public final class TouchTest {
    static int pass, fail;
    static final String CHAT = "org.chat", MAPS = "com.google.android.apps.maps";

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static FakePhone.Button send;
    static FakePhone.Window chat, maps;

    static FakePhone phone(int[] sendAt, int[] mapsAt, FakePhone.Button... more) throws Exception {
        FakePhone p = new FakePhone();
        send = new FakePhone.Button("Send", "android.widget.Button", sendAt);
        chat = p.add(new FakePhone.Window("Chat", CHAT, 1, 0, 0, FakePhone.W, FakePhone.H).with(send).with(more));
        chat.focused = true;
        send.tapped = () -> chat.buttons.add(new FakePhone.Button("Sent " + send.taps, "android.widget.TextView", 40, 300 + 60 * send.taps, 400, 350 + 60 * send.taps));
        if (mapsAt != null) {
            maps = p.add(new FakePhone.Window("Maps", MAPS, 5, mapsAt));
            maps.pip = true;
        }
        return p;
    }

    static JSONObject tap(FakePhone p, String json) throws Exception { return p.tools.call("tap", new JSONObject(json)); }

    static boolean err(JSONObject r) { return r.optBoolean("isError"); }

    public static void main(String[] args) throws Exception {
        int[] sendAt = {900, 2150, 1040, 2290}, over = {630, 1900, 1053, 2300};

        FakePhone p = phone(sendAt, null);
        JSONObject r = tap(p, "{\"text\":\"Send\"}");
        String t = FakePhone.text(r);
        check("nothing floating: one tap, on the button's middle", send.taps == 1 && p.touches.toString().equals("[tap 970,2220]") && t.startsWith("Tapped [") && t.contains("Sent 1"));

        // The case from the spec: Send under the Maps window works the first time.
        p = phone(sendAt, over);
        r = tap(p, "{\"text\":\"Send\"}");
        t = FakePhone.text(r);
        check("Send under Maps: works the first time, once: " + p.touches, !err(r) && send.taps == 1 && maps.taps == 0);
        check("and the reply says the window was moved", t.startsWith("(Moved the floating window Maps out of the way first.)") && t.contains("Tapped"));
        check("the window is still there, whole", p.windows.contains(maps) && maps.b[0] >= 0 && maps.b[2] <= FakePhone.W && maps.b[1] >= 100);
        check("and off the button", UiTree.intersect(maps.b, sendAt) == null);
        r = tap(p, "{\"text\":\"Send\"}");
        check("next tap: nothing to move any more", send.taps == 2 && !FakePhone.text(r).contains("Moved") );

        p = phone(sendAt, over);
        p.tools.call("screen", new JSONObject());
        int id = -1;
        for (UiTree.Element e : p.dev.last.elements) if (e.text.equals("Send")) id = e.id;
        r = tap(p, "{\"element\":" + id + "}");
        check("the same by element id", !err(r) && send.taps == 1 && maps.taps == 0);

        p = phone(new int[]{800, 2150, 1060, 2290}, new int[]{630, 1900, 950, 2300});
        r = tap(p, "{\"text\":\"Send\"}");
        check("half covered over its middle: the free part is tapped, nothing moved: " + p.touches, send.taps == 1 && maps.taps == 0 && p.touches.size() == 1 && !FakePhone.text(r).contains("Moved"));

        // Android takes a touch just outside a small window as resizing it.
        p = phone(sendAt, new int[]{630, 1900, 960, 2300});
        r = tap(p, "{\"text\":\"Send\"}");
        check("close to the window's edge: not touched there, moved first: " + p.touches, !err(r) && send.taps == 1 && p.touches.size() == 2 && FakePhone.text(r).contains("Moved")
                && UiTree.intersect(new int[]{maps.b[0] - Floating.RIM, maps.b[1] - Floating.RIM, maps.b[2] + Floating.RIM, maps.b[3] + Floating.RIM}, sendAt) == null);

        // A wide row whose free part holds another button: never that one.
        FakePhone.Button delete = new FakePhone.Button("Delete", "android.widget.ImageButton", 0, 2150, 380, 2290);
        p = phone(new int[]{0, 2150, 1080, 2290}, new int[]{400, 1900, 1053, 2300}, delete);
        r = tap(p, "{\"text\":\"Send\"}");
        check("a row's other button in the free part is never touched: " + p.touches, delete.taps == 0 && send.taps == 1 && maps.taps == 0);

        p = phone(sendAt, over);
        maps.movable = false;
        r = tap(p, "{\"text\":\"Send\"}");
        t = FakePhone.text(r);
        check("a window that won't move: refused with the reason, nothing tapped", err(r) && send.taps == 0 && maps.taps == 0 && t.contains("Maps") && t.contains("touched nothing"));
        check("after two tries at most", p.touches.size() == 2);

        p = phone(sendAt, over);
        maps.pip = false;
        r = tap(p, "{\"text\":\"Send\"}");
        check("another app's pop-up window (not picture-in-picture): never dragged, refused", err(r) && p.touches.isEmpty());

        p = phone(sendAt, over);
        p.tools.policy.set(MAPS, AppPolicy.Level.BLOCKED);
        r = tap(p, "{\"text\":\"Send\"}");
        check("a blocked app's window isn't moved either", err(r) && p.touches.isEmpty());

        // It comes back over the button while it is being moved away: not tapped through.
        FakePhone q = phone(sendAt, over);
        q.onGesture = () -> { };
        maps.movable = false;
        r = tap(q, "{\"x\":970,\"y\":2220}");
        check("a position is still refused first, as before", err(r) && q.touches.isEmpty());
        r = tap(q, "{\"x\":970,\"y\":2220}");
        check("and the same again means the window itself", !err(r) && maps.taps == 1 && send.taps == 0 && !FakePhone.text(r).contains("NOTHING CHANGED"));

        // A slider: another spot would mean another value.
        p = phone(new int[]{0, 2350, 100, 2399}, new int[]{400, 1000, 1053, 1400});
        FakePhone.Button vol = new FakePhone.Button("Volume", "android.widget.SeekBar", 0, 1150, 1080, 1250);
        chat.with(vol);
        r = tap(p, "{\"text\":\"Volume\"}");
        check("a slider: the window moves, the spot stays: " + p.touches, vol.taps == 1 && p.touches.size() == 2 && p.touches.get(1).equals("tap 540,1200"));

        // Where a drag may end: never on Android's X at the bottom, never off the screen, never over the button.
        int bad = 0, none = 0;
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 20000; i++) {
            int ww = 300 + rnd.nextInt(500), wh = 200 + rnd.nextInt(600), x = rnd.nextBoolean() ? 27 : 1080 - 27 - ww, y = 100 + rnd.nextInt(2300 - wh);
            int bw = 60 + rnd.nextInt(1000), bh = 60 + rnd.nextInt(240), bx = rnd.nextInt(1080 - bw), by = rnd.nextInt(2400 - bh);
            int[] w = {x, y, x + ww, y + wh}, b = {bx, by, bx + bw, by + bh};
            if (UiTree.intersect(w, b) == null) continue;
            int[] g = Floating.drag(w, b, new int[]{1080, 2400});
            if (g == null) { none++; continue; }
            int[] at = {w[0] + g[2] - g[0], w[1] + g[3] - g[1], w[2] + g[2] - g[0], w[3] + g[3] - g[1]};
            if (UiTree.intersect(at, b) != null || at[0] < 0 || at[2] > 1080 || at[1] < 100 || at[3] > 1800) bad++;
        }
        check("20,000 places: never dropped on the button, off the screen or on Android's X (no room in " + none + ")", bad == 0 && none < 200);

        // "Tapped" only when something happened.
        p = phone(sendAt, null);
        send.tapped = () -> {};
        r = tap(p, "{\"text\":\"Send\"}");
        t = FakePhone.text(r);
        check("a tap that changed nothing says so first", t.startsWith("NOTHING CHANGED on the screen after Thumbwire touched [") && t.contains("Screen now:") && send.taps == 1);
        r = tap(p, "{\"text\":\"Send\",\"observe\":false}");
        check("without looking, it doesn't claim more than it knows", FakePhone.text(r).contains("Not checked"));
        // Pages that don't show Thumbwire everything: it doesn't claim that nothing happened.
        p = phone(sendAt, null);
        send.tapped = () -> {};
        FakePhone.Button pin = new FakePhone.Button("", "android.widget.EditText", 60, 400, 1020, 500);
        pin.password = true;
        chat.with(pin);
        t = FakePhone.text(tap(p, "{\"text\":\"Send\"}"));
        check("a PIN pad: no change seen isn't nothing changed", t.contains("may well have worked") && !t.contains("NOTHING CHANGED"));
        p = phone(sendAt, null);
        for (int i = 0; i < 200; i++) chat.with(new FakePhone.Button("Row " + i, "android.widget.TextView", 40, 200 + i * 5, 400, 204 + i * 5));
        send.tapped = () -> chat.with(new FakePhone.Button("Sent", "android.widget.TextView", 40, 1300, 400, 1350));
        t = FakePhone.text(tap(p, "{\"text\":\"Send\"}"));
        check("a change far down a long page is seen", t.startsWith("Tapped ["));
        p = phone(sendAt, null);
        p.windows.get(0).buttons.clear();
        p.tools.call("screen", new JSONObject());
        long t0 = System.nanoTime();
        t = FakePhone.text(tap(p, "{\"x\":500,\"y\":1000}"));
        long took = RelayClient.ms(System.nanoTime() - t0);
        check("a page with nothing to read (a game): no claim, and no long wait (" + took + " ms)", !t.contains("NOTHING CHANGED") && !t.contains("unchanged") && took < 5000);

        // A floating window whose app Android doesn't name isn't dragged about.
        p = phone(sendAt, over);
        maps.pkg = "";
        r = tap(p, "{\"text\":\"Send\"}");
        check("a floating window of an unknown app isn't moved", err(r) && p.touches.isEmpty());

        // A map moving in its own small window isn't the button's doing.
        p = phone(sendAt, new int[]{27, 200, 450, 600});
        send.tapped = () -> maps.buttons.add(new FakePhone.Button("400 m", "android.widget.TextView", 40, 220, 200, 260));
        r = tap(p, "{\"text\":\"Send\"}");
        check("a change only in the floating window doesn't count", FakePhone.text(r).startsWith("NOTHING CHANGED"));

        // Scrolling beside it.
        p = phone(sendAt, new int[]{400, 1400, 1053, 2100});
        r = p.tools.call("scroll", new JSONObject("{\"direction\":\"down\",\"observe\":false}"));
        check("scroll: beside the window: " + p.touches, !err(r) && p.touches.size() == 1 && p.touches.get(0).startsWith("drag 270,"));

        System.out.println("TouchTest: " + pass + " passed, " + fail + " failed");
        System.exit(fail > 0 ? 1 : 0);
    }
}
