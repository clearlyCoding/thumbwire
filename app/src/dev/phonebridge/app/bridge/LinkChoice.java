package dev.phonebridge.app.bridge;

/**
 * Which link Claude is given: the private one (encrypted between Claude and this phone) or the
 * older one, which the relay can read. Plain Java, for tests.
 *
 * The private link has a secret of its own, because the older link's secret has passed through the
 * relay. Both work until Claude first uses the private one; from then on the older one is refused
 * for good, so nobody can be moved back to it without noticing.
 */
public final class LinkChoice {
    /** How long somebody setting up waits for the private link before being given the older one. */
    public static final long WAIT_MS = 90_000;

    private LinkChoice() {}

    static String url(String base, String secret) { return base.replaceAll("/+$", "") + "/" + secret + "/mcp"; }

    /**
     * Who is cut off when `asking` is the first to use the private link: the other assistant, if it was
     * using the older link, or "". Both can use one phone, and the older link stops for both at once.
     * @param oldUsers  the ids of the assistants seen on the older link, spaces between; "" on a phone
     *                  updated from a version that didn't note them, where only Claude could be meant
     */
    public static String leftBehind(boolean connected, String oldUsers, Assistant asking) {
        if (!connected || asking == null) return "";
        String users = " " + (oldUsers.trim().isEmpty() ? Assistant.CLAUDE.id : oldUsers) + " ";
        for (Assistant a : Assistant.values()) if (a != asking && users.contains(" " + a.id + " ")) return a.id;
        return "";
    }

    /** The assistants seen on the older link, with this one added. */
    public static String withUser(String oldUsers, Assistant a) {
        return a == null || (" " + oldUsers + " ").contains(" " + a.id + " ") ? oldUsers : (oldUsers + " " + a.id).trim();
    }

    /**
     * The link to show, or null while there is none yet.
     * @param privateBase  the private link's address, once the phone can answer for it, or null
     * @param coming       the relay has private links and this phone's isn't ready or refused yet
     * @param privateUsed  Claude has used the private link
     * @param claudeKnows  Claude is already connected through the older link
     * @param waitedMs     how long the phone has been connected to the relay
     */
    public static String link(String privateBase, String privateSecret, boolean coming, boolean privateUsed,
                              String oldBase, String oldSecret, boolean claudeKnows, long waitedMs) {
        if (privateBase != null) return url(privateBase, privateSecret);
        if (privateUsed || oldBase == null) return null;
        if (coming && !claudeKnows && waitedMs < WAIT_MS) return null;
        return url(oldBase, oldSecret);
    }
}
