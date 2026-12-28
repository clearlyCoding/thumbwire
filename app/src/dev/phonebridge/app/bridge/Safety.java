package dev.phonebridge.app.bridge;

/** The refusal Claude gets for actions that cut it off from the phone or destroy data, until it passes allow_risky=true. */
public final class Safety {
    public static String refusal(String level, String why) {
        if (level.equals("cuts_access"))
            return "Blocked: this " + why + ". That would cut " + Assistant.now().title + " off from the phone until the user fixes it by hand. Only do it if "
                    + "the user explicitly asked for exactly this after being told that consequence; then call again with allow_risky=true.";
        return "Blocked: this " + why + ", which cannot be undone. Confirm with the user first (say exactly what will be deleted or "
                + "changed), then call again with allow_risky=true.";
    }
}
