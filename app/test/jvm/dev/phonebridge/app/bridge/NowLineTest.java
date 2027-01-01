package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.function.Function;

/**
 * The line at the top of the phone that says what Claude is doing: Claude's words or Thumbwire's
 * own, what never gets into it, and when it goes. Run from app/ (see run.sh).
 */
public class NowLineTest {
    static int failures;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    static void is(String name, String got, String want) {
        check(name + " -> " + got, want == null ? got == null : want.equals(got));
    }

    /** Stands in for the strip on the screen. */
    static class Fake implements NowLine.Strip {
        String text;
        long hideIn = -1;

        @Override
        public void show(String t) {
            hideIn = -1;
            button = null;
            tapped = null;
            if (t != null) text = t;
        }

        String button;
        Runnable tapped;

        @Override
        public void show(String t, String b, Runnable r) {
            show(t);
            button = b;
            tapped = r;
        }

        @Override
        public boolean showing() {
            return text != null;
        }

        @Override
        public void hideAfter(long ms) {
            hideIn = ms;
        }
    }

    static final Function<String, String> APPS = p -> p.equals("com.google.android.apps.maps") ? "Maps" : null;

    static JSONObject json(String s) throws Exception {
        return new JSONObject(s.replace('\'', '"'));
    }

    /** What the strip says while this call runs. */
    static String line(String tool, String args, String doing, boolean locked, String front) throws Exception {
        Fake f = new Fake();
        new NowLine(f, new Redactor(new MaskVault())::hasSecret).start(tool, json(args), doing, locked, front, APPS);
        return f.text;
    }

    static String said(String doing) throws Exception {
        return line("tap", "{}", doing, false, "Maps");
    }

    /** The phone between two calls, as the test says it is. */
    static class Phone implements NowLine.World {
        boolean locked, voice;
        String front = "org.maps";
        NowLine.Sound sound;

        @Override public boolean locked() { return locked; }
        @Override public String front() { return front; }
        @Override public boolean isHome(String p) { return p.equals("org.launcher"); }
        @Override public boolean isAssistant(String p) { return p.equals("org.claude"); }
        @Override public String assistant() { return "Claude"; }
        @Override public boolean voice() { return voice; }
        @Override public NowLine.Sound sound() { return sound; }

        String paused;
        boolean pauses = true;
        @Override public boolean pause(String pkg) {
            paused = pkg;
            if (pauses) sound = null;
            return pauses;
        }
    }

    /** One call that ended at 0, begun from this app. */
    static class Job {
        final Fake f = new Fake() {
            @Override public void working(boolean on) { wire = on; }
        };
        boolean wire;
        final NowLine n = new NowLine(f, new Redactor(new MaskVault())::hasSecret);
        final Phone p = new Phone();

        Job(String tool, String args, String from) throws Exception {
            String to = p.front;
            p.front = from;
            n.start(tool, json(args), "Opening the map", false, null, APPS);
            n.tick(p, -500);
            p.front = to;
            n.end(false, false, 0);
        }

        String at(long s) {
            n.tick(p, s * 1000);
            return !n.busy() ? "gone after " + f.hideIn : f.text + (wire ? " ~" : "");
        }
    }

    static NowLine.Sound sound(NowLine.Sound.Kind k, String app) { return new NowLine.Sound(k, app); }

