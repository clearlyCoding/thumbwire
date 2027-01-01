package dev.phonebridge.app.bridge;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioManager;

import java.util.Map;
import java.util.function.IntSupplier;

/**
 * Keeps the line at the top of the phone true between Claude's steps (see NowLine): which app is in
 * front, whether a voice chat is going on, and what else has the sound. It looks once a second, only
 * while the line is up, and keeps nothing. Android tells no app that another one is muted, so "muted"
 * is worked out: a voice chat with Claude was on, and a call, video or music now has the sound.
 */
public final class NowWatch implements NowLine.World {
    /** How many of the microphone's users right now are Thumbwire itself. */
    public static volatile IntSupplier ownMic = () -> 0;

    private final Tools t;
    private Thread thread;

    NowWatch(Tools t) { this.t = t; }

    /** Starts looking, unless it already does. */
    synchronized void go() {
        if (thread != null) return;
        thread = new Thread(() -> {
            while (true) {
                try {
                    t.now.tick(this, System.currentTimeMillis());
                } catch (RuntimeException e) { // the line is never worth a crash
                    android.util.Log.w("Thumbwire", "status line: " + e);
                }
                synchronized (this) {
                    if (!t.now.busy()) {
                        thread = null;
                        return;
                    }
                }
                try {
                    Thread.sleep(NowLine.TICK_MS);
                } catch (InterruptedException e) {
                    synchronized (this) { thread = null; }
                    return;
                }
            }
        }, "now-line");
        thread.setDaemon(true);
        thread.start();
    }

    @Override public boolean locked() { return t.dev.secureLocked(); }

    @Override
    public String front() {
        String p = t.frontApp();
        return p == null || p.isEmpty() || p.equals("com.android.systemui") || p.equals("android") ? null : p;
    }

    @Override public boolean isHome(String pkg) { return pkg.equals(t.dev.homeApp.get()); }

    @Override public boolean isAssistant(String pkg) { return CallCard.CALL_APPS.contains(pkg); }

    @Override public String assistant() { return Assistant.now().title; }

    private AudioManager audio() { return (AudioManager) t.ctx.getSystemService(Context.AUDIO_SERVICE); }

    /** The assistant's call notification, or a microphone in use that isn't Thumbwire's own listening. */
    @Override
    public boolean voice() {
        if (t.notifs != null) synchronized (t.notifs) {
            for (Map<String, Object> n : t.notifs.current.values()) if (CallCard.isCall(n)) return true;
        }
        AudioManager am = audio();
        return am != null && am.getActiveRecordingConfigurations().size() > ownMic.getAsInt();
    }

    @Override
    public NowLine.Sound sound() {
        AudioManager am = audio();
        int mode = am == null ? AudioManager.MODE_NORMAL : am.getMode();
        // Voice chats use the second mode too, so there the call's own notification has to say it's someone else's.
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION && otherCall()) return new NowLine.Sound(NowLine.Sound.Kind.CALL, null);
        try {
            for (Media.Player p : t.playersNow.now()) {
                String pkg = p.pkg();
                if (!Media.on(p) || CallCard.CALL_APPS.contains(pkg)) continue;
                boolean hide = t.policy.level(pkg) == AppPolicy.Level.BLOCKED;
                return new NowLine.Sound(hide ? NowLine.Sound.Kind.OTHER : kind(pkg), hide ? null : t.dev.label(pkg), pkg);
            }
        } catch (Tools.Bad e) { // no notification access: Thumbwire can't see what is playing
            return null;
        }
        return null;
    }

    /** The person's own tap, so a blocked app's player is paused too. */
    @Override public boolean pause(String pkg) { return t.media.quiet(pkg); }

    private boolean otherCall() {
        if (t.notifs != null) synchronized (t.notifs) {
            for (Map<String, Object> n : t.notifs.current.values())
                if ("call".equals(n.get("category")) && !CallCard.CALL_APPS.contains(String.valueOf(n.get("pkg")))) return true;
        }
        return false;
    }

    /** What the app says it is for, on Google Play and in its own file. */
    private NowLine.Sound.Kind kind(String pkg) {
        try {
            int c = t.ctx.getPackageManager().getApplicationInfo(pkg, 0).category;
            if (c == ApplicationInfo.CATEGORY_VIDEO) return NowLine.Sound.Kind.VIDEO;
            if (c == ApplicationInfo.CATEGORY_AUDIO) return NowLine.Sound.Kind.MUSIC;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        return pkg.equals("com.google.android.youtube") ? NowLine.Sound.Kind.VIDEO : NowLine.Sound.Kind.OTHER;
    }
}
