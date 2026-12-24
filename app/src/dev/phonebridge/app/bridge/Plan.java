package dev.phonebridge.app.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

/**
 * Which tool set this phone offers Claude: Lite, or everything (Plus).
 *
 * The Lite build (Thumbwire Lite, for Google Play) is always Lite. It is the build whose manifest
 * carries meta-data thumbwire.flavor=lite (AndroidManifest.lite.xml); the full app's doesn't.
 * The full app is Lite too until Plus is on ("without Plus the full app works like Lite").
 *
 * This is the app's side, so Claude is only offered what will work. The relay is what enforces it
 * (the app is open source), so this flag needs no protecting: whatever learns the account's plan
 * (sign-in, or the relay saying so) calls {@link #setPlus}.
 */
public final class Plan {
    public static final String FLAVOR_KEY = "thumbwire.flavor";
    /** The account's plan. ENDED is Free after Plus ran out (the screens say so). */
    public static final int FREE = 0, PLUS = 1, ENDED = 2;
    private static final String PREFS = "plan", KEY_STATE = "state", KEY_YEARLY = "yearly", OLD_KEY_PLUS = "plus";

    /** Told after every change of plan, e.g. so Hey Thumbwire can stop and delete its model off Plus. */
    public interface Listener {
        void onPlanChanged(int state);
    }

    private final SharedPreferences prefs;
    public final boolean liteBuild;
    public volatile Listener listener;
    private volatile int state;
    private volatile boolean yearly;

    public Plan(Context ctx) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        liteBuild = isLiteBuild(ctx);
        int st = prefs.getInt(KEY_STATE, prefs.getBoolean(OLD_KEY_PLUS, false) ? PLUS : FREE);
        state = liteBuild ? FREE : st;
        yearly = prefs.getBoolean(KEY_YEARLY, false);
    }

    /** For tests: a plan with no Android behind it. */
    public Plan(boolean liteBuild, boolean plus) {
        this.prefs = null;
        this.liteBuild = liteBuild;
        this.state = !liteBuild && plus ? PLUS : FREE;
    }

    public static boolean isLiteBuild(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(ctx.getPackageName(), PackageManager.GET_META_DATA);
            Bundle md = ai.metaData;
            return md != null && "lite".equals(md.getString(FLAVOR_KEY));
        } catch (Exception e) {
            return false;
        }
    }

    /** Plus tools are offered: only in the full app, and only with Plus. */
    public boolean plus() { return state == PLUS; }

    /** FREE, PLUS or ENDED: what the screens show. The Lite build is always FREE. */
    public int state() { return state; }

    public boolean yearly() { return yearly; }

    /** The one place the plan is set, for the tools and the screens alike. The Lite build ignores it. */
    public void set(int newState, boolean newYearly) {
        int before = state;
        state = liteBuild ? FREE : newState;
        yearly = newYearly;
        if (prefs != null) prefs.edit().putInt(KEY_STATE, newState).putBoolean(KEY_YEARLY, newYearly).remove(OLD_KEY_PLUS).apply();
        Listener l = listener;
        if (l != null && state != before) {
            try {
                l.onPlanChanged(state);
            } catch (Exception ignored) {
            }
        }
    }

    /** The relay's word for the plan ("plus", "free", "ended"), as told to RelayClient.PlanListener. */
    public void setFromRelay(String relayPlan) {
        int st = "plus".equals(relayPlan) ? PLUS : "ended".equals(relayPlan) ? ENDED : FREE;
        if (st != state) set(st, yearly);
    }

    public void setPlus(boolean on) { set(on ? PLUS : FREE, yearly); }

    public String name() { return liteBuild ? "lite-build" : state == PLUS ? "plus" : state == ENDED ? "ended" : "free"; }
}