    static void between() throws Exception {
        Job j = new Job("open_app", "{'app':'Maps'}", "org.claude");
        is("right after a step, its own words", j.at(1), "Opening the map ~");
        is("then it says it's thinking", j.at(4), "Thinking about the next step ~");
        is("still there after half a minute", j.at(30), "Thinking about the next step ~");
        is("Claude has gone quiet on a screen it opened: it says whose it is", j.at(60), "Opened by Claude");
        is("and doesn't go", j.at(3600), "Opened by Claude");
        j.n.start("tap", json("{}"), "Starting the directions", false, null, APPS);
        is("the next step takes over", j.f.text + (j.wire ? " ~" : ""), "Starting the directions ~");
        j.n.tick(j.p, 3_601_000);
        is("nothing else is said while a step runs", j.f.text, "Starting the directions");
        j.n.end(false, false, 0);
        is("and so on", j.at(5), "Thinking about the next step ~");
        j.p.front = "org.claude";
        is("back in Claude's app it goes", j.at(6), "gone after " + NowLine.BACK_IN_CLAUDE_MS);
        is("and stays gone", j.at(9), "gone after " + NowLine.BACK_IN_CLAUDE_MS);

        j = new Job("open_app", "{'app':'Maps'}", "org.claude");
        j.at(1);
        j.p.front = "org.browser";
        is("the app passes the screen on at once: still Claude's", j.at(3), "Thinking about the next step ~");
        j.p.front = null;
        is("something Thumbwire can't tell changes nothing", j.at(20), "Thinking about the next step ~");
        j.p.front = "org.mail";
        is("the person goes to another app: it goes", j.at(21), "gone after 0");

        j = new Job("tap", "{}", "org.maps");
        is("a tap where the person already was", j.at(20), "Thinking about the next step ~");
        is("isn't a screen Claude opened, so it goes in the end", j.at(60), "gone after 0");
        j = new Job("tap", "{}", "org.mail");
        j.at(1);
        is("a tap that led to another app is", j.at(60), "Opened by Claude");
        j = new Job("press_key", "{'key':'home'}", "org.maps");
        j.p.front = "org.launcher";
        j.at(1);
        is("the home screen isn't anyone's", j.at(60), "gone after 0");

        // Muted, and why
        NowLine.Sound.Kind video = NowLine.Sound.Kind.VIDEO, music = NowLine.Sound.Kind.MUSIC, call = NowLine.Sound.Kind.CALL, other = NowLine.Sound.Kind.OTHER;
        j = new Job("media", "{'action':'play'}", "org.maps");
        j.p.voice = true;
        j.at(0);
        j.p.voice = false; // Android or the app took the microphone away
        j.p.sound = sound(video, "YouTube");
        is("a video took the sound", j.at(1), "Muted so you can watch your video");
        is("it stays as long as that does", j.at(600), "Muted so you can watch your video");
        j.p.sound = sound(call, null);
        is("a call", j.at(601), "Muted for your call");
        j.p.sound = sound(music, "Spotify");
        is("music", j.at(602), "Muted so you can listen to Spotify");
        j.p.sound = sound(other, "Podcasts");
        is("anything else", j.at(603), "Muted so you can hear Podcasts");
        j.p.sound = sound(other, null);
        is("an app that mustn't be named", j.at(604), "Muted so you can listen");
        j.p.sound = sound(video, "YouTube");
        j.p.locked = true;
        is("not on a locked phone", j.at(605), "gone after " + NowLine.LINGER_MS);

        j = new Job("media", "{'action':'play'}", "org.maps");
        j.p.sound = sound(video, "YouTube");
        is("nobody was talking to Claude: nothing was muted", j.at(5), "Thinking about the next step ~");
        j = new Job("media", "{'action':'play'}", "org.maps");
        j.p.voice = true;
        j.p.sound = sound(video, "YouTube");
        j.at(1);
        j.p.sound = null;
        is("the video ends while the voice chat goes on: no longer muted", j.at(8), "Thinking about the next step ~");

        // The voice chat ended
        j = new Job("open_app", "{'app':'Maps'}", "org.claude");
        j.p.voice = true;
        j.at(1);
        j.p.voice = false;
        is("a moment without it isn't the end", j.at(4), "Thinking about the next step ~");
        is("gone for good", j.at(11), "The voice chat ended. Open Claude to go on");
        j.p.voice = true;
        is("it's back", j.at(12), "Thinking about the next step ~");
        j.f.text = null; // the screen went off
        is("the screen went off: nothing comes back", j.at(13), "gone after -1");
    }

