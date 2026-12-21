package dev.phonebridge.app;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

import dev.phonebridge.app.adb.AdbManager;
import dev.phonebridge.app.bridge.AppPolicy;
import dev.phonebridge.app.bridge.Tools;
import dev.phonebridge.app.bridge.UiTree;

/** Setup wizard and dashboard. Plain views so the APK stays small and builds without Gradle. */
public class MainActivity extends Activity {
    static final int INK = 0xff15181d, MUTED = 0xff5b6472, OK = 0xff00a05a, ACCENT = 0xff0a5cff, WARN = 0xffd97a00, BG = 0xffffffff, CARD = 0xfff3f5f8;
    private Bridge b;
    private LinearLayout root;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        public void run() {
            if ("power".equals(mode()) && !b.adb.isPaired() || showPower) checkWirelessDebugging();
            if (!uiState().equals(shownState)) render();
            ui.postDelayed(this, 2000);
        }
    };
    /** uiState() as it was when the screen was last drawn. */
    private String shownState;
    private volatile boolean wdOn;
    private long lastWdCheck;
    /** The dashboard shows Power mode's pairing steps (the user asked to add Power mode). */
    private boolean showPower;
    private boolean advancedProtection;
    /** What the user has typed, kept across redraws (the screen is rebuilt every few seconds). */
    private final java.util.Map<String, String> drafts = new java.util.HashMap<>();
    private long lastFieldActivity;

    /** A text box whose content survives redraws, and which holds redraws off while it is in use. */
    EditText field(String key, String hint, String initial) {
        EditText e = new EditText(this);
        e.setHint(hint);
        String d = drafts.get(key);
        e.setText(d != null ? d : initial);
        e.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b2, int d2) {}
            public void onTextChanged(CharSequence c, int a, int b2, int d2) {}
            public void afterTextChanged(android.text.Editable x) {
                drafts.put(key, x.toString());
                lastFieldActivity = System.currentTimeMillis();
            }
        });
        e.setOnFocusChangeListener((v, has) -> { if (has) lastFieldActivity = System.currentTimeMillis(); });
        return e;
    }

    /** True while the user is typing: a text box has focus and was used in the last minute. */
    boolean typing() {
        return getCurrentFocus() instanceof EditText && System.currentTimeMillis() - lastFieldActivity < 60_000;
    }

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        try {
            b = Bridge.get(this);
        } catch (Exception e) {
            TextView t = new TextView(this);
            t.setText("Thumbwire could not start: " + e);
            setContentView(t);
            return;
        }
        b.setOnChange(() -> ui.post(this::render));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(18);
        root.setPadding(p, dp(28), p, dp(40));
        sv.addView(root);
        setContentView(sv);
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        advancedProtection = Grants.advancedProtection(this);
        if (b.setupDone()) BridgeService.start(this, BridgeService.ACTION_START);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(tick);
    }

    int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    Button button(String s, boolean primary, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(s);
        bt.setAllCaps(false);
        bt.setTextSize(16);
        bt.setTextColor(primary ? Color.WHITE : INK);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(10));
        g.setColor(primary ? ACCENT : 0xffe6eaf0);
        bt.setBackground(g);
        bt.setMinHeight(dp(48));
        bt.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        bt.setLayoutParams(lp);
        return bt;
    }

    LinearLayout card(String mark, int markColor, String title, String body) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(14));
        g.setColor(CARD);
        c.setBackground(g);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        c.setLayoutParams(lp);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView m = text(mark, 20, markColor, true);
        m.setPadding(0, 0, dp(10), 0);
        head.addView(m);
        head.addView(text(title, 18, INK, true));
        c.addView(head);
        if (body != null) {
            TextView t = text(body, 15, MUTED, false);
            t.setPadding(0, dp(6), 0, 0);
            c.addView(t);
        }
        return c;
    }

    void checkWirelessDebugging() {
        if (System.currentTimeMillis() - lastWdCheck < 4000) return;
        lastWdCheck = System.currentTimeMillis();
        new Thread(() -> {
            // Some Android 17 builds report this setting to apps as off even when it's on, so also
            // look for adbd's own network announcement, which only exists while it's on.
            boolean on = b.adb.state() == AdbManager.State.CONNECTED || b.adb.wirelessDebuggingSetting() == 1
                    || !b.adb.discover("_adb-tls-connect._tcp", 1500).isEmpty();
            if (on != wdOn) {
                wdOn = on;
                ui.post(this::render);
            }
        }).start();
    }

    void render() {
        if (root == null) return;
        if (typing()) return; // rebuilding now would close the keyboard; the next tick catches up
        shownState = uiState();
        root.removeAllViews();
        root.addView(text("Thumbwire", 30, INK, true));
        TextView sub = text("Lets Claude use this phone: read the screen, tap, type, open apps, read notifications and change settings.", 16, MUTED, false);
        sub.setPadding(0, dp(6), 0, dp(6));
        root.addView(sub);
        if (!b.setupDone()) renderSetup();
        else renderDashboard();
        if (!b.setupDone()) {
            TextView logs = text("Copy logs (to send for help)", 13, ACCENT, false);
            logs.setPadding(0, dp(18), 0, 0);
            logs.setOnClickListener(v -> copyLogs());
            root.addView(logs);
        }
        TextView lic = text("Open-source licences", 13, ACCENT, false);
        lic.setPadding(0, dp(18), 0, 0);
        lic.setOnClickListener(v -> showLicences());
        root.addView(lic);
        TextView made = text("Thumbwire, made by " + Credits.AUTHOR + ". Open source: " + Credits.PROJECT_URL + "\n" + Credits.NOTICE, 13, MUTED, false);
        made.setPadding(0, dp(10), 0, 0);
        made.setOnClickListener(v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(Credits.PROJECT_URL))));
        root.addView(made);
    }

    /**
     * Everything on screen that can change by itself. The tick redraws only when this changes,
     * because rebuilding the screen while a finger is down swallows the tap.
     */
    String uiState() {
        return b.setupDone() + "|" + b.isRunning() + "|" + b.adb.state() + "|" + b.adb.message() + "|" + b.adb.hint()
                + "|" + b.adb.isPaired() + "|" + wdOn + "|" + b.developerOptionsOn() + "|" + notificationsAllowed()
                + "|" + b.setupStep + "|" + b.setupError + "|" + b.connectorUrl() + "|" + b.tunnelError()
                + "|" + b.audit.stamp() + "|" + b.prefs.getBoolean("autostart", true) + b.prefs.getBoolean("keep_awake", true)
                + "|" + b.prefs.getString("cf_url", "") + "|" + b.prefs.getString("cf_token", "").length()
                + "|" + mode() + "|" + Grants.accessibility(this) + "|" + b.a11y.usingInApp() + "|" + Grants.notifications(this)
                + "|" + Grants.battery(this) + "|" + Grants.writeSettings(this) + "|" + Grants.allFiles() + "|" + Grants.oldHelper(this)
                + "|" + advancedProtection + "|" + showPower + "|" + permsState()
                + "|" + b.tools.policy.overrides() + "|" + b.tools.redactor.todaySummary();
    }

    /** "standard", "power", or null before the user has chosen. A 1.0 phone that paired counts as Power mode. */
    String mode() {
        String m = b.prefs.getString("mode", null);
        if (m != null) return m;
        return b.adb.isPaired() ? "power" : (b.setupDone() ? "standard" : null);
    }

    static final String[] DATA_PERMS = {Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_SMS, Manifest.permission.READ_CALENDAR};

    String permsState() {
        StringBuilder sb = new StringBuilder();
        for (String p : DATA_PERMS) sb.append(Grants.granted(this, p) ? '1' : '0');
        return sb.toString();
    }

    /** Opens the first screen of these that exists on this phone. */
    void openFirst(Intent... options) {
        for (Intent i : options) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception ignored) {
            }
        }
        Toast.makeText(this, "Couldn't open that screen; find it in Settings.", Toast.LENGTH_LONG).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        render();
    }

    void copyLogs() {
        Toast.makeText(this, "Collecting logs…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String report = b.diagnostics();
            ui.post(() -> {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Thumbwire logs", report));
                Toast.makeText(this, "Logs copied (your link's secret is removed). Paste them into the chat.", Toast.LENGTH_LONG).show();
            });
        }, "logs").start();
    }

    void showLicences() {
        String txt;
        try (java.io.InputStream in = getAssets().open("third_party_notices.txt")) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
            txt = bo.toString("UTF-8");
        } catch (Exception e) {
            txt = "Could not load the notices: " + e;
        }
        TextView t = text(txt, 12, INK, false);
        t.setTextIsSelectable(true);
        t.setPadding(dp(18), dp(12), dp(18), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new android.app.AlertDialog.Builder(this).setTitle("Open-source licences").setView(sv).setPositiveButton("Close", null).show();
    }

    boolean notificationsAllowed() {
        return ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).areNotificationsEnabled();
    }

    void openNotificationSettings() {
        open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    void renderSetup() {
        String m = mode();
        if (advancedProtection) root.addView(advancedProtectionCard());
        if (m == null) renderModeChoice();
        else if (m.equals("standard")) renderStandardSetup();
        else {
            TextView back = text("‹ Back to the choice of mode", 14, ACCENT, false);
            back.setPadding(0, dp(6), 0, 0);
            back.setOnClickListener(v -> {
                b.prefs.edit().remove("mode").apply();
                render();
            });
            root.addView(back);
            renderPowerSetup();
        }
    }

    LinearLayout advancedProtectionCard() {
        return card("!", WARN, "Advanced Protection is on", "Android's Advanced Protection blocks apps like Thumbwire from using "
                + "accessibility, so Claude can't see or touch the screen. Standard mode can't run while it's on. Turn it off in "
                + "Settings › Security & privacy › Advanced Protection, or use Power mode.");
    }

    void renderModeChoice() {
        LinearLayout c = card("?", ACCENT, "How should Thumbwire connect?", null);
        TextView sm = text("Standard (recommended)", 16, INK, true);
        sm.setPadding(0, dp(10), 0, 0);
        c.addView(sm);
        c.addView(text("Turn on two switches in Settings. No Developer options, no Wireless debugging, and it keeps working after "
                + "the phone restarts.", 14, MUTED, false));
        c.addView(button("Use Standard mode", true, v -> {
            b.prefs.edit().putString("mode", "standard").apply();
            render();
        }));
        TextView pm = text("Power mode", 16, INK, true);
        pm.setPadding(0, dp(16), 0, 0);
        c.addView(pm);
        c.addView(text("Pairs Wireless debugging once and turns the switches on for you. Adds the shell tool and settings Android "
                + "keeps from apps (Wi-Fi, Bluetooth, mobile data). Needs Developer options and Wi-Fi.", 14, MUTED, false));
        c.addView(button("Use Power mode", false, v -> {
            b.prefs.edit().putString("mode", "power").apply();
            render();
        }));
        root.addView(c);
    }

    void renderStandardSetup() {
        boolean a11y = Grants.accessibility(this), notif = Grants.notifications(this), batt = Grants.battery(this);
        LinearLayout c1 = card(a11y ? "✓" : "1", a11y ? OK : ACCENT, "Turn on Thumbwire in Accessibility",
                a11y ? "On." : "Open the setting below and switch Thumbwire on (Samsung: Accessibility › Installed apps › Thumbwire). "
                        + "Android warns that the app can see and control the screen: that's what lets Claude use the phone. "
                        + "Greyed out, or Android says \"Restricted setting\"? Do step 2, then come back.");
        if (!a11y) c1.addView(button("Open Accessibility settings", true,
                v -> openFirst(Grants.accessibilityScreen(this), new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        root.addView(c1);

        if (!a11y && android.os.Build.VERSION.SDK_INT >= 33) {
            LinearLayout c2 = card("2", ACCENT, "If Android said \"Restricted setting\"",
                    "Android blocks this for apps installed from a file until you allow it. Open App info, tap ⋮ (top right) › "
                            + "Allow restricted settings, and confirm. Then do step 1 again. (The ⋮ option appears only after "
                            + "Android has blocked step 1 once.)");
            c2.addView(button("Open App info", false, v -> openFirst(Grants.appInfo(this))));
            root.addView(c2);
        }

        LinearLayout c3 = card(notif ? "✓" : "3", notif ? OK : (a11y ? ACCENT : MUTED), "Turn on notification access",
                notif ? "On." : "Lets Claude read and answer notifications, see what's playing and use Do Not Disturb. "
                        + "If Android says \"Restricted setting\": App info › ⋮ (top right) › Allow restricted settings, then try again.");
        if (!notif) c3.addView(button("Open notification access", a11y,
                v -> openFirst(Grants.notificationScreen(this), new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
        root.addView(c3);

        LinearLayout c4 = card(batt ? "✓" : "4", batt ? OK : MUTED, "Let Thumbwire run in the background",
                (batt ? "Allowed." : "So Android doesn't put Thumbwire to sleep while you're not using it.")
                        + (Grants.samsung() ? " Samsung: also Settings › Battery › Background usage limits › Never sleeping apps › "
                        + "add Thumbwire." : ""));
        if (!batt) c4.addView(button("Allow", false, v -> openFirst(Grants.batteryPrompt(this),
                new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))));
        root.addView(c4);

        LinearLayout c5 = card("5", a11y ? ACCENT : MUTED, "Start", !a11y ? "Turn on step 1 first."
                : "Thumbwire starts its secure link for Claude. You can allow " + (notif ? "" : "notification access and ")
                + "extra permissions later.");
        if (a11y) c5.addView(button("Start Thumbwire", true, v -> {
            b.prefs.edit().putString("mode", "standard").putBoolean("setup_done", true).apply();
            BridgeService.start(this, BridgeService.ACTION_START);
            render();
        }));
        root.addView(c5);

        TextView other = text("Prefer Power mode? Use Wireless debugging instead", 14, ACCENT, false);
        other.setPadding(0, dp(14), 0, 0);
        other.setOnClickListener(v -> {
            b.prefs.edit().putString("mode", "power").apply();
            render();
        });
        root.addView(other);
    }

    void renderPowerSetup() {
        boolean paired = b.adb.isPaired();
        boolean connected = b.adb.state() == AdbManager.State.CONNECTED;
        // Some Android 17 builds tell apps Developer options are off even when they're on;
        // Wireless debugging being on proves they're on.
        boolean dev = b.developerOptionsOn() || wdOn || connected;

        LinearLayout c1 = card(dev ? "✓" : "1", dev ? OK : ACCENT, "Turn on Developer options",
                dev ? "Done." : "Open About phone and tap \"Build number\" 7 times (Samsung: Software information > Build number; "
                        + "Xiaomi: tap \"OS version\"). Enter your PIN if asked, then come back here. "
                        + "Already on? Go on to step 2.");
        if (!dev) c1.addView(button("Open About phone", true, v -> open(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))));
        root.addView(c1);

        LinearLayout c2 = card(wdOn ? "✓" : "2", wdOn ? OK : (dev ? ACCENT : MUTED), "Turn on Wireless debugging",
                wdOn ? "On." : "Developer options > Wireless debugging > On. If asked \"Allow wireless debugging?\", tap OK. "
                        + "Then tick \"Always allow on this network\" and tap Allow. "
                        + "Wi-Fi must be connected (any network).");
        if (!wdOn) c2.addView(button("Open Developer options", dev, v -> openDevOptions()));
        root.addView(c2);

        LinearLayout c3 = card(paired ? "✓" : "3", paired ? OK : (wdOn ? ACCENT : MUTED), "Pair with the code",
                paired ? "Paired." : "Tap Pair below, then in Wireless debugging tap \"Pair device with pairing code\". "
                        + "Keep that box open: the Thumbwire notification pops up. Tap 'Enter pairing code' in it and type the 6-digit code. "
                        + "(Missed it? Pull down the notification shade and tap the Thumbwire notification.)");
        if (!paired && wdOn && !notificationsAllowed()) {
            TextView w = text("Notifications are off for Thumbwire, so the code box can't appear. Allow notifications, "
                    + "or use split screen and type the code in the field below.", 14, WARN, true);
            w.setPadding(0, dp(8), 0, 0);
            c3.addView(w);
            c3.addView(button("Allow notifications", true, v -> {
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
                else openNotificationSettings();
            }));
        }
        if (paired) {
            TextView again = text("Pair again", 14, ACCENT, false);
            again.setPadding(0, dp(8), 0, 0);
            again.setOnClickListener(v -> {
                BridgeService.start(this, BridgeService.ACTION_PAIR_PROMPT);
                openDevOptions();
            });
            c3.addView(again);
        } else {
            c3.addView(button("Pair", wdOn, v -> {
                BridgeService.start(this, BridgeService.ACTION_PAIR_PROMPT);
                openDevOptions();
            }));
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            EditText code = field("code", "…or type the code here (split screen)", "");
            code.setInputType(InputType.TYPE_CLASS_NUMBER);
            code.setTextSize(16);
            row.addView(code, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button go = button("OK", false, v -> {
                String cd = code.getText().toString().replaceAll("\\D", "");
                drafts.remove("code");
                code.clearFocus();
                new Thread(() -> BridgeService.pair(b, cd)).start();
                Toast.makeText(this, "Pairing…", Toast.LENGTH_SHORT).show();
            });
            go.setLayoutParams(new LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(go);
            c3.addView(row);
        }
        root.addView(c3);

        String step = b.setupStep;
        String err = b.setupError;
        if (!step.isEmpty() || !err.isEmpty() || paired) {
            LinearLayout c4 = card(err.isEmpty() ? "4" : "!", err.isEmpty() ? ACCENT : WARN, "Finish setup",
                    !err.isEmpty() ? err : (!step.isEmpty() ? step : "Turns on Thumbwire's accessibility service and notification access "
                            + "for you, and makes the connection survive Wi-Fi changes."));
            if (step.isEmpty()) c4.addView(button(err.isEmpty() ? "Finish setup" : "Try again", true, v -> BridgeService.start(this, BridgeService.ACTION_SETUP)));
            root.addView(c4);
        }
    }

    void renderDashboard() {
        AdbManager.State st = b.adb.state();
        boolean running = b.isRunning();
        String url = b.connectorUrl();
        boolean power = b.adb.isPaired(), adbUp = st == AdbManager.State.CONNECTED;
        boolean a11y = b.a11y.availableNow(), notif = Grants.notifications(this); // never a network call on the main thread
        boolean ok = running && (a11y || adbUp) && url != null;
        String body;
        if (!running) body = "Tap Start to let Claude use this phone again.";
        else if (!a11y && !adbUp) body = power
                ? b.adb.message() + (b.adb.hint() != null ? "\n" + b.adb.hint() : "") + "\nOr turn on Thumbwire's accessibility service, which works without Wireless debugging."
                : "Thumbwire's accessibility service is off, so Claude can't see or touch the screen.";
        else if (url == null) body = "Starting the secure tunnel…" + (b.tunnelError() != null ? "\n" + b.tunnelError() : "");
        else body = "Claude can use this phone through the link below.";
        if (running && power && !adbUp && a11y) body += "\nPower mode's link is down (" + b.adb.message() + "): the shell tool and some settings "
                + "wait for Wireless debugging. Everything else works.";
        if (running && (a11y || adbUp) && !notif && !adbUp) body += "\nNotification access is off, so Claude can't read notifications.";
        LinearLayout s = card("●", ok ? OK : WARN, ok ? "Ready for Claude" : (running ? (a11y || adbUp ? "Starting…" : "Needs attention") : "Stopped"), body);
        if (running && !a11y) s.addView(button("Turn on accessibility", !adbUp,
                v -> openFirst(Grants.accessibilityScreen(this), new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        if (running && !notif && !adbUp) s.addView(button("Turn on notification access", false,
                v -> openFirst(Grants.notificationScreen(this), new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
        if (power && st == AdbManager.State.WIRELESS_OFF && !a11y) s.addView(button("Open Developer options", true, v -> openDevOptions()));
        if (power && st == AdbManager.State.NOT_PAIRED) s.addView(button("Pair again", !a11y, v -> { BridgeService.start(this, BridgeService.ACTION_PAIR_PROMPT); openDevOptions(); }));
        s.addView(button(running ? "Stop" : "Start", !running, v -> BridgeService.start(this, running ? BridgeService.ACTION_STOP : BridgeService.ACTION_START)));
        root.addView(s);
        if (advancedProtection) root.addView(advancedProtectionCard());

        LinearLayout c = card("→", ACCENT, "Connect Claude", url == null ? "The link appears here once the tunnel is up."
                : "1. Copy the link.\n2. On claude.ai, open the connector settings (Customize > Connectors, or Settings > Connectors) and choose Add custom connector. Name it \"Thumbwire\" and paste the link.\n"
                + "3. In a chat, turn on Thumbwire in the tools menu. For voice mode, set the connector's tools to \"Always allow\".\n"
                + "Keep the link private: anyone with it can control this phone.");
        if (url != null && url.contains(".trycloudflare.com")) {
            TextView w = text("Heads-up: the Claude app can't use this temporary link. Cloudflare blocks Claude's requests to "
                    + "trycloudflare.com addresses. For Claude, set up a fixed address under Options: your own domain on Cloudflare, "
                    + "with AI crawlers and agents allowed. Other MCP apps can use this link.", 14, WARN, true);
            w.setPadding(0, dp(8), 0, 0);
            c.addView(w);
        }
        if (url != null) {
            TextView u = text(url, 13, INK, false);
            u.setTextIsSelectable(true);
            u.setPadding(0, dp(8), 0, 0);
            c.addView(u);
            c.addView(button("Copy link", true, v -> {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Claude connector", url));
                Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show();
            }));
            c.addView(button("Open Claude connector settings", false, v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/customize/connectors")))));
        }
        root.addView(c);

        // Phones set up with 1.0 count as Power mode. 1.1 doesn't need Wireless debugging: offer to stop using it.
        if (power && !b.prefs.getBoolean("power_prompt_seen", false) && b.prefs.getString("mode", null) == null && b.a11y.usingInApp()) {
            LinearLayout pc = card("i", ACCENT, "Thumbwire no longer needs Wireless debugging",
                    "This phone was set up with Wireless debugging (Power mode). Thumbwire now works without it, and keeps working after "
                            + "restarts and off Wi-Fi. Keep Power mode only if you want the shell tool, or Claude switching Wi-Fi, "
                            + "Bluetooth and similar settings directly.");
            pc.addView(button("Turn off Power mode", true, v -> confirmPowerOff()));
            pc.addView(button("Keep Power mode", false, v -> {
                b.prefs.edit().putBoolean("power_prompt_seen", true).putString("mode", "power").apply();
                render();
            }));
            root.addView(pc);
        }

        if (Grants.oldHelper(this) && b.a11y.usingInApp()) {
            LinearLayout h = card("i", ACCENT, "Remove the old helper app", "Thumbwire 1.0 used a separate helper app. Thumbwire now "
                    + "does its job itself, so the helper can go. Android asks you to confirm.");
            h.addView(button("Remove the old helper", false, v -> openFirst(Grants.uninstallOldHelper())));
            root.addView(h);
        }

        root.addView(permissionsCard(power && adbUp));
        root.addView(privacyCard());

        LinearLayout o = card("⚙", MUTED, "Options", null);
        CheckBox boot = new CheckBox(this);
        boot.setText(power ? "Start when the phone starts (and switch Wireless debugging back on)" : "Start when the phone starts");
        boot.setTextColor(INK);
        boot.setChecked(b.prefs.getBoolean("autostart", true));
        boot.setOnCheckedChangeListener((v, on) -> b.prefs.edit().putBoolean("autostart", on).apply());
        o.addView(boot);
        CheckBox awake = new CheckBox(this);
        awake.setText("Answer instantly while the screen is off (uses a little more battery)");
        awake.setTextColor(INK);
        awake.setChecked(b.prefs.getBoolean("keep_awake", true));
        awake.setOnCheckedChangeListener((v, on) -> b.prefs.edit().putBoolean("keep_awake", on).apply());
        o.addView(awake);
        o.addView(button("New link (the old one stops working)", false, v -> {
            b.rotateToken();
            Toast.makeText(this, "New link created. Update it in Claude.", Toast.LENGTH_LONG).show();
        }));
        if (power) {
            TextView pm = text("Power mode: " + (adbUp ? "connected." : "set up; its link is down right now (" + b.adb.message() + ")."), 14, MUTED, false);
            pm.setPadding(0, dp(10), 0, 0);
            o.addView(pm);
            o.addView(button("Turn off Power mode", false, v -> confirmPowerOff()));
            if (adbUp) o.addView(button("Turn Thumbwire's switches back on", false, v -> new Thread(() -> {
                try {
                    b.ensureCompanion(true);
                    ui.post(() -> Toast.makeText(this, "Accessibility and notification access are on", Toast.LENGTH_SHORT).show());
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this, "Couldn't: " + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start()));
        } else {
            o.addView(button(showPower ? "Hide Power mode setup" : "Add Power mode (Wireless debugging)", false, v -> {
                showPower = !showPower;
                render();
            }));
        }
        o.addView(button("Copy logs (to send for help)", false, v -> copyLogs()));
        o.addView(fixedAddress());
        root.addView(o);
        if (showPower && !power) {
            root.addView(card("+", ACCENT, "Add Power mode", "Pairs Wireless debugging so Claude also gets the shell tool and the "
                    + "settings Android keeps from apps. Standard mode keeps working whether or not Wireless debugging is on."));
            renderPowerSetup();
        }

        List<String> recent = b.audit.tail(12);
        LinearLayout a = card("≡", MUTED, "What Claude did recently", recent.isEmpty() ? "Nothing yet." : null);
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US);
        for (String line : recent) {
            try {
                org.json.JSONObject j = new org.json.JSONObject(line);
                a.addView(text(f.format(new java.util.Date(j.getLong("t"))) + "  " + j.getString("tool") + "  " + j.getString("status"), 13, MUTED, false));
            } catch (Exception ignored) {
            }
        }
        root.addView(a);
        TextView foot = text("Stop everything instantly: tap Stop" + (power ? ", or turn off Developer options and Thumbwire's accessibility switch"
                : ", or turn off Thumbwire in Accessibility") + ". Thumbwire only listens on this phone; Claude reaches it through an "
                + "encrypted Cloudflare tunnel at the secret link above.", 13, MUTED, false);
        foot.setPadding(0, dp(16), 0, 0);
        root.addView(foot);
    }

    void confirmPowerOff() {
        new android.app.AlertDialog.Builder(this).setTitle("Turn off Power mode?")
                .setMessage("Thumbwire stops using Wireless debugging: it won't look for it or switch it back on after a restart. "
                        + "Claude keeps reading the screen, tapping, typing and handling notifications. The shell tool and switching "
                        + "Wi-Fi, Bluetooth and similar settings directly go away; you can add Power mode again later by pairing.\n\n"
                        + "You can also switch off Wireless debugging and Developer options yourself afterwards.")
                .setPositiveButton("Turn off", (d, w) -> {
                    b.turnOffPowerMode();
                    showPower = false;
                    Toast.makeText(this, "Power mode is off", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null).show();
    }

    /** Optional grants for Standard mode's tools. Power mode doesn't need them while its adb link is up. */
    LinearLayout permissionsCard(boolean adbUp) {
        LinearLayout c = card("+", MUTED, "Optional permissions", adbUp ? "Power mode doesn't need these while its link is up; "
                + "they let the same tools work without it." : "Each one lets Claude do a little more. Allow only what you want.");
        boolean data = true;
        for (String perm : DATA_PERMS) data &= Grants.granted(this, perm);
        Object[][] rows = {
                {Grants.notifications(this), "Notification access: read, answer and dismiss notifications", (Runnable) () ->
                        openFirst(Grants.notificationScreen(this), new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))},
                {data, "Contacts, call log, text messages and calendar", (Runnable) () -> requestPermissions(DATA_PERMS, 2)},
                {Grants.writeSettings(this), "Modify system settings: brightness, screen timeout, rotation, font size",
                        (Runnable) () -> openFirst(Grants.writeSettingsScreen(this))},
                {Grants.allFiles(), "All files access: read and save files", (Runnable) () -> openFirst(Grants.allFilesScreen(this))},
                {Grants.battery(this), "Run in the background without Android putting Thumbwire to sleep", (Runnable) () ->
                        openFirst(Grants.batteryPrompt(this), new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))},
        };
        for (Object[] r : rows) {
            boolean on = (Boolean) r[0];
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, 0);
            TextView t = text((on ? "✓  " : "○  ") + r[1], 14, on ? MUTED : INK, false);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (!on) {
                Runnable act = (Runnable) r[2];
                Button bt = button("Allow", false, v -> act.run());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = dp(8);
                bt.setLayoutParams(lp);
                row.addView(bt);
            }
            c.addView(row);
        }
        return c;
    }

    /** The Privacy card: what the phone masks, per-app levels, and what Claude saw last. */
    LinearLayout privacyCard() {
        Tools t = b.tools;
        LinearLayout c = card("◐", MUTED, "Privacy", "The phone hides these before Claude sees them, as placeholders such as [code·a1]. "
                + "Claude can still type a hidden code into a field (it never sees it), and must ask you here before seeing one. "
                + "Password fields are never read.");
        String[][] opts = {{"mask_codes", "One-time codes", "1"}, {"mask_cards", "Card numbers", "1"}, {"mask_banks", "Bank account and IBAN numbers", "1"},
                {"mask_ids", "ID numbers (SSN, SIN)", "1"}, {"mask_emails", "Email addresses", "0"}, {"mask_phones", "Phone numbers", "0"}};
        for (String[] o : opts) {
            CheckBox cb = new CheckBox(this);
            cb.setText(o[1]);
            cb.setTextColor(INK);
            cb.setChecked(t.policy.option(o[0], o[2].equals("1")));
            cb.setOnCheckedChangeListener((v, on) -> {
                t.policy.setOption(o[0], on);
                t.redactor.opts = t.policy.options();
            });
            c.addView(cb);
        }
        TextView today = text("Hidden today: " + t.redactor.todaySummary() + ".", 14, MUTED, false);
        today.setPadding(0, dp(6), 0, 0);
        c.addView(today);
        TextView apps = text("Apps", 16, INK, true);
        apps.setPadding(0, dp(14), 0, 0);
        c.addView(apps);
        c.addView(text("Banking, payment, password, authenticator and health apps show Claude labels only: buttons and field names, "
                + "no text, values or screenshots. Blocked apps show nothing. Tap a level to change it; "
                + "\"(default)\" marks the built-in choice.", 13, MUTED, false));
        java.util.Map<String, String> installed = b.dev.launchableApps();
        java.util.LinkedHashMap<String, AppPolicy.Level> shown = new java.util.LinkedHashMap<>();
        for (String pkg : installed.keySet()) if (t.policy.defaultFor(pkg) != AppPolicy.Level.NORMAL) shown.put(pkg, t.policy.level(pkg));
        for (java.util.Map.Entry<String, AppPolicy.Level> e : t.policy.overrides().entrySet()) shown.put(e.getKey(), e.getValue());
        if (shown.isEmpty()) c.addView(text("No such apps on this phone yet.", 13, MUTED, false));
        for (java.util.Map.Entry<String, AppPolicy.Level> e : shown.entrySet()) {
            String pkg = e.getKey();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, 0);
            boolean isDefault = t.policy.defaultFor(pkg) == e.getValue();
            row.addView(text((installed.containsKey(pkg) ? installed.get(pkg) : pkg) + (isDefault ? "  (default)" : ""), 14, INK, false),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            AppPolicy.Level cur = e.getValue();
            String name = installed.containsKey(pkg) ? installed.get(pkg) : pkg;
            Button bt = button(AppPolicy.describe(cur), false, v -> {
                AppPolicy.Level[] levels = {AppPolicy.Level.NORMAL, AppPolicy.Level.LABELS, AppPolicy.Level.BLOCKED};
                String[] names = {"Normal: masking only", "Labels only: buttons and field names, no text or screenshots",
                        "Blocked: Claude sees nothing of it"};
                new android.app.AlertDialog.Builder(this).setTitle(name + ": what Claude may see")
                        .setSingleChoiceItems(names, cur.ordinal(), (d, which) -> {
                            t.policy.set(pkg, levels[which]);
                            d.dismiss();
                            render();
                        })
                        .setNegativeButton("Cancel", null).show();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(130), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(8);
            bt.setLayoutParams(lp);
            row.addView(bt);
            c.addView(row);
        }
        c.addView(button("Add an app…", false, v -> {
            java.util.List<String[]> list = new java.util.ArrayList<>();
            for (java.util.Map.Entry<String, String> e : installed.entrySet())
                if (!e.getKey().startsWith("dev.phonebridge")) list.add(new String[]{e.getKey(), e.getValue()});
            list.sort((x, y) -> x[1].compareToIgnoreCase(y[1]));
            String[] labels = new String[list.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = list.get(i)[1];
            new android.app.AlertDialog.Builder(this).setTitle("Show Claude labels only for…").setItems(labels, (d, which) -> {
                t.policy.set(list.get(which)[0], AppPolicy.Level.LABELS);
                render();
            }).setNegativeButton("Cancel", null).show();
        }));
        c.addView(button("Preview what Claude saw last", false, v -> {
            UiTree.Screen last = b.dev.last;
            String txt = last == null ? "Claude hasn't read a screen since Thumbwire started."
                    : t.redactor.mask(t.fmt(last, 120, null), "preview", null);
            TextView tv = text(txt, 12, INK, false);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(18), dp(12), dp(18), dp(12));
            ScrollView sv = new ScrollView(this);
            sv.addView(tv);
            new android.app.AlertDialog.Builder(this).setTitle("What Claude saw last").setView(sv).setPositiveButton("Close", null).show();
        }));
        return c;
    }

    View fixedAddress() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(12), 0, 0);
        box.addView(text("Fixed address: a Cloudflare tunnel on your own domain. The link never changes, and the Claude app can use it. "
                + "In Cloudflare: Security > Settings: allow AI crawlers and agents (\"AI Crawler and Agent access policies\", formerly "
                + "\"Block AI bots\"). Networking > Tunnels > Create tunnel, then on the tunnel's own page: Routes > Add route > "
                + "Published application, type HTTP, URL 127.0.0.1:8765. Paste the install command (or its token) and the address here.", 13, MUTED, false));
        EditText tok = field("cf_token", "Cloudflare tunnel token (or paste the whole install command)", b.prefs.getString("cf_token", ""));
        tok.setTextSize(13);
        box.addView(tok);
        EditText u = field("cf_url", "https://phone.example.com", b.prefs.getString("cf_url", ""));
        u.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        u.setTextSize(13);
        box.addView(u);
        box.addView(button("Save fixed address", false, v -> {
            String t = tunnelToken(tok.getText().toString()), url = normalizeUrl(u.getText().toString());
            if (t.isEmpty() != url.isEmpty()) {
                Toast.makeText(this, "Fill in both the tunnel token and the address (or clear both).", Toast.LENGTH_LONG).show();
                return;
            }
            b.prefs.edit().putString("cf_token", t.isEmpty() ? null : t).putString("cf_url", url.isEmpty() ? null : url).apply();
            drafts.remove("cf_token");
            drafts.remove("cf_url");
            tok.clearFocus();
            u.clearFocus();
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(u.getWindowToken(), 0);
            lastFieldActivity = 0;
            b.stopAll();
            BridgeService.start(this, BridgeService.ACTION_START);
            Toast.makeText(this, t.isEmpty() ? "Back to the free quick tunnel" : "Saved", Toast.LENGTH_SHORT).show();
        }));
        return box;
    }

    /** Accepts the bare token or Cloudflare's whole install command ("cloudflared service install eyJ…"). */
    static String tunnelToken(String raw) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("eyJ[A-Za-z0-9_\\-+/]{20,}={0,2}").matcher(raw);
        return m.find() ? m.group() : raw.trim();
    }

    /** "phone.example.com" or "https://phone.example.com/" → "https://phone.example.com". */
    static String normalizeUrl(String raw) {
        String u = raw.trim();
        if (u.isEmpty()) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        try {
            java.net.URL x = new java.net.URL(u);
            return "https://" + x.getHost() + (x.getPort() > 0 && x.getPort() != 443 ? ":" + x.getPort() : "");
        } catch (Exception e) {
            return u.replaceAll("/+$", "");
        }
    }

    void openDevOptions() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        Bundle args = new Bundle();
        args.putString(":settings:fragment_args_key", "toggle_adb_wireless");
        i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless");
        i.putExtra(":settings:show_fragment_args", args);
        open(i);
    }

    void open(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't open that screen: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
