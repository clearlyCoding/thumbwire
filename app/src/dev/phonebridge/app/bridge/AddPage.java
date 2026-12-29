package dev.phonebridge.app.bridge;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;

/**
 * The page where a person adds Thumbwire to their assistant. Claude documents a link that opens its
 * "add custom connector" form already filled in; it only fills the form, the person still checks and
 * confirms it. ChatGPT has no such link (December 2026), so there it's the page with the plus.
 */
public final class AddPage {
    /** Claude's connectors page (where "Add" is), and the list of your own connectors (where each one's permissions are). */
    public static final String CLAUDE = "https://claude.ai/customize/connectors", CLAUDE_YOURS = CLAUDE + "/yours";
    public static final String CHATGPT = "https://chatgpt.com/plugins";

    /** What the connector is called. The second name is for someone whose list still has the older one. */
    public static final String NAME = "Thumbwire", NAME_PRIVATE = "Thumbwire Private";

    private AddPage() {}

    /**
     * Claude's form with the name and the link in it. The link is the key to the phone and ends up in
     * this address, so it must never be logged. Without a proper https link, the plain connectors page.
     */
    public static String claudeFilled(String name, String link) {
        if (link == null || !link.startsWith("https://")) return CLAUDE;
        return CLAUDE + "?modal=add-custom-connector&connectorName=" + encode(name) + "&connectorUrl=" + encode(link);
    }

    /** For a query value; a space as %20, because a "+" can arrive as a plus sign. */
    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e); // every Android has UTF-8
        }
    }
}
