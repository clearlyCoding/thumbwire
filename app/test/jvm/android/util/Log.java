package android.util;
/** JVM stand-in for Android's Log (the real one is native). Test use only. */
public final class Log {
    public static final int VERBOSE = 2, DEBUG = 3, INFO = 4, WARN = 5, ERROR = 6, ASSERT = 7;
    public static boolean isLoggable(String tag, int level) { return false; }
    public static int v(String t, String m) { return 0; }
    public static int v(String t, String m, Throwable e) { return 0; }
    public static int d(String t, String m) { return 0; }
    public static int d(String t, String m, Throwable e) { return 0; }
    /** What was logged with i, for tests that check a line. */
    public static final java.util.List<String> LINES = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    public static int i(String t, String m) { LINES.add(m); return 0; }
    public static int i(String t, String m, Throwable e) { return 0; }
    public static int w(String t, String m) { return 0; }
    public static int w(String t, String m, Throwable e) { return 0; }
    public static int w(String t, Throwable e) { return 0; }
    public static int e(String t, String m) { return 0; }
    public static int e(String t, String m, Throwable e) { return 0; }
    public static int wtf(String t, String m) { return 0; }
    public static int wtf(String t, String m, Throwable e) { return 0; }
    public static int println(int p, String t, String m) { return 0; }
    public static String getStackTraceString(Throwable t) { return String.valueOf(t); }
}
