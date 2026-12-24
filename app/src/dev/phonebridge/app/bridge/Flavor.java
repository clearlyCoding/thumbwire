package dev.phonebridge.app.bridge;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

/**
 * Which app this is: the full Thumbwire, where Claude gets every tool, or Thumbwire Lite, the
 * Google Play build, which has only the tools that need no accessibility service (see Tiers).
 *
 * Fixed when the app is built: the Lite build is the one whose manifest carries meta-data
 * thumbwire.flavor=lite (AndroidManifest.lite.xml); the full app's doesn't.
 */
public final class Flavor {
    public static final String FLAVOR_KEY = "thumbwire.flavor";

    public final boolean lite;

    public Flavor(Context ctx) { this(isLite(ctx)); }

    /** For tests: a build with no Android behind it. */
    public Flavor(boolean lite) { this.lite = lite; }

    public static boolean isLite(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(ctx.getPackageName(), PackageManager.GET_META_DATA);
            Bundle md = ai.metaData;
            return md != null && "lite".equals(md.getString(FLAVOR_KEY));
        } catch (Exception e) {
            return false;
        }
    }
}
