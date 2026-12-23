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
    private static final String PREFS = "plan", KEY_PLUS = "plus";

    private final SharedPreferences prefs;
    public final boolean liteBuild;
    private volatile boolean plus;

    public Plan(Context ctx) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        liteBuild = isLiteBuild(ctx);
        plus = !liteBuild && prefs.getBoolean(KEY_PLUS, false);
    }

    /** For tests: a plan with no Android behind it. */
    public Plan(boolean liteBuild, boolean plus) {
        this.prefs = null;
        this.liteBuild = liteBuild;
        this.plus = !liteBuild && plus;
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
    public boolean plus() { return plus; }

    /** The Lite build ignores this: it never offers Plus tools. */
    public void setPlus(boolean on) {
        plus = !liteBuild && on;
        if (prefs != null) prefs.edit().putBoolean(KEY_PLUS, on).apply();
    }

    public String name() { return liteBuild ? "lite-build" : plus ? "plus" : "free"; }
}
