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
            if (t != null) text = t;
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
        check("then lingers for the next step", f.hideIn == NowLine.LINGER_MS);
        n.start("screen", json("{}"), null, false, "Messages", APPS);
        check("a look at the screen keeps Claude's line and keeps it up", "Opening Sam's chat".equals(f.text) && f.hideIn == -1);
        n.start("wait", json("{}"), null, false, "Messages", APPS);
        n.end(false);
        check("two calls at once: stays until both are over", f.hideIn == -1);
        n.end(false);
        check("both over", f.hideIn == NowLine.LINGER_MS);
        n.start("screen", json("{}"), null, true, "Messages", APPS);
        is("locked since: Claude's line goes", f.text, "Looking at the screen");
        n.end(false);
        n.start("scroll", json("{}"), "Finding the address", false, null, APPS);
        n.end(false);
        f.text = null; // the screen went off
        n.start("screen", json("{}"), null, false, null, APPS);
        is("an old line isn't brought back", f.text, "Looking at the screen");
        n.end(true);
        check("back in Claude: goes sooner", f.hideIn == NowLine.BACK_IN_CLAUDE_MS);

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
