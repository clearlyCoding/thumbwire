package dev.phonebridge.app.bridge;

import java.util.Arrays;
import java.util.Collections;
import java.util.function.Function;

import dev.phonebridge.app.bridge.SetupFlow.Auto;
import dev.phonebridge.app.bridge.SetupFlow.Landed;
import dev.phonebridge.app.bridge.SetupFlow.Screen;

/** The first setup: which screen comes next, what opens by itself, and what "It works" says. */
public class SetupFlowTest {
    static int failed;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failed++;
    }

    static SetupFlow.State fresh() { return new SetupFlow.State(); }

    static String line(long t, String tool, String args, String status) {
        return "{\"t\":" + t + ",\"tool\":\"" + tool + "\",\"args\":" + args + ",\"status\":\"" + status + "\"}";
    }

    public static void main(String[] a) {
        // A new person, from the first screen to the last.
        SetupFlow.State s = fresh();
        check("a new phone starts with the one start screen", SetupFlow.next(s) == Screen.START);
        s.tries = 1;
        check("switch still off after a try, Android 13+: the blocked screen", SetupFlow.next(s) == Screen.BLOCKED);
        s.sdk = 32;
        check("Android 12 never blocks it, so the start screen stays", SetupFlow.next(s) == Screen.START);
        s.sdk = 36;
        s.advancedProtection = true;
        check("Advanced Protection: no unlock steps that can't work", SetupFlow.next(s) == Screen.START);
        s.advancedProtection = false;
        s.on = true;
        check("switch on: the battery question is next, not notifications", SetupFlow.next(s) == Screen.KEEP_RUNNING);
        s.battery = true;
        check("battery allowed: connect", SetupFlow.next(s) == Screen.CONNECT);
        s.battery = false;
        s.skipBattery = true;
        check("battery skipped: connect", SetupFlow.next(s) == Screen.CONNECT);
        s.setupDone = true;
        s.proof = SetupFlow.WAITING;
        check("still connect until the assistant reaches the phone", SetupFlow.next(s) == Screen.CONNECT);
        s.connected = s.allowPending = true;
        check("connected: Always allow", SetupFlow.next(s) == Screen.ALWAYS_ALLOW);
        s.proof = SetupFlow.DONE;
        check("Claude: Always allow stays until it's done, even after a first action", SetupFlow.next(s) == Screen.ALWAYS_ALLOW);
        s.chatGpt = true;
        check("ChatGPT: a first action answers the how-to-start step", SetupFlow.next(s) == Screen.WORKS);
        s.chatGpt = false;
        s.allowPending = false;
        s.proof = SetupFlow.WAITING;
        check("then try it out", SetupFlow.next(s) == Screen.TRY);
        s.proof = SetupFlow.DONE;
        check("then it works", SetupFlow.next(s) == Screen.WORKS);
        s.proof = SetupFlow.NONE;
        check("then home", SetupFlow.next(s) == Screen.HOME);

        SetupFlow.State old = fresh();
        old.setupDone = old.connected = true;
        check("a phone set up before an update goes straight home", SetupFlow.next(old) == Screen.HOME);
        old.tries = 3;
        check("switch turned off later: home (which says so), not the first setup", SetupFlow.next(old) == Screen.HOME);

        check("steps 1, 2, 3", SetupFlow.step(Screen.BLOCKED) == 1 && SetupFlow.step(Screen.KEEP_RUNNING) == 2 && SetupFlow.step(Screen.ALWAYS_ALLOW) == 3 && SetupFlow.step(Screen.HOME) == 0);

        // What opens by itself.
        check("the battery question opens by itself once", SetupFlow.auto(Screen.KEEP_RUNNING, false, false) == Auto.BATTERY_QUESTION
                && SetupFlow.auto(Screen.KEEP_RUNNING, true, false) == Auto.NOTHING);
        check("back from Unlock it: the switch again", SetupFlow.auto(Screen.BLOCKED, false, true) == Auto.SWITCH_AGAIN);
        check("the blocked screen alone opens nothing", SetupFlow.auto(Screen.BLOCKED, false, false) == Auto.NOTHING);
        boolean none = true;
        for (Screen x : Screen.values()) if (x != Screen.KEEP_RUNNING && x != Screen.BLOCKED) none &= SetupFlow.auto(x, false, true) == Auto.NOTHING;
        check("no other screen opens anything", none);

        // Coming back by itself.
        check("comes back when its own button sent them", SetupFlow.comeBack(1000, 61_000));
        check("not when they flipped the switch on their own", !SetupFlow.comeBack(0, 61_000));
        check("not long afterwards", !SetupFlow.comeBack(1000, 1000 + SetupFlow.COME_BACK_MS));
        check("not when the clock went back", !SetupFlow.comeBack(2000, 1000));

        // The short messages.
        check("on its own switch", SetupFlow.switchHint(Landed.OWN_SWITCH, true).equals("Turn the switch on"));
        check("on the list", SetupFlow.switchHint(Landed.LIST, true).equals("Tap Thumbwire, then the switch"));
        check("on Samsung's first page", SetupFlow.switchHint(Landed.ACCESSIBILITY, true).contains("Installed apps"));
        check("only Samsung has Installed apps", !SetupFlow.switchHint(Landed.ACCESSIBILITY, false).contains("Installed apps"));
        boolean two = SetupFlow.UNLOCK_HINT.length() <= 60;
        for (Landed l : Landed.values()) two &= SetupFlow.switchHint(l, true).length() <= 60;
        check("every message fits the two lines Android gives it", two);

        // "It works."
        Function<String, String> app = p -> p.equals("com.google.android.apps.maps") ? "Maps" : p;
        String maps = "{\"app\":\"com.google.android.apps.maps\"}";
        check("nothing yet", SetupFlow.firstAction(Collections.emptyList(), 0, app) == null);
        check("opened Maps", "opened Maps".equals(SetupFlow.firstAction(Arrays.asList(
                line(30, "screen", "{}", "ok"), line(20, "open_app", maps, "ok"), line(10, "phone_status", "{}", "ok")), 5, app)));
        check("a look at the phone counts, modestly", "reached your phone".equals(SetupFlow.firstAction(Arrays.asList(line(10, "phone_status", "{}", "ok")), 5, app)));
        check("ok with something hidden is still ok", "reached your phone".equals(SetupFlow.firstAction(Arrays.asList(line(10, "screen", "{}", "ok · 2 masked")), 5, app)));
        check("a refused or failed call doesn't count", SetupFlow.firstAction(Arrays.asList(
                line(12, "open_app", maps, "error"), line(11, "tap", "{}", "locked-mode"), line(10, "open_app", maps, "bad-args")), 5, app) == null);
        check("nor one from before setup finished", SetupFlow.firstAction(Arrays.asList(line(4, "open_app", maps, "ok")), 5, app) == null);
        check("the first app opened, not the latest", "opened Maps".equals(SetupFlow.firstAction(Arrays.asList(
                line(20, "open_app", "{\"app\":\"Camera\"}", "ok"), line(10, "open_app", maps, "ok")), 5, app)));
        check("a broken line is skipped", "used your phone".equals(SetupFlow.firstAction(Arrays.asList("{\"t\":1", line(10, "tap", "{}", "ok")), 5, app)));

        if (failed > 0) System.exit(1);
    }
}
