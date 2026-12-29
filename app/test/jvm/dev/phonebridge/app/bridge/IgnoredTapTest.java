package dev.phonebridge.app.bridge;

import org.json.JSONObject;

/** Taps that reach the screen but that the app ignores: Android's file picker, and any app the second time. */
public final class IgnoredTapTest {
    static int pass, fail;
    static final String PICKER = "com.google.android.documentsui";

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static FakePhone.Window win;
    static FakePhone.Button a, b;

    static FakePhone.Button row(String name, int y, boolean picker) {
        FakePhone.Button r = new FakePhone.Button(name, "android.widget.LinearLayout", 0, y, 1080, y + 200);
        r.offers = true;
        r.holdActionOnly = r.deaf = picker;
        r.tapped = () -> win.buttons.add(new FakePhone.Button("Opened " + name, "android.widget.TextView", 40, 2000, 900, 2060));
        return r;
    }

    /** Two rows: as in Android's file picker, or ordinary ones. */
    static FakePhone phone(boolean picker) throws Exception {
        FakePhone p = new FakePhone();
        a = row("report.pdf", 400, picker);
        b = row("photo.jpg", 600, picker);
        win = p.add(new FakePhone.Window("Files", picker ? PICKER : "org.chat", 1, 0, 0, FakePhone.W, FakePhone.H).with(a, b));
        win.focused = true;
        return p;
    }

    static String tap(FakePhone p, String json) throws Exception { return FakePhone.text(p.tools.call("tap", new JSONObject(json))); }

