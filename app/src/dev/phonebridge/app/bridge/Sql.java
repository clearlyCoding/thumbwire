package dev.phonebridge.app.bridge;

/** SQL for content-provider queries (contacts, messages, calendar). */
public final class Sql {
    /** A LIKE pattern matching v anywhere, with v's wildcards escaped. */
    public static String like(String v) {
        String e = v.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace("'", "''");
        return "'%" + e + "%' ESCAPE '\\'";
    }
}
