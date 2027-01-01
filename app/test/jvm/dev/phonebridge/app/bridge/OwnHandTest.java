package dev.phonebridge.app.bridge;

import static android.view.MotionEvent.*;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;

/**
 * Only the person's own finger can make Thumbwire show an assistant more. The screen itself isn't
 * here: views need a real Android.
 */
public final class OwnHandTest {
    static int fail;

    static void check(String name, boolean ok) {
        if (!ok) fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static OwnHand after(int action, int tool, long at) {
        OwnHand h = new OwnHand();
        h.touched(ACTION_DOWN, tool, at - 50);
        h.touched(action, tool, at);
        return h;
    }

    /** A screen reader's press can be the person's double tap, or its answer to one that Thumbwire made. */
    static void screenReader() throws Exception {
        check("with a screen reader, its press is the person's", new OwnHand().now(5, true));
        boolean[] during = new boolean[1];
        int[] asked = new int[1];
        A11yApi phone = (A11yApi) java.lang.reflect.Proxy.newProxyInstance(OwnHandTest.class.getClassLoader(), new Class<?>[]{A11yApi.class}, (o, m, a) -> {
            if (m.getName().equals("available")) return true;
            asked[0]++;
            during[0] = new OwnHand().now(OwnHand.clock(), true); // the screen reader presses while the call runs
            return new JSONObject().put("ok", true);
        });
        A11yRouter r = new A11yRouter(phone, null);
        r.req("GET", "/state", null, 1000);
        check("reading the screen doesn't get in the person's way", during[0] && new OwnHand().now(OwnHand.clock(), true));
        r.req("POST", "/torch", null, 1000);
        check("nor does the torch", during[0] && new OwnHand().now(OwnHand.clock(), true));
        for (String path : new String[]{"/gesture", "/action", "/key", "/type", "/global", "/start"}) {
            r.req("POST", path, null, 1000);
            long t = OwnHand.clock();
            check("a press that comes of Thumbwire's " + path + " isn't the person's", !during[0] && !new OwnHand().now(t, true)
                    && !new OwnHand().now(t + OwnHand.ALONE_MS - 100, true));
            check("their own counts again once Thumbwire has been still, after " + path, new OwnHand().now(t + OwnHand.ALONE_MS + 100, true));
        }
        long t = OwnHand.clock();
        check("a finger that the app can see counts even then", after(ACTION_UP, TOOL_TYPE_FINGER, t).now(t + 10, true));
        A11yApi broken = (A11yApi) java.lang.reflect.Proxy.newProxyInstance(OwnHandTest.class.getClassLoader(), new Class<?>[]{A11yApi.class}, (o, m, a) -> {
            if (m.getName().equals("available")) return true;
            throw new java.io.IOException("gone");
        });
        try {
            new A11yRouter(broken, null).req("POST", "/gesture", null, 1000);
        } catch (java.io.IOException expected) {
        }
        t = OwnHand.clock();
        check("a press that failed halfway is over too", !new OwnHand().now(t, true) && new OwnHand().now(t + OwnHand.ALONE_MS + 100, true));

        // One touch to highlight, then two quick ones: how an assistant gets a screen reader to press for it. It hears why nothing happened.
        FakePhone p = new FakePhone();
        p.add(new FakePhone.Window("Thumbwire", "org.own", 1, 0, 0, 1080, 2340).with(new FakePhone.Button("One-time codes", "android.widget.CheckBox", 40, 300, 900, 400)));
        p.onGesture = () -> new OwnHand().now(OwnHand.clock(), false);
        String said = FakePhone.text(p.tools.call("swipe", new JSONObject("{\"strokes\":[{\"points\":[[400,350],[400,350]],\"start_ms\":0,\"duration_ms\":50},{\"points\":[[400,350],[400,350]],\"start_ms\":150,\"duration_ms\":50}]}")));
        check("a double touch made with swipe is told of the refusal: " + said.split("\n")[0], said.startsWith("NOT DONE: "));
        said = FakePhone.text(p.tools.call("screen", new JSONObject()));
        check("only that answer", !said.contains("own finger"));
    }

    public static void main(String[] args) throws Exception {
        check("a finger's tap counts", after(ACTION_UP, TOOL_TYPE_FINGER, 1000).now(1064, false));
        check("a pen's too", after(ACTION_UP, TOOL_TYPE_STYLUS, 1000).now(1064, false));
        check("a mouse's too", after(ACTION_UP, TOOL_TYPE_MOUSE, 1000).now(1064, false));
        check("a tap made by Thumbwire doesn't", !after(ACTION_UP, TOOL_TYPE_UNKNOWN, 1000).now(1064, false));
        check("a press with no touch at all doesn't", !new OwnHand().now(5, false));
        check("nor at the very start of the clock", !new OwnHand().now(0, false));
        check("a finger still on the screen isn't a tap", !after(ACTION_MOVE, TOOL_TYPE_FINGER, 1000).now(1010, false));
        check("a scroll taken over by the page isn't one", !after(ACTION_CANCEL, TOOL_TYPE_FINGER, 1000).now(1010, false));
        check("a tap from a while ago doesn't count for a press now", !after(ACTION_UP, TOOL_TYPE_FINGER, 1000).now(1900, false));
        OwnHand h = after(ACTION_UP, TOOL_TYPE_FINGER, 1000);
        check("one tap is good for one press", h.now(1010, false) && !h.now(1020, false));
        h = after(ACTION_UP, TOOL_TYPE_FINGER, 1000);
        h.touched(ACTION_UP, TOOL_TYPE_UNKNOWN, 1010);
        check("Thumbwire's tap right after the person's own doesn't count", !h.now(1020, false));
        screenReader();

        check("TalkBack helps", OwnHand.helps(Arrays.asList("dev.phonebridge.app", "com.google.android.marvin.talkback")));
        check("Voice Access helps", OwnHand.helps(Collections.singletonList("com.google.android.apps.accessibility.voiceaccess")));
        check("Thumbwire itself doesn't", !OwnHand.helps(Arrays.asList("dev.phonebridge.app", "dev.phonebridge.accessibility")));
        check("nor does a password manager or another app", !OwnHand.helps(Arrays.asList("com.x8bit.bitwarden", "org.other")));

        AppPolicy.Level n = AppPolicy.Level.NORMAL, l = AppPolicy.Level.LABELS, b = AppPolicy.Level.BLOCKED;
        check("showing more needs the finger", OwnHand.showsMore(b, l) && OwnHand.showsMore(b, n) && OwnHand.showsMore(l, n));
        check("hiding more doesn't", !OwnHand.showsMore(n, l) && !OwnHand.showsMore(l, b) && !OwnHand.showsMore(n, b) && !OwnHand.showsMore(b, b));

        // The assistant hears why, in the answer to that very tap.
        FakePhone p = new FakePhone();
        FakePhone.Button sw = new FakePhone.Button("One-time codes", "android.widget.CheckBox", 40, 300, 900, 400);
        p.add(new FakePhone.Window("Thumbwire", "org.own", 1, 0, 0, 1080, 2340).with(sw));
        String quiet = FakePhone.text(p.tools.call("tap", new JSONObject().put("text", "One-time codes")));
        check("nothing is said when nothing was refused", !quiet.contains("own finger"));
        long start = OwnHand.clock();
        new OwnHand().now(OwnHand.clock(), false);
        String said = OwnHand.refusedSince(start);
        check("a refusal is told, first thing: " + said.trim(), said.startsWith("NOT DONE: ") && said.endsWith("\n"));
        check("an earlier refusal isn't told again", OwnHand.refusedSince(OwnHand.clock() + 1).isEmpty());
        System.exit(fail == 0 ? 0 : 1);
    }
}
