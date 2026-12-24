package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Claude's call card over another app: spotted, swiped aside before a touch and checked to be gone;
 * other apps' floating windows stay; a card that won't move is never tapped through. The screen
 * here is a stand-in: no real call card was available to record.
 */
public final class CallCardTest {
    static int pass, fail;
    static final String DUET = "com.anthropic.aibo", CLAUDE = "com.anthropic.claude", MAPS = "com.google.android.apps.maps";
    static final String FULL = "[0,0][1080,2400]", CORNER = "[600,1700][1040,1950]", TOP = "[20,60][1060,360]";

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static int ids = 1;

    static JSONObject win(String pkg, String type, String bounds, boolean focused, boolean pip) throws Exception {
        JSONObject w = new JSONObject().put("id", ids++).put("title", "").put("type", type).put("bounds", bounds)
                .put("active", focused).put("focused", focused).put("layer", focused ? 1 : 5).put("package", pkg);
        return pip ? w.put("pip", true) : w;
    }

    static JSONObject home() throws Exception { return win("com.sec.android.app.launcher", "TYPE_APPLICATION", FULL, true, false); }

    static JSONObject pip(String pkg, String bounds) throws Exception { return win(pkg, "TYPE_APPLICATION", bounds, false, true); }

    static JSONObject popUp(String bounds, String... texts) throws Exception {
        JSONArray kids = new JSONArray();
        for (String t : texts) kids.put(new JSONObject().put("package", "com.android.systemui").put("text", t));
        return win("com.android.systemui", "TYPE_SYSTEM", bounds, false, false)
                .put("root", new JSONObject().put("package", "com.android.systemui").put("children", kids));
    }

    static JSONObject data(JSONObject... wins) throws Exception {
        JSONArray a = new JSONArray();
        for (JSONObject w : wins) a.put(w);
        return new JSONObject().put("ok", true).put("windows", a).put("size", new JSONArray().put(1080).put(2400));
    }

    static JSONObject note(String pkg, String category, boolean ongoing, String title, String text) throws Exception {
        return new JSONObject().put("package", pkg).put("key", title).put("category", category).put("ongoing", ongoing)
                .put("title", title).put("text", text);
    }

    static Map<String, Object> rec(JSONObject n) { return Parse.listenerNotifications(new JSONArray().put(n)).get(0); }

    /** A phone with the given windows; a swipe that starts on a movable one takes it off the screen (or to a sliver at the side). */
    static final class Phone implements A11yApi {
        final List<JSONObject> wins = new ArrayList<>();
        final JSONArray notes = new JSONArray();
        final List<int[]> swipes = new ArrayList<>();
        boolean moves = true, tucks, oldHelper;

        Phone(JSONObject... w) { for (JSONObject x : w) wins.add(x); }

        @Override public boolean available() { return true; }
        @Override public void forget() {}
        @Override public Raw raw(String m, String p, JSONObject b, int t) throws IOException { throw new IOException("no"); }

