package dev.phonebridge.app;

/** Hand-off between {@link ClipActivity} and the clipboard tool waiting for its result. */
public final class ClipReader {
    private static final Object LOCK = new Object();
    private static long generation;
    private static String text, error;
    private static boolean ready;

    private ClipReader() {}

    /** Start waiting for a new reading; returns a token for {@link #await}. */
    public static long begin() {
        synchronized (LOCK) {
            generation++;
            ready = false;
            text = null;
            error = null;
            return generation;
        }
    }

    static void deliver(String t, String err) {
        synchronized (LOCK) {
            text = t;
            error = err;
            ready = true;
            LOCK.notifyAll();
        }
    }

    /** The clipboard text, or throws with the reason it could not be read. */
    public static String await(long token, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (LOCK) {
            while (!ready && token == generation) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) throw new Exception("timed out: the phone may be locked or showing a dialog");
                LOCK.wait(left);
            }
            if (error != null) throw new Exception(error);
            return text == null ? "" : text;
        }
    }
}
