package dev.phonebridge.app.bridge;

/** Lets TypeTwiceTest read Device's words for an Enter that failed. */
public final class EnterWords {
    private EnterWords() {}

    public static String of(boolean typed) { return Device.enterFailed(typed, "the field refused enter"); }
}