    public static void main(String[] args) throws Exception {
        FakePhone p = phone(true);
        String t = FakePhone.text(p.tools.call("screen", new JSONObject()));
        check("a picker's row is listed as something to tap", t.contains("\"report.pdf\" {click,long}"));
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("picker, by name: pressed once, no touch: " + p.pressed + p.touches, a.presses == 1 && b.presses == 0 && p.touches.isEmpty() && t.startsWith("Tapped [") && t.contains("Opened report.pdf"));
        p = phone(true);
        p.tools.call("screen", new JSONObject());
        int id = -1;
        for (UiTree.Element e : p.dev.last.elements) if (e.text.equals("photo.jpg")) id = e.id;
        t = tap(p, "{\"element\":" + id + "}");
        check("by element id", b.presses == 1 && a.presses == 0 && p.touches.isEmpty() && t.contains("Opened photo.jpg"));
        p = phone(true);
        t = tap(p, "{\"x\":300,\"y\":700}");
        check("by position", b.presses == 1 && a.presses == 0 && p.touches.isEmpty() && t.contains("Opened photo.jpg"));
        p = phone(true);
        t = tap(p, "{\"text\":\"report.pdf\",\"long_press\":true}");
        check("press and hold", a.holds == 1 && a.presses == 0 && p.touches.isEmpty() && t.startsWith("Long-pressed"));
        p = phone(true);
        tap(p, "{\"text\":\"report.pdf\",\"observe\":false}");
        check("without looking afterwards", a.presses == 1 && p.touches.isEmpty());
        p = phone(true);
        a.holdActionOnly = false;
        a.actionOnly = true;
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("a row that offers the click only as an action too", a.presses == 1 && p.touches.isEmpty() && t.contains("Opened report.pdf"));
        p = phone(true);
        tap(p, "{\"text\":\"report.pdf\",\"double\":true}");
        check("a double tap stays a touch", a.presses == 0 && p.touches.size() == 1);
        // The picker's own small button inside a row is a control of its own.
        p = phone(true);
        FakePhone.Button preview = new FakePhone.Button("Preview", "android.widget.ImageButton", 900, 420, 1040, 580);
        preview.offers = true;
        win.with(preview);
        tap(p, "{\"x\":970,\"y\":500}");
        check("a button inside a row: that button, by touch", preview.taps == 1 && p.pressed.isEmpty());

        // The list moves between the reading and the press.
        p = phone(true);
        p.onPress = () -> { a.b = new int[]{0, 600, 1080, 800}; b.b = new int[]{0, 400, 1080, 600}; };
        tap(p, "{\"text\":\"report.pdf\"}");
        check("the row moved: the row now in its place isn't pressed", a.presses == 0 && b.presses == 0);
        // The row says no: then a touch, as before, and only one.
        p = phone(true);
        a.takesActions = false;
        a.deaf = false;
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("the row refuses the action: one touch instead", a.taps == 1 && p.touches.size() == 1 && t.contains("Opened report.pdf"));
        // It says no but does something.
        p = phone(true);
        a.takesActions = false;
        p.onPress = () -> win.with(new FakePhone.Button("Half open", "android.widget.TextView", 40, 1800, 900, 1860));
        tap(p, "{\"text\":\"report.pdf\"}");
        check("it refuses, yet the screen changed: no touch on top", p.touches.isEmpty());
        p = phone(true);
        a.late = true;
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("the app answers too late: not repeated, and said", a.presses == 1 && p.touches.isEmpty() && t.contains("may or may not have landed"));

        // Ordinary controls: a touch, as always.
        p = phone(false);
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("an ordinary row still gets a touch", a.taps == 1 && p.pressed.isEmpty() && t.startsWith("Tapped ["));
        // An ordinary-looking row that ignores touches (WhatsApp's share list, as seen on the phone).
        p = phone(false);
        a.deaf = true;
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("ignored: says so, touched once, nothing else tried by itself", t.startsWith("NOTHING CHANGED") && a.taps == 1 && a.presses == 0 && t.contains("send the same tap once more"));
        t = tap(p, "{\"text\":\"photo.jpg\",\"observe\":false}");
        check("another row in between gets its own touch", b.taps == 1 && b.presses == 0);
        p = phone(false);
        a.deaf = true;
        tap(p, "{\"text\":\"report.pdf\"}");
        p.tools.call("screen", new JSONObject());
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("the same tap again: the row's own click, once, no second touch", a.taps == 1 && a.presses == 1 && t.startsWith("Tapped [") && t.contains("Opened report.pdf"));
        p = phone(false);
        a.deaf = true;
        a.tapped = () -> {};
        tap(p, "{\"text\":\"report.pdf\"}");
        t = tap(p, "{\"text\":\"report.pdf\"}");
        check("both ways do nothing: says to stop trying", a.taps == 1 && a.presses == 1 && t.startsWith("NOTHING CHANGED") && t.contains("both changed nothing"));
        p = phone(false);
        a.deaf = true;
        tap(p, "{\"text\":\"report.pdf\"}");
        win.with(new FakePhone.Button("Something new", "android.widget.TextView", 40, 1500, 900, 1560));
        tap(p, "{\"text\":\"report.pdf\"}");
        check("the screen changed in between: a touch again", a.taps == 2 && a.presses == 0);
        // WhatsApp's row: the row itself has only a tick, the part that takes a tap lies inside it.
        p = phone(false);
        win.buttons.clear();
        FakePhone.Button text = row("Sam (You)", 400, false);
        text.deaf = true;
        text.b = new int[]{189, 420, 1000, 580};
        win.with(text);
        tap(p, "{\"x\":600,\"y\":500}");
        t = tap(p, "{\"x\":600,\"y\":500}");
        check("by position, the second time", text.taps == 1 && text.presses == 1 && t.contains("Opened"));
        // A page that may hide its changes: the first touch may have worked, so it isn't switched.
        p = phone(false);
        a.tapped = () -> {};
        FakePhone.Button pin = new FakePhone.Button("", "android.widget.EditText", 60, 1400, 1020, 1500);
        pin.password = true;
        win.with(pin);
        tap(p, "{\"text\":\"report.pdf\"}");
        tap(p, "{\"text\":\"report.pdf\"}");
        check("a page with a PIN: always a touch", a.taps == 2 && a.presses == 0);

        System.out.println("IgnoredTapTest: " + pass + " passed, " + fail + " failed");
        System.exit(fail > 0 ? 1 : 0);
    }
}
