package dev.phonebridge.app;

import android.app.Activity;
import android.os.Bundle;

/**
 * Invisible screen that asks Android for a runtime permission (contacts, call log, messages,
 * calendar) the first time a tool needs it in Standard mode, then closes. The tool tells Claude
 * to have the user tap Allow and try again.
 */
public class PermissionActivity extends Activity {
    public static final String EXTRA_PERMISSIONS = "permissions";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String[] perms = getIntent().getStringArrayExtra(EXTRA_PERMISSIONS);
        if (perms == null || perms.length == 0) {
            finish();
            return;
        }
        requestPermissions(perms, 1);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        finish();
        overridePendingTransition(0, 0);
    }
}
