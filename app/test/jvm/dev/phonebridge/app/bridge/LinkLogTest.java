package dev.phonebridge.app.bridge;

import java.io.File;

/** The relay connection's ups and downs in "Copy logs" (GitHub issue 1). */
public final class LinkLogTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    public static void main(String[] args) throws Exception {
        LinkLog l = new LinkLog(null);
        check("empty", l.text().contains("none yet"));
        long t = 1_766_683_000_000L;
        l.state(true, null, t);
        l.state(false, "Read timed out", t + 443_000);
        for (int i = 0; i < 5; i++) l.state(false, "Unable to resolve host \"relay.example\"", t + 445_000 + i * 60_000);
        l.state(true, null, t + 800_000);
        String[] lines = l.text().trim().split("\n");
        check("one line each, repeats counted", lines.length == 4);
        check("how long it was up, and why it ended", lines[1].contains("disconnected after 7m 23s: Read timed out"));
        check("failed tries become one line with a count and the last time", lines[2].contains("couldn't connect") && lines[2].contains("5 times, last "));
        check("back up", lines[3].endsWith("connected"));

        l.state(false, "failed to connect to relay.example/203.0.113.5 (port 443) from /10.20.30.40 (port 41000) after 20000ms", t + 900_000);
        check("the phone's own address is left out", !l.text().contains("10.20.30.40") && l.text().contains("relay.example/203.0.113.5"));
        l.add("two\nlines\tand a tab", t);
        check("an entry stays on one line", l.text().contains("two lines and a tab"));

        File f = File.createTempFile("link", ".log");
        f.delete();
        LinkLog a = new LinkLog(f);
        a.state(true, null, t);
        a.state(false, "Software caused connection abort", t + 1000);
        String before = a.text();
        LinkLog b = new LinkLog(f);
        check("kept when Android stops the app", b.text().equals(before));
        b.state(false, "no route", t + 2000);
        check("after a restart, a failed try isn't called a disconnect", b.text().contains("couldn't connect: no route"));
        for (int i = 0; i < 500; i++) b.add("event " + i, t + i);
        check("only the newest " + LinkLog.MAX, b.text().trim().split("\n").length == LinkLog.MAX && b.text().contains("event 499") && !b.text().contains("event 1\n"));
        java.nio.file.Files.write(f.toPath(), "garbage\n1\t2\tx\ty\n".getBytes());
        b = new LinkLog(f);
        b.add("fine", t);
        check("a damaged file is no problem", b.text().contains("fine"));
        f.delete();

        System.out.println("LinkLogTest: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
