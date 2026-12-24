package dev.phonebridge.app.a11y;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Which app each window belongs to, for windows that hide their content from Thumbwire (Android 14
 * and later let a page withhold its content from accessibility services, so the window has no root
 * to read the package from). Learned from the window's own accessibility events and earlier reads,
 * and, for a window that first appears right after Thumbwire opened the phone's Settings app, from
 * Settings (its Wi-Fi page hides its content on Android 17). No other app gets that guess: an app can
 * hand over to another one (a link that opens a banking app), and a wrong name would run the privacy
 * check against the wrong app. Without the owner Thumbwire won't show a screenshot.
 */
public final class WindowOwners {
    /** How long after Thumbwire starts an app a new window counts as that app's. */
    static final long LAUNCH_WINDOW_MS = 10_000;
    private static final int MAX = 64;

    private final Map<Integer, String> owners = new LinkedHashMap<Integer, String>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, String> e) { return size() > MAX; }
    };
    private String launchPkg;
    private long launchAt;
    private final Set<Integer> before = new HashSet<>();

    /** The window's content or one of its events named its app. */
    public synchronized void seen(int windowId, String pkg) {
        if (windowId < 0 || pkg == null || pkg.isEmpty() || pkg.equals("null")) return;
        owners.put(windowId, pkg);
    }

    /**
     * Thumbwire just started pkg; settingsPkg is the phone's Settings app as Android resolves it;
     * windows lists the windows that were already there. Only a Settings launch is remembered.
     */
    public synchronized void launched(String pkg, String settingsPkg, Collection<Integer> windows, long now) {
        launchPkg = pkg == null || pkg.isEmpty() || !pkg.equals(settingsPkg) ? null : pkg;
        launchAt = now;
        before.clear();
        if (windows != null) before.addAll(windows);
    }

    /** The window's app, or null when it can't be told. */
    public synchronized String owner(int windowId, long now) {
        String p = owners.get(windowId);
        if (p != null) return p;
        if (launchPkg != null && windowId >= 0 && !before.contains(windowId) && now - launchAt >= 0
                && now - launchAt <= LAUNCH_WINDOW_MS) {
            owners.put(windowId, launchPkg);
            return launchPkg;
        }
        return null;
    }
}