        @Override public JSONObject req(String method, String path, JSONObject body, int timeoutMs) throws IOException {
            try {
                switch (path) {
                    case "/windows":
                        if (oldHelper) throw new IOException("no such endpoint GET /windows");
                        return data(wins.toArray(new JSONObject[0]));
                    case "/tree": return data(wins.toArray(new JSONObject[0]));
                    case "/notifications": return new JSONObject().put("ok", true).put("notifications", notes);
                    case "/gesture": {
                        JSONArray p = body.getJSONArray("strokes").getJSONObject(0).getJSONArray("points");
                        JSONArray a = p.getJSONArray(0), z = p.getJSONArray(p.length() - 1);
                        swipes.add(new int[]{a.getInt(0), a.getInt(1), z.getInt(0), z.getInt(1)});
                        for (int i = wins.size() - 1; moves && i > 0; i--)
                            if (UiTree.inside(a.getInt(0), a.getInt(1), UiTree.parseBounds(wins.get(i).getString("bounds")))) {
                                if (tucks) wins.get(i).put("bounds", "[1000,1700][1440,1950]"); else wins.remove(i);
                                break;
                            }
                        return new JSONObject().put("ok", true).put("outcome", "completed");
                    }
                    default: throw new IOException("unexpected " + path);
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }

    static CallCard on(Phone p) {
        CallCard c = new CallCard(new Device(null, p), pkg -> true);
        c.begin();
        return c;
    }

    static String refusal(CallCard c, int x, int y, boolean position) {
        try {
            if (position) c.notWhereItWas(x, y); else c.notUnder(x, y);
            return "";
        } catch (Tools.Bad e) {
            return e.getMessage();
        }
    }

    public static void main(String[] args) throws Exception {
        CallCard.goneMs = 200;

        // Spotting it.
        CallCard.Card c = CallCard.floating(data(home(), pip(DUET, CORNER)));
        check("Duet's floating window over the home screen is the card", c != null && c.pkg.equals(DUET) && c.b[0] == 600);
        check("the Claude app's too", CallCard.floating(data(home(), pip(CLAUDE, CORNER))) != null);
        check("Duet drawn over other apps (a system window)", CallCard.floating(data(home(), win(DUET, "TYPE_SYSTEM", TOP, false, false))) != null);
        check("Maps' floating window isn't", CallCard.floating(data(home(), pip(MAPS, CORNER))) == null);
        check("a video's floating window isn't", CallCard.floating(data(home(), pip("com.google.android.youtube", CORNER))) == null);
        check("another app's bubble isn't", CallCard.floating(data(home(), win("com.facebook.orca", "TYPE_SYSTEM", CORNER, false, false))) == null);
        check("Duet itself in front isn't", CallCard.floating(data(win(DUET, "TYPE_APPLICATION", FULL, true, false))) == null);
        check("Duet beside another app (split screen) isn't", CallCard.floating(data(home(), win(DUET, "TYPE_APPLICATION", "[0,1200][1080,2400]", false, false))) == null);
        check("nor a floating window while its own app is in front",
                CallCard.floating(data(win(DUET, "TYPE_APPLICATION", FULL, true, false), pip(DUET, CORNER))) == null);
        check("already tucked away at the side: nothing to do", CallCard.floating(data(home(), pip(DUET, "[1000,1700][1440,1950]"))) == null);
        check("a window whose app is unknown is left alone", CallCard.floating(data(home(), pip("", CORNER))) == null);

        // The call as a pop-up notification.
        JSONObject call = note(DUET, "call", true, "Claude", "Voice call"), ask = note(DUET, "msg", false, "Claude", "Allow Thumbwire?");
        check("Duet's call notification counts", CallCard.isCall(rec(call)));
        check("the Claude app's ongoing voice notification counts", CallCard.isCall(rec(note(CLAUDE, "service", true, "Claude is listening", ""))));
        check("an approval request doesn't", !CallCard.isCall(rec(ask)));
        check("a message about a call doesn't", !CallCard.isCall(rec(note(DUET, "msg", false, "Claude", "Your call with Sam is at 3"))));
        check("a phone call doesn't", !CallCard.isCall(rec(note("com.samsung.android.incallui", "call", true, "Sam", "Incoming call"))));
        List<Map<String, Object>> calls = new ArrayList<>();
        calls.add(rec(call));
        check("its pop-up is the card", CallCard.popUp(data(home(), popUp(TOP, "Claude", "Voice call", "End")), calls) != null);
        check("an approval popped up during the call isn't", CallCard.popUp(data(home(), popUp(TOP, "Claude", "Allow Thumbwire?", "Allow")), calls) == null);
        check("the status bar isn't", CallCard.popUps(data(home(), popUp("[0,0][1080,90]", "Claude", "Voice call"))).isEmpty());
        check("the open shade isn't", CallCard.popUps(data(home(), popUp(FULL, "Claude", "Voice call"))).isEmpty());

        // Which way it goes: past the side by more than half its width, never down to Android's close target.
        int[] r = CallCard.swipe(CallCard.floating(data(home(), pip(DUET, CORNER))));
        check("card on the right: held inside it, off the right side, level", r[0] > 600 && r[0] < 820 && r[2] == 1079 && r[1] == r[3]);
        int[] l = CallCard.swipe(CallCard.floating(data(home(), pip(DUET, "[40,1700][480,1950]"))));
        check("card on the left: off the left side, level", l[0] > 260 && l[0] < 480 && l[2] == 0 && l[1] == l[3]);
        int[] up = CallCard.swipe(CallCard.popUp(data(home(), popUp(TOP, "Claude", "Voice call")), calls));
        check("pop-up: straight up", up[0] == up[2] && up[3] == 0 && up[1] > 60);

        // Before a touch: swiped aside, checked, and only then on.
        Phone p = new Phone(home(), pip(DUET, CORNER), pip(MAPS, "[40,300][480,550]"));
        CallCard card = on(p);
        card.clear();
        check("one swipe, card gone, Maps still there", p.swipes.size() == 1 && p.wins.size() == 2 && p.wins.get(1).getString("package").equals(MAPS));
        check("the reply says so", String.valueOf(card.note()).contains("Swiped the Claude call card"));
        check("a position picked under the card isn't tapped blindly", refusal(card, 800, 1800, true).contains("Read the screen again"));
        check("an element of the app under it is fine", refusal(card, 800, 1800, false).isEmpty());
        check("a position elsewhere is fine", refusal(card, 200, 1000, true).isEmpty());
        card.begin();
        card.clear();
        check("next call: nothing to swipe or say", p.swipes.size() == 1 && card.note() == null && refusal(card, 800, 1800, true).isEmpty());

        p = new Phone(home(), pip(DUET, CORNER));
        p.tucks = true;
        card = on(p);
        card.clear();
        check("tucked away at the side counts as gone", p.swipes.size() == 1 && !card.covers(1030, 1800));

        p = new Phone(home(), popUp(TOP, "Claude", "Voice call", "End"));
        p.notes.put(call).put(ask);
        card = on(p);
        card.clear();
        check("call pop-up swiped away", p.swipes.size() == 1 && p.wins.size() == 1);

        p = new Phone(home(), popUp(TOP, "Claude", "Allow Thumbwire?", "Allow"));
        p.notes.put(call).put(ask);
        card = on(p);
        card.clear();
        check("approval pop-up left for the user", p.swipes.isEmpty() && p.wins.size() == 2);

        // It won't go.
        p = new Phone(home(), pip(DUET, CORNER));
        p.moves = false;
        card = on(p);
        card.clear();
        check("tries twice, then stops", p.swipes.size() == 2);
        check("doesn't tap through it", refusal(card, 800, 1800, false).contains("wouldn't move aside"));
        check("the rest of the screen still works", refusal(card, 200, 1000, true).isEmpty());
        check("the reply says it's still there", String.valueOf(card.note()).contains("wouldn't move aside"));
        card.begin();
        card.clear();
        check("next call: not swiped again at once, still not tapped through", p.swipes.size() == 2 && !refusal(card, 800, 1800, false).isEmpty());
        p.wins.remove(1);
        card.begin();
        card.clear();
        check("the user swiped it away: taps work again", refusal(card, 800, 1800, true).isEmpty() && card.note() == null);

        // Privacy: an app the user blocked isn't touched.
        p = new Phone(home(), pip(DUET, CORNER));
        card = new CallCard(new Device(null, p), pkg -> !pkg.equals(DUET));
        card.begin();
        card.clear();
        check("blocked in privacy settings: not swiped, not tapped through", p.swipes.isEmpty() && card.covers(800, 1800));

        // Nothing to do, or no way to tell.
        p = new Phone(home(), pip(MAPS, CORNER));
        card = on(p);
        card.clear();
        check("only Maps floating: no swipe, no note", p.swipes.isEmpty() && card.note() == null && !card.covers(800, 1800));
        p = new Phone(home(), pip(DUET, CORNER));
        p.oldHelper = true;
        card = on(p);
        card.clear();
        check("1.0's helper can't list windows: works as before", p.swipes.isEmpty() && card.note() == null);

        // The card isn't the app in front.
        JSONObject active = pip(DUET, CORNER).put("active", true).put("root", new JSONObject().put("package", DUET));
        JSONObject app = win(MAPS, "TYPE_APPLICATION", FULL, true, false).put("root", new JSONObject().put("package", MAPS));
        check("screen read names the app under the card", UiTree.fromCompanion(data(active, app), false).focusPkg.equals(MAPS));

        System.out.println("CallCardTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