    /** The Unmute button at the end of the line. */
    static void unmute() throws Exception {
        NowLine.Sound.Kind video = NowLine.Sound.Kind.VIDEO, call = NowLine.Sound.Kind.CALL;
        Job j = new Job("media", "{'action':'play'}", "org.maps");
        java.util.ArrayList<Runnable> aside = new java.util.ArrayList<>();
        j.n.aside = aside::add;
        j.p.voice = true;
        j.at(0);
        j.p.voice = false;
        check("no button before anything is muted", j.f.button == null);
        j.p.sound = new NowLine.Sound(video, "YouTube", "org.video");
        is("muted for a video", j.at(1), "Muted so you can watch your video");
        is("  with a button", j.f.button, "Unmute");
        Runnable tap = j.f.tapped;
        j.at(2);
        check("  that stays while the video plays", j.f.button != null);
        tap.run();
        is("tapped: it says so at once, before the player answers", j.f.text, "Pausing it so Claude can hear you");
        check("  and the button is gone", j.f.button == null);
        tap.run();
        check("  a second tap does nothing", aside.size() == 1);
        is("  nothing else is said meanwhile", j.at(3), "Pausing it so Claude can hear you ~");
        aside.remove(0).run();
        is("the video is what was paused", j.p.paused, "org.video");
        is("  and it says so", j.f.text, "Your video is paused");
        j.p.voice = true;
        is("then it goes, as on any screen Claude didn't open", tickLater(j), "gone");

        j = new Job("open_app", "{'app':'YouTube'}", "org.claude");
        j.n.aside = Runnable::run;
        j.p.voice = true;
        j.at(1);
        j.p.voice = false;
        j.p.pauses = false;
        j.p.sound = new NowLine.Sound(video, "YouTube", "org.video");
        j.at(2);
        j.f.tapped.run();
        is("a player that won't pause: it says what to do", j.f.text, "Couldn't pause it. Use its own pause button");
        is("  then the button is back", tickLater(j) + " " + j.f.button, "Muted so you can watch your video Unmute");

        j.p.sound = new NowLine.Sound(call, null, "org.dialer");
        is("a call", tickLater(j), "Muted for your call");
        check("  never has the button: the call keeps the microphone", j.f.button == null);
        j.p.sound = new NowLine.Sound(NowLine.Sound.Kind.OTHER, null, "org.bank");
        is("an app that mustn't be named isn't", tickLater(j), "Muted so you can listen");
        j.p.pauses = true;
        j.f.tapped.run();
        is("  not when it's paused either", j.f.text, "The sound is paused");

        j.p.sound = new NowLine.Sound(video, "YouTube", "org.video");
        tickLater(j);
        j.n.start("tap", json("{}"), "Opening your list", false, null, APPS);
        check("Claude's next step takes the button away", j.f.button == null && j.f.text.equals("Opening your list"));

        FakePhone p = new FakePhone();
        NowWatch w = new NowWatch(p.tools);
        String[] state = {"playing"}, sent = {null};
        p.players.add(new Media.Player() {
            @Override public String pkg() { return "org.video"; }
            @Override public String state() { return state[0]; }
            @Override public String title() { return "x"; }
            @Override public void send(String action) { sent[0] = action; state[0] = "paused"; }
        });
        is("the watcher knows which player that is", w.sound().pkg, "org.video");
        check("  and pauses exactly that one, with no key that could end the voice chat", w.pause(w.sound().pkg) && "pause".equals(sent[0]) && p.mediaKeys.isEmpty() && w.sound() == null);
        check("nothing plays: nothing to pause", !w.pause("org.video"));
    }

    /** Well after anything that is only said for a moment. */
    static String tickLater(Job j) {
        long at = System.currentTimeMillis() + 60_000;
        j.n.tick(j.p, at);
        j.n.tick(j.p, at + 60_000);
        return j.n.busy() ? j.f.text : "gone";
    }

    static Media.Player playing(String pkg, String state) {
        return new Media.Player() {
            @Override public String pkg() { return pkg; }
            @Override public String state() { return state; }
            @Override public String title() { return "A title nobody should see here"; }
            @Override public void send(String action) {}
        };
    }

