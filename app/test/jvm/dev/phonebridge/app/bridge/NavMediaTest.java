package dev.phonebridge.app.bridge;

import org.json.JSONObject;

/** Floating videos, players, and getting around: what Thumbwire does, and that it never says something worked when it didn't. */
public final class NavMediaTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static final class Player implements Media.Player {
        final String pkg;
        volatile String state, title;
        /** Does what it is told; false: listens to nothing sent straight to it. */
        boolean listens = true;
        int sent;

        Player(String pkg, String state, String title) { this.pkg = pkg; this.state = state; this.title = title; }

        @Override public String pkg() { return pkg; }
        @Override public String state() { return state; }
        @Override public String title() { return title; }
        @Override public void send(String a) { sent++; if (listens) does(a); }

        void does(String a) {
            if (a.equals("play")) state = "playing";
            else if (a.equals("pause")) state = "paused";
            else if (a.equals("stop")) state = "stopped";
            else title = a + " title";
        }
    }

    static FakePhone.Window win(String title, String pkg, int layer, boolean front) {
        FakePhone.Window w = new FakePhone.Window(title, pkg, layer, 0, 0, FakePhone.W, FakePhone.H)
                .with(new FakePhone.Button(title + " page", "android.widget.TextView", 100, 300, 900, 400));
        w.focused = front;
        return w;
    }

    static FakePhone phone() throws Exception {
        FakePhone p = new FakePhone();
        p.add(win("Test", "org.test", 1, true));
        return p;
    }

    static FakePhone.Window pip(FakePhone p, String title, String pkg) {
        FakePhone.Window w = new FakePhone.Window(title, pkg, 9, 600, 1500, 1050, 1760);
        w.pip = true;
        return p.add(w);
    }

    static String call(FakePhone p, String tool, String args) throws Exception { return FakePhone.text(p.tools.call(tool, new JSONObject(args))); }

    static void front(FakePhone p, FakePhone.Window w) {
        synchronized (p) {
            for (FakePhone.Window x : p.windows) x.focused = false;
            p.windows.removeIf(x -> !x.pip);
            w.focused = true;
            p.windows.add(w);
        }
    }

    static void floating() throws Exception {
        FakePhone p = phone();
        FakePhone.Window v = pip(p, "Stream", "org.video");
        Player play = new Player("org.video", "playing", "Live");
        p.players.add(play);
        String t = call(p, "screen", "{}");
        check("the screen read names the floating window and how to close it", t.contains("Floating window on the screen: Video") && t.contains("key=close_floating"));
        t = call(p, "press_key", "{\"key\":\"close_floating\"}");
        check("a floating video is closed", !p.windows.contains(v) && t.startsWith("Closed the floating window Stream."));
        check("and paused when it played on", play.state.equals("paused") && t.contains("paused it too"));
        check("with one drag", p.touches.size() == 1);
        check("no key was sent to Android for it", p.keys.isEmpty());
        t = call(p, "press_key", "{\"key\":\"close floating\"}");
        check("none left: says so, touches nothing", t.startsWith("There is no floating window") && p.touches.size() == 1);

        p = phone();
        v = pip(p, "Stream", "org.video");
        v.movable = false;
        t = call(p, "press_key", "{\"key\":\"close_pip\"}");
        check("one that won't go: NOT CLOSED, after two tries: " + p.touches, t.startsWith("NOT CLOSED") && p.touches.size() == 2 && p.windows.contains(v));

        for (String app : CallCard.CALL_APPS) {
            p = phone();
            v = pip(p, "Voice", app);
            t = call(p, "press_key", "{\"key\":\"close_floating\"}");
            check("the voice call of " + app + " is never closed", p.windows.contains(v) && p.touches.isEmpty() && t.contains("Thumbwire left it"));
            check("nor offered for closing", !call(p, "screen", "{}").contains("close_floating"));
        }

        p = phone();
        v = pip(p, "Stream", "org.video");
        t = call(p, "swipe", "{\"x1\":800,\"y1\":1600,\"x2\":200,\"y2\":700}");
        check("a swipe that moves the floating window says where it is now", t.contains("The floating window is now at [27,600]") && !t.contains("NOTHING CHANGED"));
        v.movable = false;
        t = call(p, "swipe", "{\"x1\":100,\"y1\":700,\"x2\":900,\"y2\":1700}");
        check("one that didn't move it says so", t.startsWith("NOTHING CHANGED: the floating window"));
    }

    static void media() throws Exception {
        FakePhone p = phone();
        Player video = new Player("org.video", "playing", "Clip"), music = new Player("org.music", "paused", "Song");
        p.players.add(music);
        p.players.add(video);
        String t = call(p, "media", "{\"action\":\"pause\"}");
        check("pause goes to the app that plays, and is checked", video.state.equals("paused") && music.sent == 0 && t.startsWith("Paused: Video (\"Clip\")"));
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("paused already: says so, sends nothing", video.sent == 1 && t.contains("already paused"));

        video.state = "playing"; video.listens = false; video.sent = 0;
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("a video that plays on: NOTHING CHANGED, not \"Sent pause\"", t.startsWith("NOTHING CHANGED: Video is still playing") && p.mediaKeys.size() == 1);
        p.onMediaKey = c -> video.does("pause");
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("an app that listens only to the media key is paused by it", t.startsWith("Paused: Video"));

        p = phone();
        p.players.add(music); music.state = "playing";
        video.state = "playing"; video.listens = false;
        p.players.add(video);
        pip(p, "Stream", "org.video");
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("two playing: the floating one is meant; the key isn't risked on the other", music.state.equals("playing") && p.mediaKeys.isEmpty() && t.contains("still playing") && t.contains("close_floating"));
        t = call(p, "media", "{\"action\":\"pause\",\"app\":\"Music\"}");
        check("app= picks the other", music.state.equals("paused") && t.startsWith("Paused: Music") && t.contains("Still playing: Video"));
        t = call(p, "media", "{\"action\":\"next\",\"app\":\"Music\"}");
        check("next is checked by the title", t.startsWith("Done: Music went to the next one"));
        int before = video.sent;
        t = call(p, "media", "{\"action\":\"next\",\"app\":\"Video\"}");
        check("next that shows nothing isn't sent twice", video.sent == before + 1 && t.contains("Check before sending it again"));
        t = call(p, "media", "{\"action\":\"pause\",\"app\":\"Nosuch\"}");
        check("an app that isn't there: refused", t.contains("No installed app matches"));
        p.seesPlayers = false;
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("without access: the key is sent, and it says not checked", p.mediaKeys.size() == 1 && t.contains("Not checked"));
        voiceChat();
    }

    /** Pausing something never hangs up the voice chat Claude is talking through. */
    static void voiceChat() throws Exception {
        FakePhone p = phone();
        p.tools.voiceNow = () -> true;
        Player claude = new Player("com.anthropic.claude", "playing", "Voice"), video = new Player("org.video", "playing", "Clip");
        p.players.add(claude);
        String t = call(p, "media", "{\"action\":\"pause\"}");
        check("only the voice chat has the sound: nothing is sent", claude.sent == 0 && p.mediaKeys.isEmpty() && t.startsWith("NOT DONE") && t.contains("voice chat"));
        p.players.add(video);
        video.listens = true;
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("a video beside it: the video is paused, the voice chat isn't", video.state.equals("paused") && claude.sent == 0 && t.startsWith("Paused: Video"));
        video.state = "playing"; video.listens = false;
        t = call(p, "media", "{\"action\":\"stop\"}");
        check("a video that doesn't listen: no key that could end the voice chat", p.mediaKeys.isEmpty() && t.startsWith("NOTHING CHANGED"));
        p.seesPlayers = false;
        t = call(p, "media", "{\"action\":\"pause\"}");
        check("without access: not sent either", p.mediaKeys.isEmpty() && t.startsWith("NOT DONE"));
        p.tools.voiceNow = () -> false;
        call(p, "media", "{\"action\":\"pause\"}");
        check("no voice chat: sent as before", p.mediaKeys.size() == 1);
    }

    static void keys() throws Exception {
        FakePhone p = phone();
        FakePhone q = p;
        p.onKey = k -> { if (k.equals("home")) front(q, win("Home", "org.launcher", 1, true)); };
        String t = call(p, "press_key", "{\"key\":\"home\"}");
        check("home: checked", t.startsWith("Pressed home: the home screen is open.") && p.keys.size() == 1);

        p = phone();
        FakePhone r = p;
        p.onKey = k -> { if (r.keys.size() == 2) front(r, win("Home", "org.launcher", 1, true)); };
        t = call(p, "press_key", "{\"key\":\"home\"}");
        check("home that did nothing at first: pressed once more", t.contains("twice") && t.contains("is open") && p.keys.size() == 2);

        p = phone();
        t = call(p, "press_key", "{\"key\":\"home\"}");
        check("home that never opens: says so", t.startsWith("NOTHING CHANGED") && t.contains("Test is still in front") && p.keys.size() == 2);

        p = phone();
        FakePhone s = p;
        p.onKey = k -> { if (k.equals("recents")) front(s, win("Recent", "org.launcher", 1, true)); };
        t = call(p, "press_key", "{\"key\":\"recents\"}");
        check("recent apps: checked, pressed once", t.startsWith("Pressed recents: recent apps are open.") && p.keys.size() == 1);
        call(p, "press_key", "{\"key\":\"recents\"}");

        // ChatGPT asks for approval of the next step, so its app is in front of recent apps.
        p = phone();
        FakePhone u = p;
        p.onKey = k -> front(u, win(k.equals("home") ? "Home" : "Recent", "org.launcher", 1, true));
        Assistant.choose(Assistant.CHATGPT);
        try {
            call(p, "press_key", "{\"key\":\"recents\"}");
            front(p, win("ChatGPT", "com.openai.chatgpt", 1, true));
            t = call(p, "tap", "{\"x\":500,\"y\":350}");
            check("a position in recent apps after an approval: opened again, nothing touched", t.contains("NOT DONE: recent apps had to be opened again") && p.touches.isEmpty() && p.keys.size() == 2);
            call(p, "press_key", "{\"key\":\"home\"}");
            front(p, win("ChatGPT", "com.openai.chatgpt", 1, true));
            t = call(p, "tap", "{\"text\":\"Home page\"}");
            check("a tap on the home screen after an approval lands there: " + p.touches, t.contains("Brought the home screen back") && p.touches.size() == 1);
        } finally {
            Assistant.choose(Assistant.CLAUDE);
        }

        p = phone();
        t = call(p, "press_key", "{\"key\":\"back\"}");
        check("back that changes nothing says so first", t.startsWith("NOTHING CHANGED") && p.keys.size() == 1);
        t = call(p, "press_key", "{\"key\":\"enter\"}");
        check("enter too, and warns about sending twice", t.startsWith("NOTHING CHANGED") && t.contains("above all if it sends") && p.keys.size() == 2);
        t = call(p, "swipe", "{\"x1\":500,\"y1\":1500,\"x2\":500,\"y2\":500}");
        check("a swipe that changes nothing says so, with the map caveat", t.startsWith("NOTHING CHANGED that Thumbwire can read") && t.contains("map"));
    }

    /** Home right after a lock screen with no PIN: Android 15 calls the phone unlocked long before the lock screen is off the screen. */
    static void afterLock() throws Exception {
        long nav = Tools.navMs, unlock = Device.unlockMs;
        try {
            Tools.navMs = 500;
            // Unlocked at once, but the lock screen shows for another 1.5 s; keys pressed before that are lost.
            FakePhone p = phone();
            FakePhone.Window app = p.windows.get(0), shade = win("Lock", Device.SYSTEM_UI, 1, true);
            front(p, shade);
            p.locked = p.swipeLock = true;
            FakePhone.set(p.dev, "readyUntil", 0L);
            long t0 = System.currentTimeMillis();
            Thread away = new Thread(() -> {
                Device.sleep(300);
                p.locked = false;
                Device.sleep(1500);
                front(p, app);
            });
            away.start();
            p.onKey = k -> { if (p.windows.contains(app)) front(p, win("Home", "org.launcher", 1, true)); };
            String t = call(p, "press_key", "{\"key\":\"home\"}");
            away.join();
            check("home after a swipe lock screen waits for it to leave: " + t.split("\n")[0], t.startsWith("Pressed home: the home screen is open.") && p.keys.size() == 1 && System.currentTimeMillis() - t0 >= 1700);

            // The person swiped it away just now, so Thumbwire didn't wait: home comes up late, past both presses' own time.
            FakePhone q = phone();
            front(q, win("Lock", Device.SYSTEM_UI, 1, true));
            Thread late = new Thread(() -> {
                Device.sleep(1600);
                front(q, win("Home", "org.launcher", 1, true));
            });
            late.start();
            t = call(q, "press_key", "{\"key\":\"home\"}");
            late.join();
            check("home that comes up while the lock screen leaves: seen, not pressed again", t.startsWith("Pressed home: the home screen is open.") && q.keys.size() == 1);

            // A lock screen that stays: it still says so, in good time.
            Device.unlockMs = 800;
            FakePhone r = phone();
            front(r, win("Lock", Device.SYSTEM_UI, 1, true));
            t0 = System.currentTimeMillis();
            t = call(r, "press_key", "{\"key\":\"home\"}");
            check("one that never leaves: says so", t.startsWith("NOTHING CHANGED") && r.keys.size() == 2 && System.currentTimeMillis() - t0 < 6000);
            Device.unlockMs = unlock;

            // Recent apps, then the phone was locked and unlocked by hand: home is in front already.
            FakePhone s = phone();
            s.onKey = k -> front(s, win(k.equals("home") ? "Home" : "Recent", "org.launcher", 1, true));
            call(s, "press_key", "{\"key\":\"recents\"}");
            front(s, win("Home", "org.launcher", 1, true));
            s.onKey = k -> { };
            t = call(s, "press_key", "{\"key\":\"home\"}");
            check("home that was open already, after recent apps: no false alarm: " + t.split("\n")[0], !t.contains("NOTHING CHANGED") && t.contains("Not checked"));
            t = call(s, "press_key", "{\"key\":\"home\"}");
            check("and the next one is sure", t.startsWith("Pressed home: the home screen is open."));

            // The same with a lock screen that Thumbwire took away itself: it knows that recent apps is gone.
            FakePhone u = phone();
            u.onKey = k -> front(u, win(k.equals("home") ? "Home" : "Recent", "org.launcher", 1, true));
            call(u, "press_key", "{\"key\":\"recents\"}");
            front(u, win("Home", "org.launcher", 1, true));
            u.onKey = k -> { };
            u.locked = u.swipeLock = true;
            FakePhone.set(u.dev, "readyUntil", 0L);
            Thread open = new Thread(() -> {
                Device.sleep(300);
                u.locked = false;
            });
            open.start();
            t = call(u, "press_key", "{\"key\":\"home\"}");
            open.join();
            check("home after recent apps and a lock screen: open, pressed once", t.startsWith("Pressed home: the home screen is open.") && u.keys.size() == 2);
        } finally {
            Tools.navMs = nav;
            Device.unlockMs = unlock;
        }
    }

    static void steps() throws Exception {
        FakePhone p = phone();
        FakePhone.Button b = new FakePhone.Button("Next", "android.widget.Button", 100, 900, 500, 1000), dead = new FakePhone.Button("Dead", "android.widget.Button", 100, 1100, 500, 1200);
        FakePhone.Button f = new FakePhone.Button("", "android.widget.EditText", 100, 1300, 900, 1400);
        f.focused = true;
        b.tapped = () -> b.text = b.text + "+";
        p.windows.get(0).with(b, dead, f);
        String t = FakePhone.text(p.tools.call("tap", new JSONObject("{\"text\":\"Next\"}"), "claude", null));
        check("no recap in an ordinary answer", !t.contains("Already done"));
        p.tools.call("type_text", new JSONObject("{\"text\":\"my secret words\"}"), "claude", null);
        t = String.valueOf(p.tools.doneLately());
        check("phone_status lists the last steps", t.contains("Already done in the last 10 minutes") && t.contains("Tapped"));
        check("never what was typed", !t.contains("secret words") && t.contains("Typed text"));
        Assistant.choose(Assistant.CHATGPT);
        t = String.valueOf(p.tools.doneLately());
        Assistant.choose(Assistant.CLAUDE);
        check("the other assistant isn't told", !t.contains("Already done"));

        p.tools.linkState(false);
        Thread.sleep(50);
        p.tools.linkState(true);
        t = FakePhone.text(p.tools.call("screen", new JSONObject(), "claude", null));
        check("the first answer after a drop says it's back and what was done", t.contains("connection dropped for about 1 s and is back") && t.contains("Tapped") && t.contains("no need to ask the user"));
        t = FakePhone.text(p.tools.call("screen", new JSONObject(), "claude", null));
        check("only the first", !t.contains("connection dropped"));
        p.locked = true;
        t = String.valueOf(p.tools.doneLately());
        check("nothing of it while the phone is locked", !t.contains("Already done"));
        p.locked = false;

        for (int i = 1; i <= 3; i++) t = call(p, "tap", "{\"text\":\"Dead\"}");
        check("the third same tap without effect: take another way", t.contains("try 3 of the same tap") && t.contains("Don't send it again"));
        call(p, "tap", "{\"text\":\"Next\"}");
        t = call(p, "tap", "{\"text\":\"Dead\"}");
        check("starts over once something worked", !t.contains("of the same tap"));
    }

    public static void main(String[] args) throws Exception {
        Media.waitMs = 400; Media.lookMs = 50; Tools.navMs = 500;
        floating();
        media();
        keys();
        afterLock();
        steps();
        System.out.println("NavMediaTest: " + (fail == 0 ? "ALL PASS (" + pass + " checks)" : fail + " FAILED"));
        System.exit(fail == 0 ? 0 : 1);
    }
}
