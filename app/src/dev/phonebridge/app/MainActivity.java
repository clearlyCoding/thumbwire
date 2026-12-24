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
    static final int INK = Brut.WHITE, MUTED = Brut.DIM, OK = Brut.ACCENT, ACCENT = Brut.ACCENT, WARN = Brut.WARN, BG = Brut.NAVY, CARD = Brut.CARD;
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
        e.setTextColor(Brut.WHITE);
        e.setHintTextColor(Brut.DIM);
        e.setTypeface(Brut.body);
        e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Brut.WHITE));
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
        Brut.load(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (getActionBar() != null) getActionBar().hide();
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(22);
        root.setPadding(p, dp(30), p, dp(44));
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
        t.setTypeface(bold ? Brut.heavy : Brut.body);
        t.setLineSpacing(0, 1.18f);
        return t;
    }

    TextView button(String s, boolean primary, View.OnClickListener l) {
        Brut.PushButton bt = new Brut.PushButton(this, s, primary, big);
        bt.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(big ? 16 : 10);
        bt.setLayoutParams(lp);
        return bt;
    }

    LinearLayout card(String mark, int markColor, String title, String body) {
        return card(mark, markColor, title, body, false);
    }

    LinearLayout card(String mark, int markColor, String title, String body, boolean dashed) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int d = dp(3);
        c.setBackground(new Brut.Box(CARD, Brut.WHITE, Brut.px(this, 2.5f), dashed ? 0 : Brut.BLUE, dashed ? 0 : d, dp(14), dashed));
        c.setPadding(dp(18), dp(16), dp(18) + (dashed ? 0 : d), dp(18) + (dashed ? 0 : d));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        c.setLayoutParams(lp);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        if (mark != null) {
            TextView m = text(mark, 20, markColor, true);
            m.setPadding(0, 0, dp(10), 0);
            head.addView(m);
        }
        head.addView(text(title, 18, INK, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(head);
        if (body != null) {
            TextView t = text(body, 15, MUTED, false);
            t.setPadding(0, dp(8), 0, 0);
            c.addView(t);
        }
        return c;
    }

    /** Big type and buttons on the main screens; Settings and help is denser. */
    private boolean big = true;
    /** The Settings and help screen is open. */
    private boolean showMore;
    /** The See Plus screen is open (on top of home or Settings and help). */
    private boolean showPlus;

    void render() {
        if (root == null) return;
        if (typing()) return; // rebuilding now would close the keyboard; the next tick catches up
        shownState = uiState();
        root.removeAllViews();
        recentBox = null;
        big = !showMore;
        if (b.lite) showPlus = false; // Lite has no plans to show
        accountPrompts(); // Lite signs in too, to link the phone to its account (no plans in Lite)
        if (showPlus) renderPlus();
        else if (showMore) renderMore();
        else if (!b.setupDone()) renderWizard();
        else if (!b.claudeConnected()) renderConnect();
        else if (b.allowAllPending()) renderSteps(4);
        else renderHome();
    }

    @Override
    public void onBackPressed() {
        if (showPlus) {
            showPlus = false;
            render();
        } else if (showMore) {
            showMore = false;
            render();
        } else super.onBackPressed();
    }

    /** A two-line headline: the first line white, the second in the accent blue. */
    void headline(String white, String blue) {
        TextView a = text(white, 38, Brut.WHITE, true);
        a.setLineSpacing(0, 1.0f);
        a.setLetterSpacing(-0.02f);
        a.setPadding(0, dp(18), 0, 0);
        root.addView(a);
        if (blue != null) {
            TextView b2 = text(blue, 38, Brut.ACCENT, true);
            b2.setLineSpacing(0, 1.0f);
            b2.setLetterSpacing(-0.02f);
            root.addView(b2);
        }
    }

    TextView body(String s) {
        TextView t = text(s, 18, Brut.WHITE, false);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(6), 0, dp(4));
        return t;
    }

    TextView small(String s) {
        TextView t = text(s, 15, Brut.DIM, false);
        t.setPadding(0, dp(12), 0, 0);
        return t;
    }

    TextView link(String s, View.OnClickListener l) {
        TextView t = text(s, 17, Brut.WHITE, true);
        t.setPaintFlags(t.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        t.setPadding(0, dp(20), 0, dp(6));
        t.setOnClickListener(l);
        return t;
    }

    View tagRow(String... tags) {
        Brut.Flow f = new Brut.Flow(this, dp(10), dp(12));
        f.setPadding(0, dp(18), 0, dp(4));
        for (String t : tags) f.addView(Brut.tag(this, t));
        return f;
    }

    View stepTag(int n, int of) {
        LinearLayout row = new LinearLayout(this);
        row.addView(Brut.tag(this, "STEP " + n + " OF " + of));
        return row;
    }

    /** The logo tile and the name, at the top of the welcome and home screens. */
    View brand() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.logo_tile);
        logo.setContentDescription("Thumbwire logo");
        row.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView name = text(b.lite ? "Thumbwire Lite" : "Thumbwire", 26, Brut.WHITE, true);
        name.setPadding(dp(14), 0, 0, 0);
        name.setLetterSpacing(-0.01f);
        row.addView(name);
        return row;
    }

    /** A numbered instruction line; `extra` (such as the switch) sits at its right. */
    View numbered(int n, String s, View extra) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView num = text(n + ".", 18, Brut.ACCENT, true);
        num.setMinWidth(dp(28));
        row.addView(num);
        row.addView(text(s, 18, Brut.WHITE, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (extra != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(12);
            lp.gravity = Gravity.CENTER_VERTICAL;
            row.addView(extra, lp);
        }
        return row;
    }

    void openAccessibility() {
        b.prefs.edit().putInt("a11y_tries", b.prefs.getInt("a11y_tries", 0) + 1).apply();
        openFirst(Grants.accessibilityScreen(this), new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    void openNotifications() {
        b.prefs.edit().putInt("notif_tries", b.prefs.getInt("notif_tries", 0) + 1).apply();
        openFirst(Grants.notificationScreen(this), new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    /**
     * Android 13+ blocks these switches for apps installed from a file until the user allows "restricted settings"
     * once in App info. That menu item only appears after the phone has shown its warning, which some phones word
     * "App was denied access" (Samsung, Android 17) and others "Restricted setting". A shortcut for each step.
     */
    LinearLayout restrictedHelp(String openLabel, String tapGrey, String retryLabel, String afterRetry, Runnable open) {
        LinearLayout c = card(null, 0, "Grey switch, or \"App was denied access\"?",
                "Phones block apps that don't come from the Play Store until you allow them once. Do these three "
                        + "steps in order:", true);
        // Android shows "Allow restricted settings" (and on Samsung the ⋮ menu itself) only after its warning.
        c.addView(cardStep(1, "Tap \"" + openLabel + "\" below, then " + tapGrey + " Your phone says \"App was denied "
                + "access\" or \"Restricted setting\": tap Close or OK. This makes the three dots ⋮ appear in step 2. "
                + "Already seen the warning? Go to step 2."));
        c.addView(button(openLabel, false, v -> open.run()));
        c.addView(cardStep(2, "Tap \"Open app info\" below. It opens Thumbwire's App info. Tap the three dots ⋮ at the "
                + "top right, then tap \"Allow restricted settings\". Confirm with your PIN, pattern or fingerprint."));
        c.addView(button("Open app info", false, v -> openFirst(Grants.appInfo(this))));
        c.addView(cardStep(3, "Press Back to come back here, then tap \"" + retryLabel + "\" below. " + afterRetry));
        c.addView(button(retryLabel, false, v -> open.run()));
        return c;
    }

    LinearLayout restrictedAccessibilityHelp() {
        return restrictedHelp("Open Accessibility", "tap the greyed-out Thumbwire" + (Grants.samsung()
                ? " (on Samsung: \"Installed apps\" first)." : "."), "Turn Thumbwire on", afterAccessibility(),
                this::openAccessibility);
    }

    /** What to tap once Accessibility opens. Android 14+ won't let apps open their own switch, so it's usually the list. */
    String afterAccessibility() {
        return "It opens Accessibility. Tap Thumbwire" + (Grants.samsung() ? " (on Samsung: \"Installed apps\", then Thumbwire)" : "")
                + ", turn the switch on, then tap Allow.";
    }

    /** A numbered line inside a card. */
    LinearLayout cardStep(int n, String s) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(16), 0, 0);
        TextView num = text(n + ".", 16, Brut.ACCENT, true);
        num.setMinWidth(dp(24));
        row.addView(num);
        row.addView(text(s, 16, INK, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    // ------------------------------------------------------------------ first-time setup

    void renderWizard() {
        boolean a11y = b.lite || Grants.accessibility(this); // Lite has no accessibility switch to turn on
        if (!b.prefs.getBoolean("welcomed", false)) {
            root.addView(brand());
            headline("You lead.", "Claude helps.");
            TextView bold = text("Don't tap. Just say it.", 22, Brut.WHITE, true);
            bold.setPadding(0, dp(22), 0, 0);
            root.addView(bold);
            TextView dim = text(b.lite ? "You ask, Claude handles your notifications, music, contacts and apps."
                    : "You ask, Claude does the tapping.", 18, Brut.DIM, false);
            dim.setPadding(0, dp(6), 0, 0);
            root.addView(dim);
            root.addView(tagRow("You stay in charge", "Free, MIT", "Android 11+"));
            TextView go = button("Let Claude help", true, v -> {
                b.prefs.edit().putBoolean("welcomed", true).apply();
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
                render();
            });
            ((LinearLayout.LayoutParams) go.getLayoutParams()).topMargin = dp(30);
            root.addView(go);
            TextView later = link("Not right now", v -> finish());
            later.setGravity(Gravity.CENTER_HORIZONTAL);
            root.addView(later);
            footer();
            return;
        }
        if (!a11y) {
            root.addView(stepTag(1, 4));
            headline("Turn on", "Thumbwire.");
            if (advancedProtection) root.addView(advancedProtectionCard());
            TextView intro = body("Your phone will open its Accessibility settings.");
            intro.setPadding(0, dp(18), 0, dp(4));
            root.addView(intro);
            root.addView(numbered(1, "Tap Thumbwire" + (Grants.samsung() ? " (on Samsung, tap \"Installed apps\" first)" : "") + ".", null));
            root.addView(numbered(2, "Turn the switch on, then tap Allow.", new Brut.DemoSwitch(this)));
            root.addView(numbered(3, android.os.Build.VERSION.SDK_INT >= 33
                    ? "Come back to this app, also if the switch is grey or your phone says \"App was denied access\": "
                    + "the fix is here." : "Come back to this app.", null));
            root.addView(small("Your phone warns that Thumbwire can see and control the screen. That's what lets Claude help you."));
            root.addView(button("Open settings", true, v -> openAccessibility()));
            if (android.os.Build.VERSION.SDK_INT >= 33 && b.prefs.getInt("a11y_tries", 0) > 0)
                root.addView(restrictedAccessibilityHelp());
            root.addView(link("Settings and help", v -> openMore()));
            footer();
            return;
        }
        boolean notif = Grants.notifications(this), batt = Grants.battery(this);
        if (!notif && !b.prefs.getBoolean("skip_notif", false)) {
            renderSteps(2);
            return;
        }
        if (!batt && !b.prefs.getBoolean("skip_battery", false)) {
            renderSteps(3);
            return;
        }
        // All set: start Thumbwire and go on to connecting Claude.
        b.prefs.edit().putBoolean("setup_done", true).apply();
        BridgeService.start(this, BridgeService.ACTION_START);
        renderSteps(4);
    }

    /** The four steps, the current one solid blue, with its action under the list. */
    void renderSteps(int current) {
        // Lite has no step 1 (it has no accessibility switch), so it shows steps 2 to 4 as three steps.
        headline(b.lite ? "Three steps." : "Four steps.", "All on the phone.");
        boolean notif = Grants.notifications(this), batt = Grants.battery(this);
        String[] names = {"Turn on Thumbwire", "Allow notifications", "Keep Thumbwire running", "Connect Claude"};
        boolean[] done = {Grants.accessibility(this), notif, batt, false};
        boolean[] skipped = {false, !notif && b.prefs.getBoolean("skip_notif", false), !batt && b.prefs.getBoolean("skip_battery", false), false};
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(14), 0, 0);
        int first = b.lite ? 1 : 0;
        for (int i = first; i < 4; i++)
            list.addView(stepRow(i + 1 - first, names[i], done[i] && i + 1 != current, i + 1 == current, skipped[i] && i + 1 != current));
        list.setPadding(0, dp(14), 0, dp(14));
        root.addView(list);

        if (current == 2) {
            if (b.lite) {
                // Google Play: say plainly what is shared, with whom and when, before asking for access.
                root.addView(body("Thumbwire Lite reads your notifications so Claude can read and answer them for you. "
                        + "A notification is sent to Claude, through Thumbwire's relay, only when you ask Claude about it. "
                        + "One-time codes and card numbers are hidden first."));
                root.addView(body("Tap the button, turn Thumbwire Lite on, tap Allow, then come back here."));
            } else {
                root.addView(body("So Claude can read and answer your messages when you ask. Tap the button, turn Thumbwire on, "
                        + "tap Allow, then come back here."));
            }
            root.addView(button(b.lite ? "Agree and allow notifications" : "Allow notifications", true, v -> openNotifications()));
            if (android.os.Build.VERSION.SDK_INT >= 33 && b.prefs.getInt("notif_tries", 0) > 0)
                root.addView(restrictedHelp("Open notification access", "tap Thumbwire's grey switch.", "Allow notifications",
                        "It opens Thumbwire's notification access: turn the switch on, then tap Allow.", this::openNotifications));
            root.addView(link("Skip for now", v -> {
                b.prefs.edit().putBoolean("skip_notif", true).apply();
                render();
            }));
        } else if (current == 3) {
            root.addView(body(b.lite ? "So Claude can reach your phone even when you're not using it. Tap the button, then tap "
                    + "\"App battery usage\" (or \"Battery\"), turn on \"Allow background usage\" and choose \"Unrestricted\"."
                    : "So Claude can reach your phone even when you're not using it. Tap the button, then tap Allow."));
            root.addView(button("Keep it running", true, v -> keepRunning()));
            if (Grants.samsung()) root.addView(small("On Samsung phones, also: Settings › Battery › Background usage limits › "
                    + "Never sleeping apps › add Thumbwire."));
            root.addView(link("Skip for now", v -> {
                b.prefs.edit().putBoolean("skip_battery", true).apply();
                render();
            }));
        } else if (b.claudeConnected()) {
            allowAllSteps();
        } else {
            connectSteps();
        }
        TextView foot = text("Your thumbs can take the day off.", 16, Brut.DIM, true);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.setPadding(0, dp(26), 0, 0);
        root.addView(foot);
        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    View stepRow(int n, String name, boolean done, boolean current, boolean skipped) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int d = dp(3);
        row.setBackground(new Brut.Box(current ? Brut.BLUE : Brut.CARD, Brut.WHITE, Brut.px(this, 2.5f), Brut.BLUE, d, dp(14), false));
        row.setPadding(dp(14), dp(12), dp(14) + d, dp(12) + d);
        row.addView(new Brut.StepCircle(this, n, done, current, skipped));
        TextView t = text(name, 18, skipped ? Brut.DIM : Brut.WHITE, true);
        t.setPadding(dp(14), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (skipped) row.addView(text("Skipped", 14, Brut.DIM, false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        row.setLayoutParams(lp);
        return row;
    }

    // ------------------------------------------------------------------ connect Claude

    void renderConnect() {
        renderSteps(4);
    }

    /** Step 4: the link, Claude's connector settings, and waiting for Claude to connect. */
    void connectSteps() {
        String url = b.connectorUrl();
        boolean up = b.linkUp();
        if (b.usingRelay()) {
            if (url == null || !up) {
                root.addView(body("Getting your link ready…"));
                String err = b.linkError();
                if (err != null) root.addView(small("Still trying: " + err + "\nCheck that your phone is online. Thumbwire keeps trying."));
            } else if (b.linkMoved()) {
                // Signed out: the account's link now reaches its newer phone.
                LinearLayout c = card("⚠", WARN, "This phone was signed out",
                        "Your Thumbwire account moved to a newer phone, and Claude's Thumbwire connector now reaches that "
                                + "phone. To use Claude with this phone again, sign in here: the connector moves back to this "
                                + "phone, with nothing to change in Claude.");
                c.addView(button("Sign in with Google", true, v -> {
                    b.accountMessage = "Opening the sign-in page…";
                    b.startAccountLink();
                    render();
                }));
                if (b.accountMessage != null) c.addView(small(b.accountMessage));
                root.addView(c);
            } else {
                if (b.linkChanged()) root.addView(linkChangedCard(url));
                TextView intro = body(b.linkChanged() ? "Then give Claude the new link:" : "Now tell Claude about your phone:");
                intro.setPadding(0, dp(18), 0, dp(2));
                root.addView(intro);
                root.addView(numbered(1, "Tap \"Copy my link\" below.", null));
                root.addView(numbered(2, "Tap \"Open Claude\" below. It opens Claude's connectors page. Sign in if asked.", null));
                root.addView(numbered(3, "Tap \"Add\", then \"Custom\", then \"Web\". (Older versions: \"Add custom "
                        + "connector\".)", null));
                root.addView(numbered(4, "Type Thumbwire as the name. Paste your link as the URL. Tap \"Continue\".", null));
                root.addView(numbered(5, "Under \"Authentication\", choose \"No sign in\". Tap \"Continue\" or \"Add\" until "
                        + "Thumbwire is added.", null));
                root.addView(button("Copy my link", true, v -> copyLink(url)));
                root.addView(button("Open Claude", false, v -> openClaudeConnectors()));
                LinearLayout w = card(null, 0, "Waiting for Claude…", "This screen moves on by itself as soon as Claude connects.");
                root.addView(w);
                root.addView(small("Your link: " + url + "\nKeep it private: anyone with it can use your phone."));
            }
        } else {
            root.addView(body("This copy of Thumbwire was built without a relay, so Claude has no way to reach your phone. "
                    + "Install Thumbwire from thumbwire.com instead."));
        }
        root.addView(link("I've already connected Claude", v -> b.markClaudeConnected(true)));
    }

    /**
     * Step 4, last part: Claude has connected, but asks before every action until Thumbwire's tools are set to
     * Always allow in its connector settings. Thumbwire can't see that setting, so the user says when it's done.
     */
    void allowAllSteps() {
        TextView intro = body("Claude is connected! One last thing, so Claude doesn't stop to ask you before every "
                + (b.lite ? "action:" : "tap:"));
        intro.setPadding(0, dp(18), 0, dp(2));
        root.addView(intro);
        root.addView(numbered(1, "Tap \"Open Claude\" below. It opens your connectors on claude.ai. Sign in if asked.", null));
        root.addView(numbered(2, "Tap Thumbwire.", null));
        root.addView(numbered(3, "Where it lists Thumbwire's tools, choose \"Always allow\" (not \"Always ask\"). If the tools "
                + "are in groups, do it for each group.", null));
        root.addView(numbered(4, "Come back here and tap \"I've set Always allow\".", null));
        root.addView(button("Open Claude", true, v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(YOUR_CONNECTORS)))));
        root.addView(button("I've set Always allow", false, v -> b.allowAllDone()));
        root.addView(small("If Claude still asks in a chat, choose \"Always allow\" there. After an update that changes "
                + "Thumbwire's tools, Claude asks again: set Always allow once more."));
    }

    void copyLink(String url) {
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Claude connector", url));
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show();
    }

    /** Claude's connectors page (where "Add" is) and the list of your own connectors (where each one's permissions are). */
    static final String CONNECTORS = "https://claude.ai/customize/connectors", YOUR_CONNECTORS = CONNECTORS + "/yours";

    void openClaudeConnectors() {
        open(new Intent(Intent.ACTION_VIEW, Uri.parse(CONNECTORS)));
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
        boolean a11y = b.lite || b.a11y.availableNow(); // never a network call on the main thread; Lite has no switch
        boolean up = b.linkUp();
        root.addView(brand());
        if (!running) {
            root.addView(statusTag("PAUSED"));
            headline("Thumbwire is paused.", "Claude can't use your phone.");
            root.addView(button("Turn Thumbwire on", true, v -> BridgeService.start(this, BridgeService.ACTION_START)));
        } else if (!a11y) {
            root.addView(statusTag("SWITCHED OFF"));
            headline("Thumbwire is off.", "Turn it back on.");
            root.addView(body("Thumbwire's switch in your phone's settings is off, so Claude can't see or tap your screen."));
            root.addView(button("Turn it on", true, v -> openAccessibility()));
            if (advancedProtection) root.addView(advancedProtectionCard());
            else if (android.os.Build.VERSION.SDK_INT >= 33)
                root.addView(restrictedAccessibilityHelp());
        } else if (!up) {
            root.addView(statusTag("OFFLINE"));
            headline("Waiting for the internet.", "It connects by itself.");
            String err = b.linkError();
            if (err != null) root.addView(small(err));
        } else if (Plan.state(b) == Plan.PLUS) {
            root.addView(statusTag("ON · PLUS"));
            headline("Thumbwire is on.", "Just ask Claude.");
            TextView ex = text("Say things like \"Read my latest messages\", \"Open Maps\" or \"Turn up the volume\".", 18, Brut.DIM, false);
            ex.setPadding(0, dp(14), 0, 0);
            root.addView(ex);
            root.addView(button("Open Claude", true, v -> openClaudeApp()));
        } else if (Plan.state(b) == Plan.ENDED) {
            root.addView(statusTag("PLUS ENDED"));
            headline("Plus has ended.", "You're back on Free.");
            root.addView(body("Claude still helps with notifications, music, contacts and apps. Renew Plus to get true "
                    + "hands-free back. Your link for Claude stays the same."));
            root.addView(button("Renew Plus", true, v -> openPlus()));
            root.addView(button("Open Claude", false, v -> openClaudeApp()));
        } else {
            root.addView(statusTag(b.lite ? "ON" : "ON · FREE")); // Lite has no plans
            headline("Just say it.", "You lead. Claude helps.");
            root.addView(checkList("Claude helps you:", Plan.FREE_ITEMS));
            root.addView(button("Open Claude", true, v -> openClaudeApp()));
            if (b.lite) {
                // Plain text only: no link, no plan, no price (Google Play).
                root.addView(small("Tapping and typing need the full version of Thumbwire (see thumbwire.com)."));
            } else {
                LinearLayout up2 = card(null, 0, "Want true hands-free?", "With Plus, Claude can control any app you can use by touch.");
                up2.addView(button("See Plus", false, v -> openPlus()));
                root.addView(up2);
            }
            if (!Grants.notifications(this)) root.addView(small("Claude can't read your notifications. You can turn that on "
                    + "in Settings and help."));
            if (b.lite && !Notify.overlay(this)) {
                root.addView(small("Android asks you to tap a notice each time Claude opens an app. To skip that, tap the "
                        + "button, choose Thumbwire Lite in the list and turn on \"Allow display over other apps\"."));
                root.addView(button("Let Claude open apps", false, v -> openOverlay()));
            }
        }
        if (running) root.addView(button("Pause Thumbwire", false, v -> BridgeService.start(this, BridgeService.ACTION_STOP)));

        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    /** A short heading with a ✓ line for each item. */
    LinearLayout checkList(String heading, String[] items) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(14), 0, 0);
        box.addView(text(heading, 18, Brut.WHITE, true));
        for (String item : items) {
            LinearLayout row = new LinearLayout(this);
            row.setPadding(0, dp(8), 0, 0);
            TextView tick = text("✓", 18, Brut.ACCENT, true);
            tick.setMinWidth(dp(28));
            row.addView(tick);
            row.addView(text(item, 17, Brut.WHITE, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            box.addView(row);
        }
        return box;
    }

    // ------------------------------------------------------------------ new link, account

    /** Thumbwire 2's new phone key changed the link: say why, and copy it in one tap. */
    LinearLayout linkChangedCard(String url) {
        LinearLayout c = card("⚠", WARN, "Your link changed",
                "Thumbwire 2 gives this phone a new, safer key, which the relay checks every time the phone connects. "
                        + "So a copied link alone can't reach your phone any more. Because of the new key, your link "
                        + "changed. Give Claude the new one, once: in Claude, remove the old Thumbwire connector "
                        + "and add it again with this link.");
        c.addView(button("Copy my link", true, v -> copyLink(url)));
        return c;
    }

    static final String ACCOUNT_PAGE = "https://thumbwire.com/account";

    /** Settings: Sign in with Google, the account this phone is linked to, and whether the relay verified it. */
    LinearLayout accountCard() {
        String acct = b.account();
        String trust = b.trust();
        String trustLine = trust.equals("verified") ? "✓ Verified: the official Thumbwire app, with its key in this phone's secure hardware."
                // The relay only knows the full app's package and key yet, so it calls Lite "modified": say nothing.
                : trust.equals("modified") ? b.lite ? null : "This copy of Thumbwire isn't the official app, so some features may be off."
                : trust.equals("unverified") ? "This phone couldn't be verified (no key attestation, or an unlocked bootloader), "
                + "so some features may be off." : null;
        LinearLayout c;
        if (!acct.isEmpty()) {
            c = card("◉", OK, "Your account", "This phone is linked to " + acct + ". Claude reaches it through your "
                    + "account's connector, which stays the same if you move to a new phone: just sign in there.");
            // Lite links no web page: the account page sells Plus, and Lite carries no Plus offer.
            if (!b.lite) c.addView(button("Manage your account", false, v -> openCustomTab(ACCOUNT_PAGE)));
            c.addView(button("Unlink this phone", false, v -> new android.app.AlertDialog.Builder(this)
                    .setTitle("Unlink this phone?").setMessage(b.lite
                            ? "Thumbwire Lite keeps working with its own link, and Claude needs that link again."
                            : "It stays on Thumbwire's Free features until you link it again.")
                    .setPositiveButton("Unlink", (d, w) -> b.unlink()).setNegativeButton("Cancel", null).show()));
        } else {
            c = card("◉", MUTED, "Sign in with Google", "Link this phone to your Thumbwire account"
                    + (b.lite ? ". " : ", which holds your plan. ")
                    + "One phone per account: signing in on a new phone later moves Claude there, with the same connector. "
                    + "You sign in on thumbwire.com, then confirm here.");
            c.addView(button("Sign in with Google", true, v -> {
                b.accountMessage = "Opening the sign-in page…";
                b.startAccountLink();
                render();
            }));
        }
        if (trustLine != null) {
            TextView t = text(trustLine, 14, MUTED, false);
            t.setPadding(0, dp(10), 0, 0);
            c.addView(t);
        }
        if (b.accountMessage != null) c.addView(small(b.accountMessage));
        return c;
    }

    /** Opens a page in a Custom Tab where the browser offers one (Google doesn't allow sign-in inside apps' own web views). */
    void openCustomTab(String url) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        Bundle extras = new Bundle();
        extras.putBinder("android.support.customtabs.extra.SESSION", null);
        i.putExtras(extras);
        open(i);
    }

    private String shownConfirm;

    /** Opens the sign-in page the relay sent, and asks the person on the phone once they confirmed on the web. */
    void accountPrompts() {
        String u = b.linkUrlToOpen;
        if (u != null) {
            b.linkUrlToOpen = null;
            b.accountMessage = "Sign in with Google in the browser, then confirm there and here.";
            openCustomTab(u);
        }
        String code = b.confirmCode, acct = b.confirmAccount;
        if (code == null || code.equals(shownConfirm)) return;
        shownConfirm = code;
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
                .setTitle("Link this phone to " + acct + "?")
                .setMessage("Only if that's your account and you just signed in on thumbwire.com. Your account has one phone: "
                        + "if another phone is linked, it's signed out, and Claude moves to this one with the same connector. "
                        + "Please answer yourself.")
                .setPositiveButton("Link", null)
                .setNegativeButton("Don't link", null)
                .setCancelable(false)
                .create();
        d.setOnShowListener(x -> {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> answerLink(d, true));
            d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> answerLink(d, false));
        });
        d.show();
    }

    /** Only the person may answer: a tap that comes from Claude while a tool runs is turned away. */
    void answerLink(android.app.Dialog d, boolean yes) {
        if (Tools.inCall != null) {
            Toast.makeText(this, "This question is for you, not Claude.", Toast.LENGTH_SHORT).show();
            return;
        }
        d.dismiss();
        b.answerLink(yes);
    }

    void openPlus() {
        showPlus = true;
        render();
    }

    /** Buying and signing in come with Stripe and Google sign-in; until then the buttons say so. */
    void plusNotYet() {
        Toast.makeText(this, "Plus isn't available yet. It's coming soon.", Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------------ see plus

    void renderPlus() {
        TextView back = link("‹ Back", v -> {
            showPlus = false;
            render();
        });
        back.setPadding(0, 0, 0, dp(4));
        root.addView(back);
        root.addView(statusTag(Plan.state(b) == Plan.ENDED ? "PLUS ENDED" : "YOU'RE ON FREE"));
        headline("True hands-free.", "You lead. Claude helps.");
        root.addView(body("With Plus, your whole phone works by voice. Free keeps notifications, music, contacts and apps."));
        LinearLayout c = card(null, 0, "Plus", null);
        TextView price = text(Plan.MONTHLY + " a month", 30, Brut.WHITE, true);
        price.setPadding(0, dp(6), 0, 0);
        c.addView(price);
        c.addView(text("or " + Plan.YEARLY + " a year", 15, MUTED, false));
        c.addView(checkList("Everything in Free, and Claude helps you:", Plan.PLUS_ITEMS));
        root.addView(c);
        root.addView(numbered(1, "One phone per account. Sign in on a new phone and Plus moves there. The old phone is signed out.", null));
        root.addView(numbered(2, "Claude is yours. Plus pays for Thumbwire, not for Claude. You use your own Claude plan.", null));
        root.addView(button(Plan.state(b) == Plan.ENDED ? "Renew Plus" : "Get Plus", true, v -> plusNotYet()));
        root.addView(button("I already have Plus", false, v -> plusNotYet()));
        root.addView(small("Not now? Claude keeps helping with notifications, music, contacts and apps on Free."));
        footer();
    }

    /** The plan card at the top of Settings and help. */
    LinearLayout planCard() {
        int st = Plan.state(b);
        if (st == Plan.PLUS) {
            LinearLayout c = card("★", ACCENT, "Your plan", null);
            LinearLayout row = new LinearLayout(this);
            row.setPadding(0, dp(10), 0, 0);
            row.addView(Brut.tag(this, "PLUS"));
            c.addView(row);
            TextView t = text((Plan.yearly(b) ? Plan.YEARLY + " a year" : Plan.MONTHLY + " a month")
                    + ". Claude can help you on this phone.", 15, INK, false);
            t.setPadding(0, dp(10), 0, 0);
            c.addView(t);
            TextView note = text("Plus works on one phone at a time. Signing in on another phone moves it there.", 15, MUTED, false);
            note.setPadding(0, dp(6), 0, 0);
            c.addView(note);
            c.addView(button("Manage plan", false, v -> plusNotYet()));
            return c;
        }
        LinearLayout c = card("★", ACCENT, "Your plan", st == Plan.ENDED
                ? "Plus has ended, so you're on Free. Claude still helps with notifications, music, contacts and apps."
                : "Free. Claude helps with notifications, music, contacts and apps. Plus adds true hands-free.");
        c.addView(button(st == Plan.ENDED ? "Renew Plus" : "See Plus", false, v -> openPlus()));
        return c;
    }

    /** The small state label above the home headline. */
    View statusTag(String s) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(26), 0, 0);
        TextView t = Brut.tag(this, "● " + s);
        row.addView(t);
        return row;
    }

    void footer() {
        TextView made = text("Thumbwire, by " + Credits.AUTHOR + ". Not made by Anthropic or Google.", 13, Brut.DIM, false);
        made.setPadding(0, dp(30), 0, 0);
        root.addView(made);
    }

    // ------------------------------------------------------------------ settings and help

    void renderMore() {
        TextView back = link("‹ Back", v -> {
            showMore = false;
            render();
        });
        back.setPadding(0, 0, 0, dp(4));
        root.addView(back);
        headline("Settings", "and help.");
        if (!b.lite) root.addView(planCard());
        String url = b.connectorUrl();
        LinearLayout lc = card("→", ACCENT, "Your link for Claude", url == null ? "The link appears here once Thumbwire is connected."
                : "Add it in Claude: Connectors › Add › Custom › Web, name Thumbwire, paste the link, \"No sign in\". Then "
                + "open Thumbwire in your connectors and choose \"Always allow\" for its tools. Keep the link private: anyone "
                + "with it can use this phone.");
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
        root.addView(accountCard());
        if (advancedProtection && !b.lite) root.addView(advancedProtectionCard()); // it only blocks accessibility
        root.addView(permissionsCard());
        root.addView(privacyCard());

        LinearLayout o = card("⚙", MUTED, "Options", null);
        CheckBox boot = new CheckBox(this);
        boot.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        boot.setText("Start when the phone starts");
        boot.setTextColor(INK);
        boot.setChecked(b.prefs.getBoolean("autostart", true));
        boot.setOnCheckedChangeListener((v, on) -> b.prefs.edit().putBoolean("autostart", on).apply());
        o.addView(boot);
        CheckBox awake = new CheckBox(this);
        awake.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        awake.setText("Answer instantly while the screen is off (uses a little more battery)");
        awake.setTextColor(INK);
        awake.setChecked(b.prefs.getBoolean("keep_awake", true));
        awake.setOnCheckedChangeListener((v, on) -> b.prefs.edit().putBoolean("keep_awake", on).apply());
        o.addView(awake);
        root.addView(o);

        LinearLayout a = card("≡", MUTED, "What Claude did recently", null);
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        a.addView(recentBox);
        fillRecent(recentBox);
        root.addView(a);

        LinearLayout h = card("?", MUTED, "Help", "If something isn't working, copy the logs and send them to whoever helps you "
                + "(your link's secret is removed). " + (b.lite ? "To stop Thumbwire Lite completely, pause it."
                : "To stop Thumbwire completely, pause it, or switch it off in your phone's Accessibility settings."));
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
        return b.account() + b.trust() + b.linkChanged() + b.linkMoved() + b.accountMessage + b.confirmCode
                + b.linkUrlToOpen + "|" + showMore + "|" + showPlus + Plan.state(b) + Plan.yearly(b) + "|" + b.setupDone() + "|" + b.claudeConnected() + b.allowAllPending() + "|" + b.prefs.getBoolean("welcomed", false)
                + "|" + b.prefs.getInt("a11y_tries", 0) + b.prefs.getInt("notif_tries", 0) + b.prefs.getBoolean("skip_notif", false)
                + b.prefs.getBoolean("skip_battery", false) + "|" + b.isRunning() + "|" + notificationsAllowed()
                + "|" + b.connectorUrl() + "|" + b.linkError() + "|" + b.linkUp() + "|" + b.relayHost()
                + "|" + b.prefs.getBoolean("autostart", true) + b.prefs.getBoolean("keep_awake", true)
                + "|" + Grants.accessibility(this) + "|" + b.a11y.usingInApp() + "|" + Grants.notifications(this)
                + "|" + Grants.battery(this) + "|" + Grants.writeSettings(this) + "|" + Grants.allFiles() + Notify.overlay(this)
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
                startActivity(i); // in Thumbwire's own task: Back, or closing a prompt, comes back here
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

    /** "Display over other apps": Android then lets Thumbwire open apps from the background without accessibility. */
    void openOverlay() {
        openFirst(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName())),
                new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
    }

    /** Battery: the full app asks Android directly; Lite opens its app info page (it doesn't hold the permission to ask, for Play). */
    void keepRunning() {
        if (b.lite) openFirst(Grants.appInfo(this), new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        else openFirst(Grants.batteryPrompt(this), new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
    }

    /** Lite: say what contacts are used for and get a yes before Android's own prompt (Google Play). */
    void askContacts() {
        new android.app.AlertDialog.Builder(this).setTitle("Let Claude look up your contacts?")
                .setMessage("When you ask, Thumbwire Lite looks up a contact's name, number or email and sends it to Claude through "
                        + "Thumbwire's relay. Nothing is sent unless you ask.")
                .setPositiveButton("Agree", (d, w) -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 2))
                .setNegativeButton("Not now", null).show();
    }

    /** Optional grants for the tools. */
    LinearLayout permissionsCard() {
        LinearLayout c = card("+", MUTED, "Optional permissions", "Each one lets Claude do a little more. Allow only what you want.");
        boolean data = true;
        for (String perm : DATA_PERMS) data &= Grants.granted(this, perm);
        Object[][] rows = b.lite ? new Object[][]{
                // Lite: only what its manifest has, each with what is shared and when (Google Play).
                {Grants.notifications(this), "Notification access: Claude reads and answers notifications when you ask",
                        (Runnable) this::openNotifications},
                {Grants.granted(this, Manifest.permission.READ_CONTACTS), "Contacts: Claude looks up a name or number when you ask",
                        (Runnable) this::askContacts},
                {Grants.battery(this), "Run in the background without Android putting Thumbwire Lite to sleep",
                        (Runnable) this::keepRunning},
                {Notify.overlay(this), "Display over other apps: Claude opens apps for you without a \"Tap to open\" notice",
                        (Runnable) this::openOverlay},
        } : new Object[][]{
                {Grants.notifications(this), "Notification access: read, answer and dismiss notifications", (Runnable) () ->
                        openFirst(Grants.notificationScreen(this), new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))},
                {data, "Contacts, call log, text messages and calendar", (Runnable) () -> requestPermissions(DATA_PERMS, 2)},
                {Grants.writeSettings(this), "Modify system settings: brightness, screen timeout, rotation, font size",
                        (Runnable) () -> openFirst(Grants.writeSettingsScreen(this))},
                {Grants.allFiles(), "All files access: read and save files", (Runnable) () -> openFirst(Grants.allFilesScreen(this))},
                {Grants.battery(this), "Run in the background without Android putting Thumbwire to sleep", (Runnable) () ->
                        openFirst(Grants.batteryPrompt(this), new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))},
                // Only matters while the accessibility switch is off (Free): with it on, Thumbwire opens apps itself.
                {Notify.overlay(this) || Grants.accessibility(this), "Display over other apps: open apps while Thumbwire's switch is off",
                        (Runnable) this::openOverlay},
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
                TextView bt = button("Allow", false, v -> act.run());
                bt.setSingleLine(true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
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
                + (b.lite ? "Claude never sees what's hidden. "
                : "Claude can still type a hidden code into a field (it never sees it), and must ask you here before seeing one. ")
                + "Password fields are never read.");
        String[][] opts = {{"mask_codes", "One-time codes", "1"}, {"mask_cards", "Card numbers", "1"}, {"mask_banks", "Bank account and IBAN numbers", "1"},
                {"mask_ids", "ID numbers (SSN, SIN)", "1"}, {"mask_emails", "Email addresses", "0"}, {"mask_phones", "Phone numbers", "0"}};
        for (String[] o : opts) {
            CheckBox cb = new CheckBox(this);
            cb.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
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
            TextView bt = button(AppPolicy.describe(cur), false, v -> {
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
            bt.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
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

    void open(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't open that screen: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