    /** What the real watcher makes of a pretend phone. */
    static void watching() throws Exception {
        FakePhone p = new FakePhone();
        NowWatch w = new NowWatch(p.tools);
        check("nothing plays: nothing has the sound", w.sound() == null);
        p.players.add(playing("org.video", "paused"));
        check("a paused video hasn't", w.sound() == null);
        p.players.add(playing("com.anthropic.claude", "playing"));
        check("nor has Claude itself", w.sound() == null);
        p.players.add(playing("org.music", "playing"));
        is("a playing app is named", NowLine.muted(w.sound()), "Muted so you can hear Music");
        p.seesPlayers = false;
        check("without notification access it can't tell, and says nothing", w.sound() == null);
        check("no sign of a voice chat", !w.voice());
        p.windows.add(new FakePhone.Window("Maps", "org.test", 1, 0, 0, FakePhone.W, FakePhone.H));
        p.windows.get(0).focused = true;
        is("the app in front", w.front(), "org.test");
        p.locked = true;
        check("locked", w.locked());
        check("home and Claude are known", w.isHome("org.launcher") && !w.isHome("org.test") && w.isAssistant("com.anthropic.claude"));
        NowWatch.ownMic = () -> 1;
        check("Thumbwire's own listening is no voice chat", !w.voice());
    }

