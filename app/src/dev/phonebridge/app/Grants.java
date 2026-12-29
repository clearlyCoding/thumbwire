package dev.phonebridge.app;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;

import dev.phonebridge.app.a11y.InAppA11y;

/** What Thumbwire needs from Android (its switches and optional permissions), and the Settings screen for each. */
final class Grants {
    private Grants() {}

    static final String OLD_HELPER = "dev.phonebridge.companion";

    // From the app's own package, not a fixed name: Thumbwire Lite is the same code under another package.
    static ComponentName service(Context c) {
        return new ComponentName(c, dev.phonebridge.app.a11y.ThumbwireA11yService.class);
    }

    static ComponentName listener(Context c) {
        return new ComponentName(c, dev.phonebridge.app.a11y.NotifListener.class);
    }

    /** Thumbwire's accessibility switch is on (Android binds the service shortly after). */
    static boolean accessibility(Context c) {
        if (new InAppA11y().available()) return true;
        String on = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && on.contains(service(c).flattenToString());
    }

    static boolean notifications(Context c) {
        return ((NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).isNotificationListenerAccessGranted(listener(c));
    }

    static boolean battery(Context c) {
        return ((PowerManager) c.getSystemService(Context.POWER_SERVICE)).isIgnoringBatteryOptimizations(c.getPackageName());
    }

    static boolean writeSettings(Context c) {
        return Settings.System.canWrite(c);
    }

    static boolean allFiles() {
        return Environment.isExternalStorageManager();
    }

    static boolean granted(Context c, String perm) {
        return c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean samsung() {
        return "samsung".equalsIgnoreCase(Build.MANUFACTURER);
    }

    /**
     * Android 16+ Advanced Protection blocks accessibility services that aren't accessibility tools,
     * which Thumbwire mustn't claim to be. Read through reflection (the API is newer than our SDK).
     */
    static boolean advancedProtection(Context c) {
        if (Build.VERSION.SDK_INT < 36) return false;
        try {
            Object m = c.getSystemService("advanced_protection");
            return m != null && Boolean.TRUE.equals(m.getClass().getMethod("isAdvancedProtectionEnabled").invoke(m));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 1.0's separate helper app is still installed. */
    static boolean oldHelper(Context c) {
        try {
            c.getPackageManager().getPackageInfo(OLD_HELPER, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ screens

    static Intent accessibilityScreen(Context c) {
        // Thumbwire's own switch (Android 12+); not in the public SDK, so the caller falls back to the accessibility list.
        if (Build.VERSION.SDK_INT >= 31)
            return new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, service(c).flattenToString());
        return new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
    }

    /** The accessibility list. The extras scroll to Thumbwire's row and flash it on phones that know them, and are ignored elsewhere. */
    static Intent accessibilityList(Context c) {
        String row = service(c).flattenToString();
        android.os.Bundle at = new android.os.Bundle();
        at.putString(":settings:fragment_args_key", row);
        return new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", row)
                .putExtra(":settings:show_fragment_args", at);
    }

    /** Samsung's "Installed apps" page inside Accessibility, where Thumbwire's row is. Not documented: the caller falls back to the list. */
    static Intent samsungInstalledApps() {
        return new Intent("com.samsung.accessibility.installed_service");
    }

    static Intent notificationScreen(Context c) {
        return new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener(c).flattenToString());
    }

    static Intent appInfo(Context c) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    static Intent batteryPrompt(Context c) {
        return new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.getPackageName()));
    }

    static Intent writeSettingsScreen(Context c) {
        return new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    static Intent allFilesScreen(Context c) {
        return new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + c.getPackageName()));
    }

    static Intent uninstallOldHelper() {
        return new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + OLD_HELPER));
    }
}
