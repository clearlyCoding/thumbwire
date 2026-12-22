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
            if (!uiState().equals(shownState)) render();
            else if (recentBox != null && !b.audit.stamp().equals(shownAudit) && !typing()) fillRecent(recentBox);
            ui.postDelayed(this, 2000);
        }
    };
    /** uiState() as it was when the screen was last drawn. */
    private String shownState;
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
        if (b.prefs.getBoolean("welcomed", false) && android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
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
        bt.setTextSize(big ? 20 : 16);
        bt.setTextColor(primary ? Color.WHITE : INK);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(big ? 16 : 10));
        g.setColor(primary ? ACCENT : 0xffe6eaf0);
        bt.setBackground(g);
        bt.setMinHeight(dp(big ? 64 : 48));
        if (big) bt.setPadding(dp(16), dp(12), dp(16), dp(12));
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

    /** Big type and buttons on the main screens; Settings and help is denser. */
    private boolean big = true;
    /** The Settings and help screen is open. */
    private boolean showMore;

    void render() {
        if (root == null) return;
        if (typing()) return; // rebuilding now would close the keyboard; the next tick catches up
        shownState = uiState();
        root.removeAllViews();
        recentBox = null;
        big = !showMore;
        if (showMore) renderMore();
        else if (!b.setupDone()) renderWizard();
        else if (!b.claudeConnected()) renderConnect();
        else renderHome();
    }

    @Override
    public void onBackPressed() {
        if (showMore) {
            showMore = false;
            render();
        } else super.onBackPressed();
    }

    TextView title(String s) {
        TextView t = text(s, 28, INK, true);
        t.setPadding(0, dp(8), 0, dp(10));
        return t;
    }

    TextView body(String s) {
        TextView t = text(s, 19, INK, false);
        t.setLineSpacing(0, 1.25f);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    TextView small(String s) {
        TextView t = text(s, 15, MUTED, false);
        t.setPadding(0, dp(10), 0, 0);
        return t;
    }

    TextView link(String s, View.OnClickListener l) {
        TextView t = text(s, 18, ACCENT, false);
        t.setPadding(0, dp(18), 0, dp(6));
        t.setOnClickListener(l);
        return t;
    }

    void stepLabel(int n, int of) {
        root.addView(text("Step " + n + " of " + of, 16, MUTED, true));
    }

    void openAccessibility() {
        b.prefs.edit().putInt("a11y_tries", b.prefs.getInt("a11y_tries", 0) + 1).apply();
        openFirst(Grants.accessibilityScreen(this), new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    /** Android 13+ blocks these switches for apps installed from a file until the user unlocks them once. */
    LinearLayout restrictedHelp() {
        LinearLayout c = card("?", WARN, "Was the switch grey, or did it say \"Restricted setting\"?",
                "That's normal for apps that don't come from the Play Store. Unlock Thumbwire once:\n"
                        + "1. Tap \"Unlock Thumbwire\".\n2. Tap the three dots ⋮ at the top right.\n"
                        + "3. Tap \"Allow restricted settings\" and confirm.\n4. Come back here and try again.");
        c.addView(button("Unlock Thumbwire", false, v -> openFirst(Grants.appInfo(this))));
        return c;
    }

    // ------------------------------------------------------------------ first-time setup

    void renderWizard() {
        boolean a11y = Grants.accessibility(this), notif = Grants.notifications(this), batt = Grants.battery(this);
        if (!b.prefs.getBoolean("welcomed", false)) {
            root.addView(title("Let Claude help with your phone"));
            root.addView(body("Thumbwire lets Claude, the AI assistant, see your screen and do things on your phone when you ask: "
                    + "read your messages, open apps, change settings."));
            root.addView(body("Setting it up takes about five minutes. You can pause it at any time."));
            root.addView(button("Start", true, v -> {
                b.prefs.edit().putBoolean("welcomed", true).apply();
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
                render();
            }));
            footer();
            return;
        }
        if (!a11y) {
            stepLabel(1, 4);
            root.addView(title("Turn on Thumbwire"));
            if (advancedProtection) root.addView(advancedProtectionCard());
            root.addView(body("Your phone will open its Accessibility settings.\n"
                    + "1. Tap Thumbwire" + (Grants.samsung() ? " (on Samsung, tap \"Installed apps\" first)" : "") + ".\n"
                    + "2. Turn the switch on, then tap Allow.\n3. Come back to this app."));
            root.addView(small("Your phone warns that Thumbwire can see and control the screen. That's what lets Claude help you."));
            root.addView(button("Open settings", true, v -> openAccessibility()));
            if (android.os.Build.VERSION.SDK_INT >= 33 && b.prefs.getInt("a11y_tries", 0) > 0) root.addView(restrictedHelp());
            root.addView(link("Settings and help", v -> openMore()));
            footer();
            return;
        }
        if (!notif && !b.prefs.getBoolean("skip_notif", false)) {
            stepLabel(2, 4);
            root.addView(title("Let Thumbwire see your notifications"));
            root.addView(body("So Claude can read and answer your messages when you ask.\n"
                    + "1. Tap \"Open settings\".\n2. Turn Thumbwire on, then tap Allow.\n3. Come back to this app."));
            root.addView(button("Open settings", true, v -> {
                b.prefs.edit().putInt("notif_tries", b.prefs.getInt("notif_tries", 0) + 1).apply();
                openFirst(Grants.notificationScreen(this), new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            }));
            if (android.os.Build.VERSION.SDK_INT >= 33 && b.prefs.getInt("notif_tries", 0) > 0) root.addView(restrictedHelp());
            root.addView(link("Skip for now", v -> {
                b.prefs.edit().putBoolean("skip_notif", true).apply();
                render();
            }));
            root.addView(link("Settings and help", v -> openMore()));
            footer();
            return;
        }
        if (!batt && !b.prefs.getBoolean("skip_battery", false)) {
            stepLabel(3, 4);
            root.addView(title("Keep Thumbwire running"));
            root.addView(body("So Claude can reach your phone even when you're not using it. Tap the button, then tap Allow."));
            root.addView(button("Allow", true, v -> openFirst(Grants.batteryPrompt(this),
                    new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))));
            if (Grants.samsung()) root.addView(small("On Samsung phones, also: Settings › Battery › Background usage limits › "
                    + "Never sleeping apps › add Thumbwire."));
            root.addView(link("Skip for now", v -> {
                b.prefs.edit().putBoolean("skip_battery", true).apply();
                render();
            }));
            root.addView(link("Settings and help", v -> openMore()));
            footer();
            return;
        }
        // All set: start Thumbwire and go on to connecting Claude.
        b.prefs.edit().putBoolean("setup_done", true).apply();
        BridgeService.start(this, BridgeService.ACTION_START);
        renderConnect();
    }

    // ------------------------------------------------------------------ connect Claude

    void renderConnect() {
        stepLabel(4, 4);
        root.addView(title("Connect Claude"));
        String url = b.connectorUrl();
        boolean up = b.linkUp();
        // A relay, or the user's own Cloudflare address. (A temporary trycloudflare link is no use: Cloudflare blocks Claude there.)
        if (b.usingRelay() || b.prefs.getString("cf_token", null) != null) {
            if (url == null || !up) {
                root.addView(body("Getting your link ready…"));
                String err = b.tunnelError();
                if (err != null) root.addView(small("Still trying: " + err + "\nCheck that your phone is online. Thumbwire keeps trying."));
            } else {
                root.addView(body("1. Tap \"Copy my link\"."));
                root.addView(button("Copy my link", true, v -> copyLink(url)));
                root.addView(body("2. Tap \"Open Claude\". Sign in if Claude asks."));
                root.addView(button("Open Claude", false, v -> openClaudeConnectors()));
                root.addView(body("3. Tap \"Add custom connector\" (it may be behind a + button). Type Thumbwire as the name, "
                        + "paste your link, and tap Add.\n"
                        + "4. Tap Thumbwire in the list and set its tools to \"Always allow\", so Claude doesn't stop to ask every time."));
                LinearLayout w = card("…", ACCENT, "Waiting for Claude", "This screen changes by itself as soon as Claude connects.");
                root.addView(w);
                root.addView(small("Your link: " + url + "\nKeep it private: anyone with it can use your phone."));
            }
        } else {
            root.addView(body("This copy of Thumbwire doesn't come with a relay, so Claude has no way to reach your phone yet."));
            root.addView(body("Ask the person who gave you Thumbwire for the relay address. Enter it under Settings and help › "
                    + "Options."));
        }
        root.addView(link("I've already connected Claude", v -> b.markClaudeConnected(true)));
        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    void copyLink(String url) {
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Claude connector", url));
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show();
    }

    void openClaudeConnectors() {
        open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/customize/connectors")));
    }

    /** The Claude app if it's installed, otherwise claude.ai in the browser. */
    void openClaudeApp() {
        Intent i = getPackageManager().getLaunchIntentForPackage("com.anthropic.claude");
        open(i != null ? i : new Intent(Intent.ACTION_VIEW, Uri.parse("https://claude.ai/new")));
    }

    void openMore() {
        showMore = true;
        render();
        View sv = (View) root.getParent();
        if (sv instanceof ScrollView) ((ScrollView) sv).scrollTo(0, 0);
    }

    // ------------------------------------------------------------------ home

    void renderHome() {
        boolean running = b.isRunning();
        boolean a11y = b.a11y.availableNow(); // never a network call on the main thread
        boolean up = b.linkUp();
        if (!running) {
            status(WARN, "Thumbwire is paused", "Claude can't use your phone until you turn Thumbwire back on.");
            root.addView(button("Turn Thumbwire on", true, v -> BridgeService.start(this, BridgeService.ACTION_START)));
        } else if (!a11y) {
            status(WARN, "Thumbwire is switched off", "Thumbwire's switch in your phone's settings is off. Turn it back on so "
                    + "Claude can see and tap your screen.");
            root.addView(button("Turn it on", true, v -> openAccessibility()));
            if (advancedProtection) root.addView(advancedProtectionCard());
            else if (android.os.Build.VERSION.SDK_INT >= 33) root.addView(restrictedHelp());
        } else if (!up) {
            status(WARN, "Waiting for the internet", "Thumbwire connects by itself as soon as your phone is online.");
            String err = b.tunnelError();
            if (err != null) root.addView(small(err));
        } else {
            status(OK, "Thumbwire is on", "Ask Claude to do things on your phone, like \"Read my latest messages\" or "
                    + "\"Turn up the volume\".");
            root.addView(button("Open Claude", true, v -> openClaudeApp()));
            if (!Grants.notifications(this)) root.addView(small("Claude can't read your notifications. You can turn that on "
                    + "in Settings and help."));
        }
        if (running) root.addView(button("Pause Thumbwire", false, v -> BridgeService.start(this, BridgeService.ACTION_STOP)));

        big = false; // the notes below are rare and longer
        if (toolsChanged()) {
            LinearLayout tc = card("i", ACCENT, "Claude may ask for approval again",
                    "This update changed some of Thumbwire's tools, so Claude asks again before using them. Open Claude's "
                            + "connector settings, tap Thumbwire, and choose \"Always allow\" again.");
            tc.addView(button("Open Claude", true, v -> openClaudeConnectors()));
            tc.addView(button("Done", false, v -> {
                b.prefs.edit().putString("tools_seen", toolsHash()).apply();
                render();
            }));
            root.addView(tc);
        }
        if (b.wasPaired()) {
            LinearLayout pc = card("i", ACCENT, "Thumbwire no longer uses Wireless debugging",
                    "An earlier version set this phone up with Wireless debugging (and switched on USB debugging). Thumbwire doesn't "
                            + "use either any more and has deleted its pairing key. If you don't use them for anything else, switch "
                            + "them off: the simplest way is to turn off Developer options altogether.");
            pc.addView(button("Open Developer options", true, v -> openDevOptions()));
            pc.addView(button("Done", false, v -> {
                b.dismissWasPaired();
                render();
            }));
            root.addView(pc);
        }
        if (Grants.oldHelper(this)) {
            if (b.a11y.usingInApp()) {
                LinearLayout h = card("i", ACCENT, "Remove the old helper app", "Thumbwire 1.0 used a separate helper app. Thumbwire now "
                        + "does its job itself, so the helper can go. Android asks you to confirm.");
                h.addView(button("Remove the old helper", false, v -> openFirst(Grants.uninstallOldHelper())));
                root.addView(h);
            } else {
                LinearLayout h = card("!", WARN, "Switch to Thumbwire's own accessibility service", "Thumbwire 1.0 used a separate "
                        + "helper app, which still works for now. Turn on Thumbwire in Accessibility, then remove the old helper here.");
                h.addView(button("Open Accessibility settings", true, v -> openAccessibility()));
                root.addView(h);
            }
        }
        big = true;
        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    /** The one big status at the top of the home screen. */
    void status(int color, String head, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(16), 0, dp(8));
        TextView dot = text("●", 40, color, true);
        dot.setPadding(0, 0, dp(14), 0);
        row.addView(dot);
        row.addView(text(head, 28, INK, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(row);
        root.addView(body(sub));
    }

    void footer() {
        TextView made = text("Thumbwire, by " + Credits.AUTHOR + ". Not made by Anthropic or Google.", 13, MUTED, false);
        made.setPadding(0, dp(28), 0, 0);
        root.addView(made);
    }

    // ------------------------------------------------------------------ settings and help

    void renderMore() {
        root.addView(button("‹ Back", false, v -> {
            showMore = false;
            render();
        }));
        root.addView(text("Settings and help", 26, INK, true));
        String url = b.connectorUrl();
        LinearLayout lc = card("→", ACCENT, "Your link for Claude", url == null ? "The link appears here once Thumbwire is connected."
                : "Add it in Claude: Settings › Connectors › Add custom connector. Then set Thumbwire to \"Always allow\". "
                + "Keep it private: anyone with it can use this phone.");
        if (url != null) {
            TextView u = text(url, 13, INK, false);
            u.setTextIsSelectable(true);
            u.setPadding(0, dp(8), 0, 0);
            lc.addView(u);
            lc.addView(button("Copy link", true, v -> copyLink(url)));
            lc.addView(button("Open Claude", false, v -> openClaudeConnectors()));
        }
        lc.addView(button("New link (the old one stops working)", false, v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Make a new link?").setMessage("The old link stops working, and you'll need to add the new one in Claude.")
                .setPositiveButton("New link", (d, w) -> {
                    b.rotateToken();
                    showMore = false;
                    render();
                }).setNegativeButton("Cancel", null).show()));
        root.addView(lc);
        if (advancedProtection) root.addView(advancedProtectionCard());
        root.addView(permissionsCard());
        root.addView(privacyCard());

        LinearLayout o = card("⚙", MUTED, "Options", null);
        CheckBox boot = new CheckBox(this);
        boot.setText("Start when the phone starts");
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
        o.addView(linkChoice());
        root.addView(o);

        LinearLayout a = card("≡", MUTED, "What Claude did recently", null);
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        a.addView(recentBox);
        fillRecent(recentBox);
        root.addView(a);

        LinearLayout h = card("?", MUTED, "Help", "If something isn't working, copy the logs and send them to whoever helps you "
                + "(your link's secret is removed). To stop Thumbwire completely, pause it, or switch it off in your phone's "
                + "Accessibility settings.");
        h.addView(button("Copy logs", false, v -> copyLogs()));
        h.addView(button("Open-source licences", false, v -> showLicences()));
        root.addView(h);
        TextView made = text("Thumbwire, made by " + Credits.AUTHOR + ". Open source: " + Credits.PROJECT_URL + "\n" + Credits.NOTICE, 13, MUTED, false);
        made.setPadding(0, dp(16), 0, 0);
        made.setOnClickListener(v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(Credits.PROJECT_URL))));
        root.addView(made);
    }

    /**
     * Everything on screen that can change by itself. The tick redraws only when this changes,
     * because rebuilding the screen while a finger is down swallows the tap.
     */
    String uiState() {
        return showMore + "|" + b.setupDone() + "|" + b.claudeConnected() + "|" + b.prefs.getBoolean("welcomed", false)
                + "|" + b.prefs.getInt("a11y_tries", 0) + b.prefs.getInt("notif_tries", 0) + b.prefs.getBoolean("skip_notif", false)
                + b.prefs.getBoolean("skip_battery", false) + "|" + b.isRunning() + "|" + notificationsAllowed() + "|" + b.wasPaired()
                + "|" + b.connectorUrl() + "|" + b.tunnelError() + "|" + b.linkUp() + "|" + b.linkMode() + "|" + b.relayHost()
                + "|" + b.prefs.getBoolean("autostart", true) + b.prefs.getBoolean("keep_awake", true)
                + "|" + b.prefs.getString("cf_url", "") + "|" + b.prefs.getString("cf_token", "").length()
                + "|" + Grants.accessibility(this) + "|" + b.a11y.usingInApp() + "|" + Grants.notifications(this)
                + "|" + Grants.battery(this) + "|" + Grants.writeSettings(this) + "|" + Grants.allFiles() + "|" + Grants.oldHelper(this)
                + "|" + advancedProtection + "|" + permsState()
                + "|" + b.tools.policy.overrides() + "|" + b.tools.redactor.todaySummary();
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

    LinearLayout advancedProtectionCard() {
        return card("!", WARN, "Advanced Protection is on", "Android's Advanced Protection blocks apps like Thumbwire from using "
                + "accessibility, so Claude can't see or touch the screen while it's on. Turn it off in Settings › Security & "
                + "privacy › Advanced Protection to use Thumbwire.");
    }

    /** The recent-actions list. Refreshed on its own (not by redrawing the screen), so taps elsewhere aren't swallowed while Claude works. */
    private LinearLayout recentBox;
    private String shownAudit;

    void fillRecent(LinearLayout box) {
        shownAudit = b.audit.stamp();
        box.removeAllViews();
        List<String> recent = b.audit.tail(12);
        if (recent.isEmpty()) box.addView(text("Nothing yet.", 14, MUTED, false));
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US);
        for (String line : recent) {
            try {
                org.json.JSONObject j = new org.json.JSONObject(line);
                box.addView(text(f.format(new java.util.Date(j.getLong("t"))) + "  " + j.getString("tool") + "  " + j.getString("status"), 13, MUTED, false));
            } catch (Exception ignored) {
            }
        }
    }

    /** A fingerprint of the tools Claude sees (names, descriptions, inputs). */
    String toolsHash() {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(b.asset("tools.json"));
            StringBuilder h = new StringBuilder();
            for (int i = 0; i < 8; i++) h.append(String.format("%02x", d[i]));
            return h.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * True after an update that changed the tools, until the user taps Done. On a phone that has
     * no record yet (a new install, or an update from before this check), records the current
     * tools silently: there's nothing to re-approve that setup didn't already cover.
     */
    boolean toolsChanged() {
        String now = toolsHash(), seen = b.prefs.getString("tools_seen", null);
        if (now.isEmpty()) return false;
        if (seen == null) {
            b.prefs.edit().putString("tools_seen", now).apply();
            return false;
        }
        return !seen.equals(now);
    }

    /** Optional grants for the tools. */
    LinearLayout permissionsCard() {
        LinearLayout c = card("+", MUTED, "Optional permissions", "Each one lets Claude do a little more. Allow only what you want.");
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

    /**
     * How Claude reaches the phone: a Thumbwire relay (no setup), or the user's own Cloudflare
     * address. Switching restarts the link; the link (URL) changes with it.
     */
    View linkChoice() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(14), 0, 0);
        boolean relay = b.linkMode().equals("relay");
        box.addView(text("How Claude reaches this phone", 15, INK, true));
        box.addView(button((relay ? "● " : "○ ") + "Thumbwire relay (recommended, no setup)", false, v -> {
            if (b.relayHost().isEmpty() && drafts.get("relay_host") == null) {
                b.prefs.edit().putString("link", "relay").apply();
                render();
                Toast.makeText(this, "Enter the relay's address below, then tap Use this relay.", Toast.LENGTH_LONG).show();
                return;
            }
            b.setLink("relay", null);
            render();
        }));
        box.addView(button((relay ? "○ " : "● ") + "My own Cloudflare address (advanced)", false, v -> {
            b.setLink("cloudflare", null);
            render();
        }));
        if (relay) {
            box.addView(text("The relay gives this phone an address, so no domain or Cloudflare account is needed. Requests and "
                    + "answers pass through the relay's server, so only use a relay whose operator you trust.", 13, MUTED, false));
            EditText host = field("relay_host", "relay.example.com", b.relayHost());
            host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            host.setTextSize(13);
            box.addView(host);
            box.addView(button("Use this relay", false, v -> {
                String h = host.getText().toString().trim().replaceAll("^(https?|wss?)://", "").replaceAll("/+$", "");
                try {
                    dev.phonebridge.app.bridge.RelayClient.relayUri(h.isEmpty() ? "x" : (h.startsWith("10.0.2.2") || h.startsWith("127.0.0.1")
                            || h.startsWith("localhost") ? "ws://" + h : h));
                } catch (IllegalArgumentException e) {
                    Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                    return;
                }
                if (h.isEmpty()) {
                    Toast.makeText(this, "Enter the relay's address.", Toast.LENGTH_LONG).show();
                    return;
                }
                drafts.remove("relay_host");
                host.clearFocus();
                ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(host.getWindowToken(), 0);
                lastFieldActivity = 0;
                boolean local = h.startsWith("10.0.2.2") || h.startsWith("127.0.0.1") || h.startsWith("localhost");
                b.setLink("relay", local ? "ws://" + h : h);
                if (!b.isRunning()) BridgeService.start(this, BridgeService.ACTION_START);
                Toast.makeText(this, "Using the relay. Your link changes: update it in Claude.", Toast.LENGTH_LONG).show();
                render();
            }));
        } else {
            box.addView(fixedAddress());
        }
        return box;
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
