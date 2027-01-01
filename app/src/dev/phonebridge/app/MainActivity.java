package dev.phonebridge.app;

import android.Manifest;
import dev.phonebridge.app.a11y.GuidePage;
import dev.phonebridge.app.a11y.InAppA11y;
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

import dev.phonebridge.app.bridge.AddPage;
import dev.phonebridge.app.bridge.AppPolicy;
import dev.phonebridge.app.bridge.OwnHand;
import dev.phonebridge.app.bridge.Assistant;
import dev.phonebridge.app.bridge.SetupFlow;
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
            lookForProof();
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
        b.setOnChange(() -> ui.post(() -> {
            connectedWhileGuiding();
            render();
        }));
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
        // The full app's setup asks for as little as it can; this one waits until something has worked.
        if ((b.lite ? b.prefs.getBoolean("welcomed", false) : b.setupDone() && proof().equals(SetupFlow.NONE)) && android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        advancedProtection = Grants.advancedProtection(this);
        if (b.setupDone()) BridgeService.start(this, BridgeService.ACTION_START);
    }

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
        shownAt = android.os.SystemClock.elapsedRealtime();
        ui.removeCallbacks(hintAgain);
        InAppA11y.guideStop(); // back here: this screen says what's next
        if (b != null && b.prefs.contains("await_switch")) b.prefs.edit().remove("await_switch").apply();
        ui.post(tick);
        ui.postDelayed(openByItself, 700);
    }

    @Override
    protected void onPause() {
        super.onPause();
        inFront = false;
        ui.removeCallbacks(tick);
        ui.removeCallbacks(openByItself);
    }

    /** Thumbwire's own screen is in front (the accessibility service asks, to see whether coming back worked). */
    public static volatile boolean inFront;

    /** When Thumbwire's own screen last came to the front, in elapsedRealtime; 0 before the first time. */
    public static volatile long shownAt;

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
    /** How to add Claude: with a tap on Allow, the link with its key filled in, or by hand. Each is the way out of the one before. */
    private static final int ALLOW = 0, FILLED = 1, BY_HAND = 2;
    private int addWay = ALLOW;

    /** The name of the assistant the user picked, as the screens call it. */
    private String ai = "Claude";

    void render() {
        if (root == null) return;
        if (typing()) return; // rebuilding now would close the keyboard; the next tick catches up
        shownState = uiState();
        ai = b.assistant().title;
        root.removeAllViews();
        recentBox = null;
        big = !showMore;
        if (showMore) renderMore();
        else if (!b.lite) renderNext();
        else if (!b.setupDone()) renderWizard();
        else if (!b.claudeConnected()) renderConnect();
        else if (b.allowAllPending()) renderSteps(4);
        else renderHome();
    }

    @Override
    public void onBackPressed() {
        if (showMore) {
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

    /** Opens Thumbwire's switch, or as near to it as this phone allows, with a short message on top saying what to tap there. */
    void openAccessibility() {
        // await_switch: when the switch goes on, Thumbwire comes back by itself (ThumbwireA11yService.comeBack).
        b.prefs.edit().putInt("a11y_tries", b.prefs.getInt("a11y_tries", 0) + 1).putLong("await_switch", System.currentTimeMillis()).apply();
        boolean own = android.os.Build.VERSION.SDK_INT >= 31, samsung = Grants.samsung();
        java.util.List<Intent> ways = new java.util.ArrayList<>();
        java.util.List<SetupFlow.Landed> lands = new java.util.ArrayList<>();
        if (own) {
            ways.add(Grants.accessibilityScreen(this));
            lands.add(SetupFlow.Landed.OWN_SWITCH);
        }
        if (samsung) {
            ways.add(Grants.samsungInstalledApps());
            lands.add(SetupFlow.Landed.LIST);
        }
        ways.add(Grants.accessibilityList(this));
        lands.add(samsung ? SetupFlow.Landed.ACCESSIBILITY : SetupFlow.Landed.LIST);
        int at = openFirst(ways.toArray(new Intent[0]));
        if (at >= 0) hint(SetupFlow.switchHint(lands.get(at), samsung));
    }

    /** What to tap on Android's own screen, as a short message near the bottom: nothing of Thumbwire's can float there yet. */
    void hint(String s) {
        hintText = s;
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        ui.removeCallbacks(hintAgain);
        ui.postDelayed(hintAgain, 4500);
    }

    private String hintText = "";
    /** Once more, for someone who was still finding their way when the first one went. */
    private final Runnable hintAgain = () -> {
        if (!inFront && !isFinishing()) Toast.makeText(getApplicationContext(), hintText, Toast.LENGTH_LONG).show();
    };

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

    LinearLayout restrictedNotificationHelp() {
        return restrictedHelp("Open notification access", "tap Thumbwire's grey switch.", "Allow notifications",
                "It opens Thumbwire's notification access: turn the switch on, then tap Allow.", this::openNotifications);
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

    private String proof() { return b.prefs.getString("proof", SetupFlow.NONE); }

    private SetupFlow.Screen nextScreen() {
        SetupFlow.State s = new SetupFlow.State();
        s.sdk = android.os.Build.VERSION.SDK_INT;
        s.on = Grants.accessibility(this);
        s.battery = Grants.battery(this);
        s.skipBattery = b.prefs.getBoolean("skip_battery", false);
        s.setupDone = b.setupDone();
        s.connected = b.claudeConnected();
        s.allowPending = b.allowAllPending();
        s.chatGpt = b.assistant() == Assistant.CHATGPT;
        s.tries = b.prefs.getInt("a11y_tries", 0);
        s.advancedProtection = advancedProtection;
        s.proof = proof();
        return SetupFlow.next(s);
    }

    /** The screen that comes next (SetupFlow decides), for the full app. */
    void renderNext() {
        SetupFlow.Screen next = nextScreen();
        if (next == SetupFlow.Screen.CONNECT && !b.setupDone()) {
            // The phone's own part is done: start Thumbwire and go on to connecting. From here on the first thing it does is worth showing.
            b.prefs.edit().putBoolean("setup_done", true).putString("proof", SetupFlow.WAITING)
                    .putLong("proof_since", System.currentTimeMillis()).apply();
            BridgeService.start(this, BridgeService.ACTION_START);
            shownState = uiState();
        }
        switch (next) {
            case START: renderStart(); break;
            case BLOCKED: renderBlocked(); break;
            case KEEP_RUNNING: renderKeepRunning(); break;
            case CONNECT:
                headline("Connect", ai + "."); // the page that matters is the assistant's own, so only what to tap there
                connectSteps();
                setupFoot();
                break;
            case ALWAYS_ALLOW:
                headline(ai + " is connected.", b.assistant() == Assistant.CHATGPT ? "How to start:" : "One last thing.");
                allowAllSteps();
                setupFoot();
                break;
            case TRY: renderTry(); break;
            case WORKS: renderWorks(); break;
            default: renderHome();
        }
    }

    private void setupSteps(int current) {
        boolean batt = Grants.battery(this);
        stepList(new String[]{"Turn on Thumbwire", "Keep it running", "Connect your AI"}, // which one is asked there
                new boolean[]{Grants.accessibility(this), batt, false},
                new boolean[]{false, !batt && b.prefs.getBoolean("skip_battery", false), false}, current);
    }

    /** One start screen with one thing on it: the switch, as it looks on the phone's next screen, and the button that opens it. */
    private void renderStart() {
        root.addView(brand());
        headline("Turn on", "one switch.");
        TextView why = body("Then Claude or ChatGPT can tap for you, when you ask.");
        why.setPadding(0, dp(14), 0, 0);
        root.addView(why);
        if (advancedProtection) root.addView(advancedProtectionCard());
        LinearLayout c = card(null, 0, Grants.samsung() ? "Tap Installed apps, then find this:" : "On the next screen, find this:", null);
        c.addView(switchPicture());
        TextView then = text("Tap it, turn it on, tap Allow.", 18, Brut.WHITE, true);
        then.setPadding(0, dp(14), 0, 0);
        c.addView(then);
        root.addView(c);
        TextView go = button("Open the switch", true, v -> {
            b.prefs.edit().putBoolean("welcomed", true).apply();
            openAccessibility();
        });
        ((LinearLayout.LayoutParams) go.getLayoutParams()).topMargin = dp(26);
        root.addView(go);
        root.addView(small("Your phone will warn you that Thumbwire can see and control the screen. That is what the switch does. "
                + "You can turn it off at any time."));
        TextView later = link("Not right now", v -> finish());
        later.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(later);
        if (b.prefs.getInt("a11y_tries", 0) > 0) root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    /** Thumbwire's line in Android's settings, its switch turning on. A picture: it does nothing. */
    private View switchPicture() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(new Brut.Box(0xfff7f8fc, 0xfff7f8fc, 0, 0, 0, dp(12), false));
        row.setPadding(dp(14), dp(14), dp(14), dp(14));
        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.drawable.logo_tile);
        row.addView(logo, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView t = text("Thumbwire", 18, 0xff1c1f26, true);
        t.setPadding(dp(12), 0, dp(8), 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(new Brut.DemoSwitch(this));
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        row.setLayoutParams(lp);
        return row;
    }

    /** A numbered circle, what to do, and what it looks like on Android's screen. */
    private View askRow(int n, String s, View look) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, 0);
        row.addView(new Brut.StepCircle(this, n, false, false, false));
        TextView t = text(s, 18, Brut.WHITE, true);
        t.setPadding(dp(12), 0, dp(8), 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (look != null) row.addView(look);
        return row;
    }

    /** A line of Android's App info page as it looks there, with the spot to tap ringed. A picture: it does nothing. */
    private View picture(String s, boolean dots) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(new Brut.Box(0xfff7f8fc, dots ? 0xfff7f8fc : Brut.WARN, Brut.px(this, 3), 0, 0, dp(8), false));
        row.setPadding(dp(14), dp(8), dp(8), dp(8));
        TextView t = text(s, 15, 0xff1c1f26, false);
        t.setMinHeight(dp(30));
        t.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (dots) {
            TextView d = text("⋮", 20, 0xff1c1f26, true);
            d.setGravity(Gravity.CENTER);
            d.setLineSpacing(0, 1);
            d.setIncludeFontPadding(false);
            d.setBackground(new Brut.Box(0, Brut.WARN, Brut.px(this, 3), 0, 0, dp(16), false));
            row.addView(d, new LinearLayout.LayoutParams(dp(32), dp(32)));
        }
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    /** The switch wouldn't go on: Android's "Restricted setting", in one screen with one button. */
    private void renderBlocked() {
        headline("Your phone", "said no.");
        TextView why = body("It does this once for apps that didn't come from a store. You can unlock it.");
        why.setPadding(0, dp(16), 0, 0);
        root.addView(why);
        LinearLayout c = card(null, 0, "On the next screen", null);
        c.addView(askRow(1, "Tap the three dots", null));
        c.addView(picture("App info", true));
        c.addView(askRow(2, "Tap this line", null));
        c.addView(picture("Allow restricted settings", false));
        c.addView(askRow(3, "Come back here", null));
        root.addView(c);
        root.addView(small("Your phone may ask for your PIN or fingerprint. Then the switch opens again by itself."));
        TextView go = button("Unlock it", true, v -> {
            unlocking = true;
            if (openFirst(Grants.appInfo(this)) >= 0) hint(SetupFlow.UNLOCK_HINT);
        });
        ((LinearLayout.LayoutParams) go.getLayoutParams()).topMargin = dp(24);
        root.addView(go);
        root.addView(button("Open the switch again", false, v -> openAccessibility()));
        root.addView(small("No three dots, or no such line? They only show after your phone has said no. Open the switch again, tap "
                + "Thumbwire's grey switch once, close the message, then come back here."));
        TextView ask = link("Why does my phone ask this?", v -> new android.app.AlertDialog.Builder(this).setTitle("Why does my phone ask this?")
                .setMessage("Android blocks apps that didn't come from a store from seeing and controlling the screen until you say it's "
                        + "fine, because some bad apps misuse it.\n\nThumbwire needs it so Claude or ChatGPT can tap for you when you ask. Its code is "
                        + "public, and you can turn the switch off at any time.")
                .setPositiveButton("OK", null).show());
        ask.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(ask);
        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    private void renderKeepRunning() {
        headline("Thumbwire is on.", null);
        setupSteps(2);
        root.addView(body("So your phone can answer when you're not using it."));
        root.addView(button("Keep it running", true, v -> askBattery()));
        if (Grants.samsung()) root.addView(small(SAMSUNG_SLEEP));
        root.addView(link("Skip for now", v -> {
            b.prefs.edit().putBoolean("skip_battery", true).apply();
            render();
        }));
        setupFoot();
    }

    /** Android's battery question, with the guide at the top of the screen, clear of it. */
    private void askBattery() {
        b.prefs.edit().putBoolean("battery_asked", true).apply();
        InAppA11y.guideTop("One more: tap Allow", "So it stays ready when you ask", 60_000);
        keepRunning();
    }

    /** "Unlock it" sent them to App info. Not kept over a restart: then the button is simply there again. */
    private boolean unlocking;

    /** The two things setup opens without another tap here: the battery question, once, and the switch again after "Unlock it". */
    private final Runnable openByItself = () -> {
        if (b == null || b.lite || showMore || !inFront || typing()) return;
        SetupFlow.Auto auto = SetupFlow.auto(nextScreen(), b.prefs.getBoolean("battery_asked", false), unlocking);
        unlocking = false;
        if (auto == SetupFlow.Auto.BATTERY_QUESTION) askBattery();
        else if (auto == SetupFlow.Auto.SWITCH_AGAIN) openAccessibility();
    };

    /** The floating guide on the assistant's page, in the browser or its app and nowhere else. */
    private void guide(GuidePage page) {
        java.util.Set<String> apps = new java.util.HashSet<>();
        apps.add(b.assistant().mainApp);
        Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE);
        for (android.content.pm.ResolveInfo i : getPackageManager().queryIntentActivities(web, PackageManager.MATCH_ALL))
            apps.add(i.activityInfo.packageName);
        InAppA11y.guideAt(page, apps, 3 * 60_000);
    }

    private boolean wasConnected;

    /** The assistant connected while its page was still open: say so there. Not pulled back here, since its page may need one more tap. */
    private void connectedWhileGuiding() {
        boolean now = b.claudeConnected();
        if (now && !wasConnected && !b.lite && !inFront && proof().equals(SetupFlow.WAITING)) {
            InAppA11y.guideStop();
            Toast.makeText(getApplicationContext(), ai + " found your phone. Finish here, then go back to Thumbwire.", Toast.LENGTH_LONG).show();
        }
        wasConnected = now;
    }

    private String proofAudit = "";

    /** Waiting for the first thing the assistant does: once it's in the action log, "It works" says what it was. */
    private void lookForProof() {
        if (b == null || !proof().equals(SetupFlow.WAITING) || !b.claudeConnected()) return;
        String stamp = b.audit.stamp();
        if (stamp.equals(proofAudit)) return;
        proofAudit = stamp;
        String did = SetupFlow.firstAction(b.audit.tail(40), b.prefs.getLong("proof_since", 0), b.dev::label);
        if (did != null) b.prefs.edit().putString("proof", SetupFlow.DONE).putString("proof_did", did).apply();
    }

    private void proofSeen() {
        b.prefs.edit().remove("proof").remove("proof_did").remove("proof_since").apply();
        render();
    }

    private void renderTry() {
        root.addView(brand());
        headline(ai + " is connected.", "Try it out.");
        boolean gpt = b.assistant() == Assistant.CHATGPT;
        LinearLayout c = card(null, 0, gpt ? "In ChatGPT, type @, pick Thumbwire, and say:" : "Open Claude and say:", null);
        TextView say = text("\"Open Maps\"", 26, Brut.ACCENT, true);
        say.setPadding(0, dp(10), 0, 0);
        c.addView(say);
        root.addView(c);
        root.addView(button("Open " + ai, true, v -> openAssistantApp()));
        TextView skip = link("Skip this", v -> proofSeen());
        skip.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(skip);
        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    private void renderWorks() {
        LinearLayout mark = new LinearLayout(this);
        mark.addView(new Brut.BigCheck(this));
        root.addView(mark);
        headline("It works.", null);
        TextView did = text(ai + " " + b.prefs.getString("proof_did", "used your phone") + ".", 28, Brut.ACCENT, true);
        did.setLineSpacing(0, 1.05f);
        root.addView(did);
        TextView t = body("You asked, " + ai + " did the tapping. You can close this now.");
        t.setPadding(0, dp(14), 0, 0);
        root.addView(t);
        if (Grants.notifications(this)) {
            root.addView(card("✓", OK, "Messages too", ai + " can read and answer your messages when you ask."));
        } else if (!b.prefs.getBoolean("skip_notif", false)) {
            LinearLayout c = card(null, 0, "Want this too?", ai + " can read and answer your messages when you ask.");
            c.addView(button("Allow notifications", false, v -> openNotifications()));
            TextView no = link("Not now", v -> {
                b.prefs.edit().putBoolean("skip_notif", true).apply();
                render();
            });
            no.setGravity(Gravity.CENTER_HORIZONTAL);
            c.addView(no);
            root.addView(c);
            if (android.os.Build.VERSION.SDK_INT >= 33 && b.prefs.getInt("notif_tries", 0) > 0) root.addView(restrictedNotificationHelp());
        }
        TextView go = button("Open " + ai, true, v -> {
            openAssistantApp();
            proofSeen();
        });
        ((LinearLayout.LayoutParams) go.getLayoutParams()).topMargin = dp(26);
        root.addView(go);
        TextView done = link("Done", v -> proofSeen());
        done.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(done);
        TextView foot = text("Your thumbs can take the day off.", 16, Brut.DIM, true);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.setPadding(0, dp(18), 0, 0);
        root.addView(foot);
        footer();
    }

    // ------------------------------------------------------------------ first-time setup, Thumbwire Lite

    void renderWizard() {
        if (!b.prefs.getBoolean("welcomed", false)) {
            root.addView(brand());
            headline("You lead.", ai + " helps.");
            TextView bold = text("Don't tap. Just say it.", 22, Brut.WHITE, true);
            bold.setPadding(0, dp(22), 0, 0);
            root.addView(bold);
            TextView dim = text("You ask, " + ai + " handles your notifications, music, contacts and apps.", 18, Brut.DIM, false);
            dim.setPadding(0, dp(6), 0, 0);
            root.addView(dim);
            TextView which = text("Which one do you use?", 16, Brut.WHITE, true);
            which.setPadding(0, dp(22), 0, 0);
            root.addView(which);
            root.addView(assistantPicker());
            root.addView(tagRow("You stay in charge", "Free, MIT", "Android 11+"));
            TextView go = button("Let " + ai + " help", true, v -> {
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

    /** The three steps, the current one solid blue, with its action under the list. current: 2 to 4, from when the full app's switch was step 1. */
    void renderSteps(int current) {
        headline("Three steps.", "All on the phone.");
        boolean notif = Grants.notifications(this), batt = Grants.battery(this);
        String[] names = {"Allow notifications", "Keep Thumbwire running", "Connect " + ai};
        boolean[] done = {notif, batt, false};
        boolean[] skipped = {!notif && b.prefs.getBoolean("skip_notif", false), !batt && b.prefs.getBoolean("skip_battery", false), false};
        stepList(names, done, skipped, current - 1);

        if (current == 2) {
            // Google Play: say plainly what is shared, with whom and when, before asking for access.
            root.addView(body("Thumbwire Lite reads your notifications so " + ai + " can read and answer them for you. "
                    + "A notification is sent to " + ai + ", through Thumbwire's relay, only when you ask " + ai + " about it. "
                    + "One-time codes and card numbers are hidden first."));
            root.addView(body("Tap the button, turn Thumbwire Lite on, tap Allow, then come back here."));
            root.addView(button("Agree and allow notifications", true, v -> openNotifications()));
            if (android.os.Build.VERSION.SDK_INT >= 33 && b.prefs.getInt("notif_tries", 0) > 0) root.addView(restrictedNotificationHelp());
            root.addView(link("Skip for now", v -> {
                b.prefs.edit().putBoolean("skip_notif", true).apply();
                render();
            }));
        } else if (current == 3) {
            root.addView(body("So " + ai + " can reach your phone even when you're not using it. Tap the button, then tap "
                    + "\"App battery usage\" (or \"Battery\"), turn on \"Allow background usage\" and choose \"Unrestricted\"."));
            root.addView(button("Keep it running", true, v -> keepRunning()));
            if (Grants.samsung()) root.addView(small(SAMSUNG_SLEEP));
            root.addView(link("Skip for now", v -> {
                b.prefs.edit().putBoolean("skip_battery", true).apply();
                render();
            }));
        } else if (b.claudeConnected()) {
            allowAllSteps();
        } else {
            connectSteps();
        }
        setupFoot();
    }

    static final String SAMSUNG_SLEEP = "On Samsung phones, also: Settings › Battery › Background usage limits › "
            + "Never sleeping apps › add Thumbwire.";

    /** The steps as a list; current counts from 1. */
    void stepList(String[] names, boolean[] done, boolean[] skipped, int current) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(14), 0, dp(14));
        for (int i = 0; i < names.length; i++) {
            boolean now = i + 1 == current;
            list.addView(stepRow(i + 1, names[i], done[i] && !now, now, skipped[i] && !now));
        }
        root.addView(list);
    }

    void setupFoot() {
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

    /** The last step: the link, the assistant's own settings, and waiting for it to connect. */
    void connectSteps() {
        String url = b.connectorUrl();
        boolean up = b.linkUp(), gpt = b.assistant() == Assistant.CHATGPT;
        if (!b.lite && proof().equals(SetupFlow.WAITING)) { // the full app's first setup asks here, where it first matters
            TextView which = text("Which one do you use?", 16, Brut.WHITE, true);
            which.setPadding(0, dp(8), 0, 0);
            root.addView(which);
        }
        root.addView(assistantPicker());
        if (b.usingRelay()) {
            if (url == null || !up) {
                root.addView(body("Getting your link ready…"));
                String err = b.linkError();
                if (err != null) root.addView(small("Still trying: " + err + "\nCheck that your phone is online. Thumbwire keeps trying."));
            } else {
                if (b.linkChanged()) root.addView(linkChangedCard(url));
                if (b.lite || b.linkChanged()) {
                    TextView intro = body(b.linkChanged() ? "Then give " + ai + " the new link:" : "Now tell " + ai + " about your phone:");
                    intro.setPadding(0, dp(18), 0, dp(2));
                    root.addView(intro);
                }
                int way = addWay == ALLOW && b.signInUrl() == null ? FILLED : addWay; // only the private link can ask for Allow
                String[] steps = gpt ? CHATGPT_STEPS : way == ALLOW ? CLAUDE_ALLOW : way == FILLED ? CLAUDE_STEPS : CLAUDE_BY_HAND;
                for (int i = 0; i < steps.length; i++) root.addView(numbered(i + 1, steps[i], null));
                if (gpt || way != BY_HAND) root.addView(addButton(url, way));
                else {
                    root.addView(button("Copy my link", true, v -> copyLink(url)));
                    root.addView(button("Open Claude", false, v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(AddPage.CLAUDE)))));
                }
                if (!gpt) root.addView(link(way == ALLOW ? "Didn't work? Try another way" : way == FILLED ? "Form empty? Add it by hand" : "Start over the easy way", v -> {
                    addWay = way == ALLOW ? FILLED : way == FILLED ? BY_HAND : ALLOW;
                    render();
                }));
                if (gpt) root.addView(small("ChatGPT's app can't add a phone, only its website can. "
                        + "No \"Plugins\" on the website? Turn on \"Desktop site\" in your browser's menu, or use a computer. "
                        + "Still missing? Your ChatGPT plan may not allow it."));
                LinearLayout w = card(null, 0, "Waiting for " + ai + "…", "This screen moves on by itself as soon as " + ai + " connects.");
                root.addView(w);
                if (!gpt && way == ALLOW) root.addView(small("Your phone's key stays out of your browser. Claude can use your phone only after you tap Allow."));
                else root.addView(small("Your link: " + url + "\nKeep it private: anyone with it can use your phone."
                        + (gpt || way == BY_HAND ? "" : " The filled-in form also leaves it in your browser's history, which your browser may save to your account.")));
            }
        } else {
            root.addView(body("This copy of Thumbwire was built without a relay, so " + ai + " has no way to reach your phone. "
                    + "Install Thumbwire from thumbwire.com instead."));
        }
        root.addView(link("I've already connected " + ai, v -> b.markClaudeConnected(true)));
    }

    /** The address in Claude's form has no key in it; the phone asks the person instead (see SignIn). */
    static final String[] CLAUDE_ALLOW = {
            "Tap \"Add to Claude\" below. It opens Claude's website. Sign in if asked.",
            "Everything is filled in. Tap \"Continue\". If it asks about \"Authentication\", choose \"Sign in now\". Tap \"Add\", and \"Connect\" if you see it.",
            "Tap \"Open Thumbwire\", then \"Allow\"."};

    /** Claude's form opens filled in, key included (see AddPage), so all that's left is to check it and confirm. */
    static final String[] CLAUDE_STEPS = {
            "Tap \"Add to Claude\" below. It opens Claude's website. Sign in if asked.",
            "The name and your link are already filled in. Tap \"Continue\".",
            "If it asks about \"Authentication\", choose \"No sign in\". Tap \"Add\"."};

    /** The same without the filled-in form, in case Claude's website shows it empty. */
    static final String[] CLAUDE_BY_HAND = {
            "Tap \"Copy my link\" below.",
            "Tap \"Open Claude\" below. It opens Claude's connectors page. Sign in if asked.",
            "Tap \"Add\", then \"Custom\", then \"Web\". (Older versions: \"Add custom connector\".)",
            "Type Thumbwire as the name. Paste your link as the URL. Tap \"Continue\".",
            "Under \"Authentication\", choose \"No sign in\". Tap \"Continue\" or \"Add\" until Thumbwire is added."};

    /** From OpenAI's help page on custom MCP servers, December 2026. */
    static final String[] CHATGPT_STEPS = {
            "Tap \"Copy link and open ChatGPT\" below. Sign in if asked.",
            "Tap the plus, then \"Add custom MCP server\".",
            "Type Thumbwire as the name. Paste your link as the address. Choose \"No authentication\".",
            "ChatGPT warns you about servers it hasn't checked. Read it, and tick the box if you agree. Then create it and tap install."};

    /** Claude or ChatGPT: two buttons side by side, the picked one solid. Everything on screen then speaks of that one. */
    LinearLayout assistantPicker() {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(10), 0, 0);
        for (Assistant a : Assistant.values()) {
            boolean on = b.assistant() == a;
            TextView t = button((on ? "✓ " : "") + a.title, on, v -> {
                if (b.assistant() == a) return;
                b.choose(a);
                render();
            });
            t.setContentDescription(a.title + (on ? ", picked" : ""));
            // Half a row each: less side padding, so "✓ ChatGPT" stays on one line on a narrow phone.
            t.setPadding(dp(8), t.getPaddingTop(), dp(8) + t.getPaddingRight() - t.getPaddingLeft(), t.getPaddingBottom());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (a != Assistant.values()[0]) lp.leftMargin = dp(12);
            t.setLayoutParams(lp);
            row.addView(t);
        }
        return row;
    }

    /**
     * The last step's second half. Claude asks before every action until Thumbwire's tools are set to Always allow in its
     * connector settings; Thumbwire can't see that setting, so the user says when it's done. ChatGPT decides
     * for itself when to ask, so there it's only how to start.
     */
    void allowAllSteps() {
        boolean gpt = b.assistant() == Assistant.CHATGPT;
        // The full app's headline already says it's connected.
        TextView intro = body(!b.lite ? (gpt ? "To use your phone in a chat:" : "So Claude doesn't stop to ask you before every tap:")
                : gpt ? "ChatGPT is connected! To use your phone in a chat:"
                : "Claude is connected! One last thing, so Claude doesn't stop to ask you before every action:");
        intro.setPadding(0, dp(18), 0, dp(2));
        root.addView(intro);
        if (gpt) {
            root.addView(numbered(1, "Start a new chat in ChatGPT.", null));
            root.addView(numbered(2, b.privateSwitched() ? "Type @ and pick Thumbwire Private, the new one." : "Type @ and pick Thumbwire.", null));
            root.addView(numbered(3, "Say what you want, like \"open Maps\".", null));
            if (b.privateSwitched()) root.addView(numbered(4, "Remove the old Thumbwire on ChatGPT's website. It no longer works.", null));
            root.addView(small("ChatGPT asks you before it changes anything on your phone. You say yes by tapping, also while you talk to "
                    + "it. If it offers to remember your yes for the chat, it asks less."));
            root.addView(button("Open ChatGPT", true, v -> {
                b.allowAllDone();
                openAssistantApp();
            }));
            root.addView(button("Got it", false, v -> b.allowAllDone()));
            return;
        }
        root.addView(numbered(1, "Tap \"Open Claude\" below. It opens your connectors on claude.ai. Sign in if asked.", null));
        boolean switched = b.privateSwitched();
        root.addView(numbered(2, switched ? "Tap Thumbwire Private, the new one." : "Tap Thumbwire.", null));
        root.addView(numbered(3, "Where it lists Thumbwire's tools, choose \"Always allow\" (not \"Always ask\"). If the tools "
                + "are in groups, do it for each group.", null));
        if (switched) root.addView(numbered(4, "Remove the old Thumbwire from the list. It no longer works.", null));
        root.addView(numbered(switched ? 5 : 4, "Come back here and tap \"I've set Always allow\".", null));
        root.addView(button("Open Claude", true, v -> {
            open(new Intent(Intent.ACTION_VIEW, Uri.parse(AddPage.CLAUDE_YOURS)));
            guide(GuidePage.ALWAYS_ALLOW);
        }));
        root.addView(button("I've set Always allow", false, v -> b.allowAllDone()));
        root.addView(small("If Claude still asks in a chat, choose \"Always allow\" there. After an update that changes "
                + "Thumbwire's tools, Claude asks again: set Always allow once more."));
    }

    void copyLink(String url) {
        ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText(ai + " connector", url));
        Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show();
    }

    /** Claude: its form with the name and link filled in. ChatGPT has no such link: the link is copied and its Plugins page opens. */
    TextView addButton(String url, int way) {
        if (b.assistant() == Assistant.CHATGPT) return button("Copy link and open ChatGPT", true, v -> {
            copyLink(url);
            openInBrowser(AddPage.CHATGPT);
        });
        // While the older connector still works, both are in Claude's list, so the new one gets its own name.
        String name = b.privateOffer() ? AddPage.NAME_PRIVATE : AddPage.NAME;
        return button("Add to Claude", true, v -> {
            String ask = way == ALLOW ? b.signInUrl() : null;
            if (way == ALLOW && ask == null) {
                Toast.makeText(this, "Not connected yet. Try again in a moment.", Toast.LENGTH_LONG).show();
                return; // never quietly the link with the key
            }
            if (ask != null) b.signIn.open();
            openInBrowser(AddPage.claudeFilled(name, ask != null ? ask : url));
            guide(ask != null ? GuidePage.ADD_ALLOW : GuidePage.ADD);
        });
    }

    /**
     * Opens a page in the browser itself. A plain link to chatgpt.com opens the ChatGPT app when it's
     * installed, and the app can't add a custom server. Claude's filled-in form is a page of its website too.
     */
    void openInBrowser(String url) {
        Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        Intent browser = new Intent(view);
        browser.setSelector(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER));
        openFirst(browser, view);
    }

    /** The Claude or ChatGPT app if it's installed, otherwise its website. */
    void openAssistantApp() {
        Assistant a = b.assistant();
        Intent i = getPackageManager().getLaunchIntentForPackage(a.mainApp);
        open(i != null ? i : new Intent(Intent.ACTION_VIEW,
                Uri.parse(a == Assistant.CHATGPT ? "https://chatgpt.com/" : "https://claude.ai/new")));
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
            headline("Thumbwire is paused.", ai + " can't use your phone.");
            root.addView(button("Turn Thumbwire on", true, v -> BridgeService.start(this, BridgeService.ACTION_START)));
        } else if (!a11y) {
            root.addView(statusTag("SWITCHED OFF"));
            headline("Thumbwire is off.", "Turn it back on.");
            root.addView(body("Thumbwire's switch in your phone's settings is off, so " + ai + " can't see or tap your screen."));
            root.addView(button("Turn it on", true, v -> openAccessibility()));
            if (advancedProtection) root.addView(advancedProtectionCard());
            else if (android.os.Build.VERSION.SDK_INT >= 33)
                root.addView(restrictedAccessibilityHelp());
        } else if (!up) {
            root.addView(statusTag("OFFLINE"));
            headline("Waiting for the internet.", "It connects by itself.");
            String err = b.linkError();
            if (err != null) root.addView(small(err));
        } else if (!b.lite) {
            root.addView(statusTag("ON"));
            headline("Thumbwire is on.", "Just ask " + ai + ".");
            TextView ex = text("Say things like \"Read my latest messages\", \"Open Maps\" or \"Turn up the volume\".", 18, Brut.DIM, false);
            ex.setPadding(0, dp(14), 0, 0);
            root.addView(ex);
            root.addView(button("Open " + ai, true, v -> openAssistantApp()));
        } else {
            root.addView(statusTag("ON"));
            headline("Just say it.", "You lead. " + ai + " helps.");
            root.addView(checkList(ai + " helps you:", LITE_ITEMS));
            root.addView(button("Open " + ai, true, v -> openAssistantApp()));
            // Plain text only: no link (Google Play).
            root.addView(small("Tapping and typing need the full version of Thumbwire (see thumbwire.com)."));
            if (!Grants.notifications(this)) root.addView(small(ai + " can't read your notifications. You can turn that on "
                    + "in Settings and help."));
            if (!Notify.overlay(this)) {
                root.addView(small("Android asks you to tap a notice each time " + ai + " opens an app. To skip that, tap the "
                        + "button, choose Thumbwire Lite in the list and turn on \"Allow display over other apps\"."));
                root.addView(button("Let " + ai + " open apps", false, v -> openOverlay()));
            }
        }
        if (running && up && b.privateOffer()) root.addView(privateOfferCard(b.connectorUrl()));
        if (running && up && b.leftBehind() != null) root.addView(leftBehindCard(b.leftBehind(), b.connectorUrl()));
        if (running) root.addView(button("Pause Thumbwire", false, v -> BridgeService.start(this, BridgeService.ACTION_STOP)));

        root.addView(link("Settings and help", v -> openMore()));
        footer();
    }

    /** What Thumbwire Lite does, in the words its home screen uses. */
    static final String[] LITE_ITEMS = {"Read and answer notifications that have a Reply button", "Play, pause and skip music",
            "Look up your contacts", "Open your apps", "Check battery, Wi-Fi and volume"};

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

    // ------------------------------------------------------------------ new link, phone key

    /** Thumbwire 2's new phone key changed the link: say why, and copy it in one tap. */
    LinearLayout linkChangedCard(String url) {
        LinearLayout c = card("⚠", WARN, "Your link changed",
                "Thumbwire 2 gives this phone a new, safer key, which the relay checks every time the phone connects. "
                        + "So a copied link alone can't reach your phone any more. Because of the new key, your link "
                        + "changed. Give " + ai + " the new one, once: remove the old Thumbwire there "
                        + "and add it again with this link.");
        c.addView(button("Copy my link", true, v -> copyLink(url)));
        return c;
    }

    /** One assistant moved to the private link, which stopped the older link the other one had. */
    LinearLayout leftBehindCard(Assistant left, String url) {
        LinearLayout c = card("→", ACCENT, left.title + " needs your new link",
                "Your link is private now, and the old one stopped working. To keep using " + left.title
                        + " too, remove the old Thumbwire there and add it again with this link.");
        c.addView(button("Copy my new link", true, v -> copyLink(url)));
        c.addView(button("I don't use " + left.title, false, v -> b.leftBehindDone()));
        return c;
    }

    /** The private link is ready and Claude still has the older one. Not urgent: the older one keeps working until then. */
    LinearLayout privateOfferCard(String url) {
        boolean gpt = b.assistant() == Assistant.CHATGPT;
        LinearLayout c = card("→", ACCENT, "Make your link private",
                "The new link is end-to-end encrypted, so no one but you and " + ai + " can see what's going on. "
                        + "Your old link works until " + ai + " uses the new one.");
        c.addView(privacyPolicyLink());
        if (gpt) {
            c.addView(cardStep(1, "Tap \"Copy link and open ChatGPT\"."));
            c.addView(cardStep(2, "Tap the plus, then \"Add custom MCP server\". Name it Thumbwire Private, paste the link and choose \"No authentication\"."));
            c.addView(cardStep(3, "Then remove the old Thumbwire. In a chat, type @ and pick Thumbwire Private."));
            c.addView(addButton(url, ALLOW));
            return c;
        }
        c.addView(cardStep(1, "Tap \"Add to Claude\", then \"Continue\". If it asks about \"Authentication\", choose \"Sign in now\". Tap \"Add\", and \"Connect\" if you see it."));
        c.addView(cardStep(2, "Tap \"Open Thumbwire\", then \"Allow\"."));
        c.addView(cardStep(3, "Tap Thumbwire Private in the list and choose \"Always allow\" for its tools."));
        c.addView(cardStep(4, "Then remove the old Thumbwire from the list."));
        c.addView(addButton(url, ALLOW));
        c.addView(button("Copy my new link", false, v -> copyLink(url)));
        return c;
    }

    /** Beside every line that says the link is encrypted: the privacy policy says exactly what that covers. */
    View privacyPolicyLink() {
        TextView t = text("More info in the privacy policy.", 14, Brut.WHITE, true);
        t.setPaintFlags(t.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        t.setPadding(0, dp(10), 0, dp(6));
        t.setOnClickListener(v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://thumbwire.com/privacy"))));
        return t;
    }

    /** Settings: whether the relay verified this phone's key, or null when there is nothing to say. */
    String trustLine() {
        switch (b.trust()) {
            case "verified":
                return "✓ Verified: the official Thumbwire app, with its key in this phone's secure hardware.";
            case "modified":
                // The relay only knows the full app's package and key yet, so it calls Lite "modified": say nothing.
                return b.lite ? null : "This copy of Thumbwire isn't the official app, so some features may be off.";
            case "unverified":
                return "This phone couldn't be verified (no key attestation, or an unlocked bootloader). Everything still works.";
            default:
                return null;
        }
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
        TextView made = text("Thumbwire, by " + Credits.AUTHOR + ". Not made by Anthropic, OpenAI or Google.", 13, Brut.DIM, false);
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
        String url = b.connectorUrl();
        LinearLayout lc = card("→", ACCENT, "Your link for " + ai, url == null ? "The link appears here once Thumbwire is connected."
                : (b.assistant() == Assistant.CHATGPT
                ? "Add it on ChatGPT's website: Plugins › plus › Add custom MCP server, name Thumbwire, paste the link, \"No "
                + "authentication\". In a chat, type @ and pick Thumbwire. "
                : b.signInUrl() != null ? "\"Add to Claude\" opens Claude's form filled in: Continue, \"Sign in now\" if asked, Add, then Allow here. "
                + "Then open Thumbwire in your connectors and choose \"Always allow\" for its tools. "
                : "\"Add to Claude\" opens Claude's form filled in: Continue, \"No sign in\" if asked, Add. Then "
                + "open Thumbwire in your connectors and choose \"Always allow\" for its tools. ")
                + "The same link works for both. Keep it private: anyone with it can use this phone.");
        if (url != null) {
            TextView u = text(url, 13, INK, false);
            u.setTextIsSelectable(true);
            u.setPadding(0, dp(8), 0, 0);
            lc.addView(u);
            lc.addView(assistantPicker());
            lc.addView(addButton(url, b.signInUrl() != null ? ALLOW : FILLED));
            lc.addView(button("Copy link", false, v -> copyLink(url)));
        }
        lc.addView(button("New link (the old one stops working)", false, v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Make a new link?").setMessage("The old link stops working, and you'll need to add the new one in " + ai + ".")
                .setPositiveButton("New link", (d, w) -> {
                    showMore = false;
                    // Stopping the old link closes network connections, which Android doesn't allow on
                    // the main thread; render again once the new link is up.
                    Thread t = new Thread(() -> {
                        b.rotateToken();
                        runOnUiThread(this::render);
                    }, "new-link");
                    t.start();
                    render();
                }).setNegativeButton("Cancel", null).show()));
        if (b.privateUsed()) {
            TextView t = text("✓ End-to-end encrypted, so no one but you and " + ai + " can see what's going on.", 14, MUTED, false);
            t.setPadding(0, dp(10), 0, 0);
            lc.addView(t);
            lc.addView(privacyPolicyLink());
        }
        String trust = trustLine();
        if (trust != null) {
            TextView t = text(trust, 14, MUTED, false);
            t.setPadding(0, dp(10), 0, 0);
            lc.addView(t);
        }
        root.addView(lc);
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
        if (!b.lite) {
            CheckBox finish = new CheckBox(this);
            finish.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            finish.setText("Finish what I ask: Thumbwire doesn't make " + ai + " ask again before it sends, books, orders or enters a code");
            finish.setTextColor(INK);
            finish.setChecked(b.tools.policy.option(Tools.FINISH, false));
            finish.setOnCheckedChangeListener((v, on) -> {
                if (on && !ownHand()) v.setChecked(false);
                else b.tools.policy.setOption(Tools.FINISH, on);
            });
            o.addView(finish);
        }
        CheckBox awake = new CheckBox(this);
        awake.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        awake.setText("Answer instantly while the screen is off (uses a little more battery)");
        awake.setTextColor(INK);
        awake.setChecked(b.prefs.getBoolean("keep_awake", true));
        awake.setOnCheckedChangeListener((v, on) -> b.prefs.edit().putBoolean("keep_awake", on).apply());
        o.addView(awake);
        root.addView(o);

        LinearLayout a = card("≡", MUTED, "What " + ai + " did recently", null);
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
        return b.assistant() + b.trust() + b.linkChanged() + b.privateOffer() + b.privateUsed() + b.leftBehind() + "|" + showMore + "|" + b.setupDone() + "|" + b.claudeConnected() + b.allowAllPending() + "|" + b.prefs.getBoolean("welcomed", false)
                + "|" + b.prefs.getInt("a11y_tries", 0) + b.prefs.getInt("notif_tries", 0) + b.prefs.getBoolean("skip_notif", false)
                + b.prefs.getBoolean("skip_battery", false) + proof() + b.prefs.getString("proof_did", "") + "|" + b.isRunning() + "|" + notificationsAllowed()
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

    /** Opens the first screen of these that exists on this phone, and says which: its place in the list, or -1. */
    int openFirst(Intent... options) {
        for (int i = 0; i < options.length; i++) {
            try {
                startActivity(options[i]); // in Thumbwire's own task: Back, or closing a prompt, comes back here
                return i;
            } catch (Exception ignored) {
            }
        }
        Toast.makeText(this, "Couldn't open that screen; find it in Settings.", Toast.LENGTH_LONG).show();
        return -1;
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
                + "accessibility, so " + ai + " can't see or touch the screen while it's on. Turn it off in Settings › Security & "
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
        new android.app.AlertDialog.Builder(this).setTitle("Let " + ai + " look up your contacts?")
                .setMessage("When you ask, Thumbwire Lite looks up a contact's name, number or email and sends it to " + ai + " through "
                        + "Thumbwire's relay. Nothing is sent unless you ask.")
                .setPositiveButton("Agree", (d, w) -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 2))
                .setNegativeButton("Not now", null).show();
    }

    /** Optional grants for the tools. */
    LinearLayout permissionsCard() {
        LinearLayout c = card("+", MUTED, "Optional permissions", "Each one lets " + ai + " do a little more. Allow only what you want.");
        boolean data = true;
        for (String perm : DATA_PERMS) data &= Grants.granted(this, perm);
        Object[][] rows = b.lite ? new Object[][]{
                // Lite: only what its manifest has, each with what is shared and when (Google Play).
                {Grants.notifications(this), "Notification access: " + ai + " reads and answers notifications when you ask",
                        (Runnable) this::openNotifications},
                {Grants.granted(this, Manifest.permission.READ_CONTACTS), "Contacts: " + ai + " looks up a name or number when you ask",
                        (Runnable) this::askContacts},
                {Grants.battery(this), "Run in the background without Android putting Thumbwire Lite to sleep",
                        (Runnable) this::keepRunning},
                {Notify.overlay(this), "Display over other apps: " + ai + " opens apps for you without a \"Tap to open\" notice",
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
                // Only matters while the accessibility switch is off: with it on, Thumbwire opens apps itself.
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

    private final OwnHand hand = new OwnHand();

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        hand.touched(e.getActionMasked(), e.getToolType(0), OwnHand.clock());
        return super.dispatchTouchEvent(e);
    }

    /** A question's touches don't pass through the activity. */
    private void watch(android.app.AlertDialog d) {
        d.getListView().setOnTouchListener((v, e) -> {
            hand.touched(e.getActionMasked(), e.getToolType(0), OwnHand.clock());
            return false;
        });
    }

    /** The person's own finger is pressing this; otherwise says why nothing changed. */
    private boolean ownHand() {
        boolean helped = OwnHand.helped(this);
        if (hand.now(OwnHand.clock(), helped)) return true;
        Toast.makeText(this, helped ? "Only you can change this. If that was you, wait a few seconds and press it again."
                : "Only you can change this, with your own finger.", Toast.LENGTH_LONG).show();
        return false;
    }

    /** The Privacy card: what the phone masks, per-app levels, and what Claude saw last. */
    LinearLayout privacyCard() {
        Tools t = b.tools;
        LinearLayout c = card("◐", MUTED, "Privacy", "The phone hides these before " + ai + " sees them, as placeholders such as [code·a1]. "
                + (b.lite ? ai + " never sees what's hidden. "
                : ai + " can still type a hidden code into a field (it never sees it), and must ask you here before seeing one. ")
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
                if (!on && t.policy.option(o[0], o[2].equals("1")) && !ownHand()) {
                    v.setChecked(true);
                    return;
                }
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
        c.addView(text("Banking, payment, password, authenticator and health apps show " + ai + " labels only: buttons and field names, "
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
                        "Blocked: " + ai + " sees nothing of it"};
                watch(new android.app.AlertDialog.Builder(this).setTitle(name + ": what " + ai + " may see")
                        .setSingleChoiceItems(names, cur.ordinal(), (d, which) -> {
                            if (!OwnHand.showsMore(t.policy.level(pkg), levels[which]) || ownHand()) t.policy.set(pkg, levels[which]);
                            d.dismiss();
                            render();
                        })
                        .setNegativeButton("Cancel", null).show());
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
            watch(new android.app.AlertDialog.Builder(this).setTitle("Show " + ai + " labels only for…").setItems(labels, (d, which) -> {
                String pkg = list.get(which)[0];
                if (!OwnHand.showsMore(t.policy.level(pkg), AppPolicy.Level.LABELS) || ownHand()) t.policy.set(pkg, AppPolicy.Level.LABELS);
                render();
            }).setNegativeButton("Cancel", null).show());
        }));
        c.addView(button("Preview what " + ai + " saw last", false, v -> {
            UiTree.Screen last = b.dev.last;
            String txt = last == null ? ai + " hasn't read a screen since Thumbwire started."
                    : t.redactor.mask(t.fmt(last, 120, null), "preview", null);
            TextView tv = text(txt, 12, INK, false);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(18), dp(12), dp(18), dp(12));
            ScrollView sv = new ScrollView(this);
            sv.addView(tv);
            new android.app.AlertDialog.Builder(this).setTitle("What " + ai + " saw last").setView(sv).setPositiveButton("Close", null).show();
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
