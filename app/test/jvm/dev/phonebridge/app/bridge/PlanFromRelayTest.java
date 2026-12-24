package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.List;

/**
 * The plan the relay tells the phone becomes the app's plan (Plan.setFromRelay), in both
 * directions, and whoever listens (Hey Thumbwire) hears every change once. The Lite build stays
 * Lite whatever the relay says. Run: app/test/jvm/run.sh.
 */
public class PlanFromRelayTest {
    static int fails = 0, passes = 0;

    static void check(boolean ok, String what) {
        if (ok) passes++;
        else { fails++; System.out.println("FAIL " + what); }
    }

    public static void main(String[] args) {
        Plan p = new Plan(false, false);
        List<Integer> heard = new ArrayList<>();
        p.listener = heard::add;
        check(!p.plus() && p.state() == Plan.FREE, "starts on Free");

        p.setFromRelay("plus");
        check(p.plus() && p.state() == Plan.PLUS, "relay says plus: Plus tools on");
        p.setFromRelay("plus");
        check(heard.size() == 1 && heard.get(0) == Plan.PLUS, "told once about Plus, not again for the same plan: " + heard);

        p.setFromRelay("ended");
        check(!p.plus() && p.state() == Plan.ENDED, "relay says ended: Plus tools off, screens say Plus ended");
        p.setFromRelay("free");
        check(!p.plus() && p.state() == Plan.FREE, "relay says free: Free");
        p.setFromRelay("plus");
        p.setFromRelay("free");
        check(!p.plus(), "Plus back off when the relay says free");
        check(heard.size() == 5 && heard.get(1) == Plan.ENDED && heard.get(4) == Plan.FREE, "every change heard: " + heard);

        Plan lite = new Plan(true, false);
        lite.setFromRelay("plus");
        check(!lite.plus() && lite.state() == Plan.FREE, "the Lite build ignores the relay's Plus");

        System.out.println("PlanFromRelayTest: " + passes + " passed, " + fails + " failed");
        if (fails > 0) System.exit(1);
    }
}