    public static void main(String[] argv) throws Exception {
        JSONObject d = new JSONObject(new String(Files.readAllBytes(Paths.get("assets/tools.json")), "UTF-8"));

        // The argument: offered on every tool, taken out before the tool sees it
        JSONArray specs = d.getJSONArray("tools");
        boolean clash = false, all = true;
        for (int i = 0; i < specs.length(); i++) clash |= specs.getJSONObject(i).getJSONObject("inputSchema").getJSONObject("properties").has(NowLine.ARG);
        check("no tool has an argument of its own by that name", !clash);
        JSONArray full = NowLine.offer(Tiers.listing(specs, true), d.optJSONObject(NowLine.ARG));
        for (int i = 0; i < full.length(); i++) {
            JSONObject s = full.getJSONObject(i).getJSONObject("inputSchema");
            all &= s.getJSONObject("properties").has(NowLine.ARG) && !s.optString("required").contains(NowLine.ARG);
        }
        check("every tool takes it, none asks for it (" + full.length() + ")", all && full.length() == specs.length());
        check("offering it leaves the tool list itself alone", !specs.toString().contains("What you're doing in this step"));
        check("Lite isn't offered it", !Tiers.listing(specs, false).toString().contains("\"" + NowLine.ARG + "\""));
        JSONObject args = json("{'text':'OK','doing':'Confirming'}");
        is("taken from the arguments", NowLine.take(args), "Confirming");
        check("and gone from them", !args.has(NowLine.ARG) && args.getString("text").equals("OK"));
        is("a call without it", NowLine.take(json("{'text':'OK'}")), null);
        args = json("{'doing':{'a':1}}");
        is("not words", NowLine.take(args), null);
        check("not words, and still taken out", args.length() == 0);

        // Claude's words
        is("as sent", said("Opening Sam's chat to get the address"), "Opening Sam's chat to get the address");
        is("one line, tidy", said("  Opening\n\tMaps…\u202e\u0007 "), "Opening Maps");
        is("other scripts stay", said("فتح المحادثة"), "فتح المحادثة");
        String wide = said("Reading the long message about the delivery and the two addresses in it so that directions can start from the right one");
        check("a long one is cut at a word -> " + wide, wide.length() <= NowLine.MAX && wide.endsWith("…") && !wide.contains(" …"));
        check("a long one without spaces is cut too", said(new String(new char[300]).replace('\0', 'x')).length() <= NowLine.MAX);
        is("nothing in it", said(" \n "), "Tapping in Maps");

        // What never shows
        for (String s : new String[]{"Entering the code 482913", "Your verification code is 4829", "Paying with 4111 1111 1111 1111", "Calling +1 (519) 555-0142", "Typing 48 29 13"}) {
            String got = said(s);
            check("hidden: " + s + " -> " + got, !got.matches(".*\\d.*"));
        }
        is("a placeholder", said("Entering [code·a1] from the text"), "Entering ••• from the text");
        MaskVault seen = new MaskVault();
        seen.idFor("code", "4829", "a text", null);
        Fake v = new Fake();
        new NowLine(v, new Redactor(seen)::hasSecret).start("tap", json("{}"), "Entering 4829", false, "Mail", APPS);
        is("a short code Thumbwire has hidden", v.text, "Tapping in Mail");
        is("a house number stays", said("Getting directions to 1420 Elm Street"), "Getting directions to 1420 Elm Street");
        is("a typed password", line("type_text", "{'text':'hunter2!x'}", "Typing hunter2!x", false, "Mail"), "Typing in Mail");
        is("ordinary typed words may be named", line("type_text", "{'text':'pizza'}", "Searching for pizza", false, "Maps"), "Searching for pizza");
        is("a PIN", line("unlock", "{'pin':'4829'}", "Unlocking with 4829", false, null), "Unlocking the phone");
        for (int i = 0; i < specs.length(); i++) {
            String t = specs.getJSONObject(i).getString("name");
            String got = line(t, "{'text':'SECRET','query':'SECRET','pin':'SECRET','value':'SECRET','path':'SECRET','placeholder':'SECRET','reason':'SECRET','url':'SECRET','label':'SECRET','content':'SECRET','data':'SECRET','name':'SECRET'}", null, false, "Maps");
            check("own words for " + t + " -> " + got, got != null && !got.isEmpty() && !got.contains("SECRET") && !got.equals("Using the phone"));
        }

        // Thumbwire's own words
        is("app by name", line("open_app", "{'app':'maps'}", null, false, null), "Opening Maps");
        is("app by package", line("open_app", "{'app':'com.google.android.apps.maps'}", null, false, null), "Opening Maps");
        is("unknown package", line("open_app", "{'app':'com.x.y'}", null, false, null), "Opening an app");
        is("no app in front", line("tap", "{}", null, false, null), "Tapping");
        is("home", line("press_key", "{'key':'home'}", null, false, "Maps"), "Going to the home screen");

        // A locked phone: no names, no words of Claude's
        is("locked, Claude's words", line("notifications", "{}", "Reading Sam's message", true, "Messages"), "Checking notifications");
        is("locked, app in front", line("tap", "{}", null, true, "Messages"), "Tapping");
        is("locked, app to open", line("open_app", "{'app':'Maps'}", null, true, null), "Opening an app");

        // Staying and going
        Fake f = new Fake();
        NowLine n = new NowLine(f, new Redactor(new MaskVault())::hasSecret);
        n.start("open_app", json("{'app':'Messages'}"), "Opening Sam's chat", false, null, APPS);
        check("stays while the call runs", f.hideIn == -1);
        n.end(false);
        check("then stays: nothing takes it away between steps", f.hideIn == -1 && n.busy());
        n.start("screen", json("{}"), null, false, "Messages", APPS);
        check("a look at the screen keeps Claude's line and keeps it up", "Opening Sam's chat".equals(f.text) && f.hideIn == -1);
        n.start("screen", json("{}"), null, true, "Messages", APPS);
        is("locked since: Claude's line goes", f.text, "Looking at the screen");
        n.end(false);
        n.end(false, true, 0);
        check("on a locked phone it goes by itself", f.hideIn == NowLine.LINGER_MS && !n.busy());
        n.start("scroll", json("{}"), "Finding the address", false, null, APPS);
        n.end(false);
        f.text = null; // the screen went off
        n.start("screen", json("{}"), null, false, null, APPS);
        is("an old line isn't brought back", f.text, "Looking at the screen");
        n.end(true);
        check("back in Claude: goes soon", f.hideIn == NowLine.BACK_IN_CLAUDE_MS && !n.busy());
        between();
        unmute();
        watching();

        check("which apps are Claude's", Assistant.CLAUDE.isApp("Claude") && Assistant.CLAUDE.isApp("Claude Duet") && Assistant.CLAUDE.isApp("com.anthropic.aibo")
                && !Assistant.CLAUDE.isApp("Maps") && !Assistant.CLAUDE.isApp("ChatGPT"));
        check("which app is ChatGPT's", Assistant.CHATGPT.isApp("ChatGPT") && Assistant.CHATGPT.isApp("com.openai.chatgpt") && !Assistant.CHATGPT.isApp("Claude"));

        if (failures > 0) {
            System.out.println(failures + " failed");
            System.exit(1);
        }
        System.out.println("NowLineTest: all passed");
    }
}
