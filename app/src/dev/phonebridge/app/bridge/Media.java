package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.List;

/**
 * Play, pause, stop, next and previous, sent to the player that is meant and checked afterwards.
 * A media key alone goes to whichever app Android picks and says nothing about what happened, so
 * "Sent pause" was also the answer when the video simply went on.
 */
final class Media {
    /** One app's player, as Android's media controls see it. */
    interface Player {
        String pkg();

        /** "playing", "buffering", "paused", "stopped", or "" for anything else. */
        String state();

        /** What it plays, or null. */
        String title();

        /** play, pause, stop, next or previous, to this player only. */
        void send(String action);
    }

    interface Phone {
        /** Every player there is now, in Android's order. Throws when Thumbwire may not see them. */
        List<Player> players() throws Tools.Bad;

        /** The media key, which Android gives to the app it picks. */
        void key(String action) throws Exception;

        String label(String pkg);

        /** Apps the user blocked in Thumbwire's privacy settings aren't named or steered. */
        boolean blocked(String pkg);

        /** The app of the picture-in-picture window on the screen, or null. */
        String floating();

        /** Whether a voice chat with Claude or ChatGPT is going on, as far as Thumbwire can tell. */
        default boolean voice() { return false; }
    }

    /** How long a player gets to do it, and how often to look. */
    static long waitMs = 2500, lookMs = 250;

    private final Phone phone;

    Media(Phone phone) { this.phone = phone; }

    static boolean on(Player p) { return p.state().equals("playing") || p.state().equals("buffering"); }

    /** Does it and says what became of it. app: the package that is meant, or null for whatever is playing. */
    String act(String action, String app) throws Exception {
        List<Player> all;
        try {
            all = phone.players();
        } catch (Tools.Bad e) {
            if (!starts(action) && phone.voice()) return "NOT DONE: without notification access Thumbwire can't see what is playing, and with the voice chat on, Android could give "
                    + action + " to the voice chat and end it. Use the buttons on the app's screen.";
            phone.key(action);
            return "Sent " + action + " to the app Android picks. (Not checked: without notification access Thumbwire can't see what is playing"
                    + (app == null ? "" : ", or choose " + phone.label(app)) + ". Look at the screen to see whether it worked.)";
        }
        List<Player> seen = new ArrayList<>();
        // The voice chat itself can have a player, and pausing it hangs up: only when it's the one that was named.
        for (Player p : all) if (!phone.blocked(p.pkg()) && (p.pkg().equals(app) || !CallCard.CALL_APPS.contains(p.pkg()))) seen.add(p);
        Player p = pick(seen, action, app);
        if (p == null) {
            if (app != null) return "NOT DONE: " + phone.label(app) + " has no player that Android's media controls can reach right now, so nothing was sent. "
                    + (starts(action) ? "Open it with open_app, or use play_search." : "Use the buttons on its screen (tap the video first to show them)"
                    + (app.equals(phone.floating()) ? ", or press_key key=close_floating to close its floating window." : "."));
            if (!starts(action) && phone.voice()) return "NOT DONE: Thumbwire sees nothing playing, and with the voice chat on, Android could give " + action
                    + " to the voice chat and end it. If something is playing, use the buttons on its screen.";
            phone.key(action);
            return "Sent " + action + " to the app Android picks. (Not checked: Thumbwire sees no player it can check. Look at the screen to see whether it worked.)";
        }
        String did = action.equals("toggle") ? on(p) ? "pause" : "play" : action;
        String who = phone.label(p.pkg()), was = p.title();
        if (starts(did) && on(p)) return who + " is already playing" + what(was) + ".";
        if (ends(did) && !on(p)) return who + " is already " + (p.state().isEmpty() ? "not playing" : p.state()) + "." + others(seen, p) + floatingToo(p);
        p.send(did);
        if (did.equals("next") || did.equals("previous")) {
            Player now = p;
            for (long left = waitMs; left > 0; left -= lookMs) {
                Device.sleep(lookMs);
                now = again(p);
                if (now.title() != null && !now.title().equals(was)) return "Done: " + who + " went to the " + did + " one" + what(now.title()) + ".";
            }
            // Not a second time: a player that is only slow to say so would skip two.
            return "Sent " + did + " to " + who + ", but it still shows " + (was == null ? "no title, so Thumbwire can't tell whether it moved" : "\"" + was + "\"") + ". Check before sending it again.";
        }
        if (became(p, did)) return said(did, who, was, seen, p);
        // Some apps listen only to the media key. Only while it can't reach another app that is playing.
        boolean alone = true;
        for (Player o : seen) if (!o.pkg().equals(p.pkg()) && on(o)) alone = false;
        if (starts(did) || alone && !phone.voice()) { // a voice chat could get the key, and end
            phone.key(did);
            if (became(p, did)) return said(did, who, was, seen, p);
        }
        return "NOTHING CHANGED: " + who + " is " + (on(again(p)) ? "still playing" : "still not playing") + " after " + did + ". "
                + "Use the buttons on its screen instead (tap the video first to show them)"
                + (ends(did) && p.pkg().equals(phone.floating()) ? ", or press_key key=close_floating to close its floating window." : ".");
    }

