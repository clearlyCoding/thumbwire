package dev.phonebridge.app.bridge;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The AI assistants people use Thumbwire with: Claude and ChatGPT. Both connect through the same
 * link and get the same phone. What differs is the app to step back from after an approval, the
 * words on the screen, the setup steps, and how the tools are offered (see LookOnly).
 */
public enum Assistant {
    CLAUDE("Claude", "claude", new String[]{"claude", "anthropic"}, "com.anthropic.claude", "com.anthropic.aibo"),
    CHATGPT("ChatGPT", "chatgpt", new String[]{"chatgpt", "openai"}, "com.openai.chatgpt");

    /** The name people know it by. */
    public final String title;
    /** How it's saved in the settings, and marked in a session id. */
    public final String id;
    /** Its main app on the phone. */
    public final String mainApp;
    /** Its apps that can hold a voice call. */
    final Set<String> apps;
    private final String[] words;

    Assistant(String title, String id, String[] words, String... apps) {
        this.title = title;
        this.id = id;
        this.words = words;
        this.mainApp = apps[0];
        this.apps = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(apps)));
    }

    /** The one the user picked in Thumbwire (or the first to connect): the one meant when a request doesn't say. */
    private static volatile Assistant chosen = CLAUDE;
    /** The one whose request this thread is answering. */
    private static final ThreadLocal<Assistant> asking = new ThreadLocal<>();

    public static Assistant chosen() { return chosen; }

    public static void choose(Assistant a) { chosen = a == null ? CLAUDE : a; }

    /** The assistant being answered on this thread; outside a request, the chosen one. */
    public static Assistant now() {
        Assistant a = asking.get();
        return a != null ? a : chosen;
    }

    /** Whether this request came from an assistant Thumbwire recognised (so not only from the choice). */
    public static Assistant asking() { return asking.get(); }

    static void answering(Assistant a) {
        if (a == null) asking.remove();
        else asking.set(a);
    }

    public static Assistant byId(String id) {
        for (Assistant a : values()) if (a.id.equals(id)) return a;
        return null;
    }

    /** Who a client is, from the name it gives when it connects ("claude-ai", "openai-mcp"), or null. */
    static Assistant fromClient(String name) {
        return name == null ? null : mentioned(name);
    }

    private static Assistant mentioned(String s) {
        String l = s.toLowerCase(Locale.ROOT);
        for (Assistant a : values()) for (String w : a.words) if (l.contains(w)) return a;
        return null;
    }

    /** Whether open_app is going back to this assistant's app, by name or package. */
    boolean isApp(String app) {
        return app != null && (apps.contains(app) || mentioned(app) == this);
    }

    /**
     * Whether this assistant's app came up over the app it was working in, as it does for an
     * approval. inFront null: only whether it was working in another app at all.
     */
    boolean steppedInFrontOf(String workApp, String inFront) {
        if (workApp == null || workApp.isEmpty() || mainApp.equals(workApp)) return false;
        return inFront == null || mainApp.equals(inFront);
    }

    /** Whose app this package is, or null. */
    static Assistant ofPackage(String pkg) {
        for (Assistant a : values()) if (a.apps.contains(pkg)) return a;
        return null;
    }

    // ------------------------------------------------------------------ sessions

    /**
     * A client says who it is only when it connects; its later requests carry the session id it was
     * given. So the id says which assistant it is, and one phone can serve both at once without
     * mixing them up. It isn't a secret and opens nothing: the link does that.
     */
    static String sessionId(Assistant a, String random) { return a == null ? random : a.id + "-" + random; }

    static Assistant ofSession(String sessionId) {
        int dash = sessionId == null ? -1 : sessionId.indexOf('-');
        return dash < 0 ? null : byId(sessionId.substring(0, dash));
    }

    /** Thumbwire's own words, written for Claude, for whoever is asking. Never for text from the phone's screen. */
    static String say(String words) {
        Assistant a = now();
        return a == CLAUDE ? words : words.replace("Claude", a.title);
    }
}