    /** Pauses this app if it is still playing; true when it was and has stopped. */
    boolean quiet(String pkg) {
        try {
            for (Player p : phone.players()) {
                if (!p.pkg().equals(pkg) || !on(p)) continue;
                p.send("pause");
                return became(p, "pause");
            }
        } catch (Exception ignored) {
            // can't see the players
        }
        return false;
    }

    /** Whether this app is playing now; false also when Thumbwire can't see. */
    boolean playing(String pkg) {
        try {
            for (Player p : phone.players()) if (p.pkg().equals(pkg) && on(p)) return true;
        } catch (Exception ignored) {
            // can't see the players
        }
        return false;
    }

    private static boolean starts(String action) { return action.equals("play"); }

    private static boolean ends(String action) { return action.equals("pause") || action.equals("stop"); }

    /** The one that is meant: the app that was named, else what is playing (a floating video first), else the last one used. */
    private Player pick(List<Player> seen, String action, String app) {
        Player on = null, paused = null, first = null;
        String over = app == null ? phone.floating() : null;
        for (Player p : seen) {
            if (app != null && !p.pkg().equals(app)) continue;
            if (on(p) && (on == null || p.pkg().equals(over) && !on.pkg().equals(over))) on = p;
            if (p.state().equals("paused") && paused == null) paused = p;
            if (first == null) first = p;
        }
        if (starts(action) && app == null && paused != null && on == null) return paused;
        return on != null ? on : paused != null ? paused : first;
    }

    private Player again(Player p) throws Exception {
        for (Player q : phone.players()) if (q.pkg().equals(p.pkg())) return q;
        return new Gone(p.pkg());
    }

    private boolean became(Player p, String did) throws Exception {
        for (long left = waitMs; left > 0; left -= lookMs) {
            Device.sleep(lookMs);
            if (on(again(p)) == starts(did)) return true;
        }
        return false;
    }

    private String said(String did, String who, String was, List<Player> seen, Player p) throws Exception {
        String verb = did.equals("play") ? "Playing: " : did.equals("stop") ? "Stopped: " : "Paused: ";
        String t = starts(did) ? again(p).title() : was;
        return verb + who + what(t) + "." + (starts(did) ? "" : others(seen, p) + floatingToo(p));
    }

    private static String what(String title) { return title == null || title.isEmpty() ? "" : " (\"" + title + "\")"; }

    private String others(List<Player> seen, Player p) {
        StringBuilder s = new StringBuilder();
        for (Player o : seen) if (!o.pkg().equals(p.pkg()) && on(o)) s.append(s.length() > 0 ? ", " : "").append(phone.label(o.pkg()));
        return s.length() == 0 ? "" : " Still playing: " + s + " (send it again with app= to choose that one).";
    }

    private String floatingToo(Player p) {
        return p.pkg().equals(phone.floating()) ? " Its floating window is still on the screen: press_key key=close_floating closes it." : "";
    }

    /** A player that went away: it plays nothing. */
    private static final class Gone implements Player {
        private final String pkg;

        Gone(String pkg) { this.pkg = pkg; }

        @Override public String pkg() { return pkg; }
        @Override public String state() { return ""; }
        @Override public String title() { return null; }
        @Override public void send(String action) {}
    }
}
