package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** What Claude is told after an answer got lost, case by case. */
public final class JournalTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    static final class P implements Journal.Phone {
        final List<String> done = new ArrayList<>();
        boolean locked, failing;

        public JSONObject call(String tool, JSONObject a) {
            done.add(tool);
            return result((failing ? "Couldn't do " : "Did ") + tool + "\nsecond line", failing);
        }

        public JSONObject look() { return locked ? null : result("Screen now: Chat", false); }
        public boolean locked() { return locked; }
    }

    static JSONObject result(String t, boolean err) {
        try {
            JSONObject r = new JSONObject().put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", t)));
            return err ? r.put("isError", true) : r;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONObject a(String j) {
        try { return new JSONObject(j); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static String run(Journal j, P p, String call, String tool, String args) { return run(j, p, call, null, tool, args); }

    static String run(Journal j, P p, String call, String chat, String tool, String args) { return FakePhone.text(j.run(call, chat, tool, a(args), p)); }

    public static void main(String[] args) throws Exception {
        String send = "{\"text\":\"Send\"}";
        Journal j = new Journal();
        P p = new P();
        run(j, p, "a.1", "tap", send);
        j.answered("a.1");
        check("answered: nothing is held", run(j, p, "a.2", "tap", send).startsWith("Did tap") && p.done.size() == 2);

        j.lost("a.2");
        String t = run(j, p, "b.1", "tap", "{\"text\":\"Send\",\"observe\":false,\"doing\":\"Trying again\"}");
        check("lost: the same tap is held, whatever Claude says it's doing", t.startsWith("NOT DONE AGAIN") && t.contains("- tap: it was done. Did tap") && !t.contains("second line") && t.contains("Screen now: Chat") && p.done.size() == 2);
        t = run(j, p, "b.2", "type_text", "{\"text\":\"hi\"}");
        check("sent together with it: held too", t.startsWith("NOT DONE YET") && p.done.size() == 2);
        j.answered("b.1");
        j.answered("b.2");
        Thread.sleep(Journal.TOGETHER_MS + 100);
        check("once Claude has read the report, it is done", run(j, p, "b.3", "tap", send).startsWith("Did tap") && p.done.size() == 3);

        j = new Journal();
        p = new P();
        p.failing = true;
        run(j, p, "a.1", "tap", send);
        j.lost("a.1");
        t = run(j, p, "b.1", "tap", send);
        check("a lost failure says that it failed", t.startsWith("NOT DONE YET") && t.contains("- tap: it failed. Couldn't do tap"));

        j = new Journal();
        p = new P();
        run(j, p, "a.1", "tap", send);
        j.lost("a.1");
        p.locked = true;
        t = run(j, p, "b.1", "tap", send);
        check("phone locked since: held, without what was on the screen", t.startsWith("NOT DONE AGAIN") && t.contains("- tap: it was done.") && !t.contains("Did tap") && !t.contains("Screen now"));

        j = new Journal();
        p = new P();
        run(j, p, "a.1", "tap", send);
        j.lost("a.1");
        check("answering or ending a call is never held", run(j, p, "b.1", "call", "{\"action\":\"end\"}").contains("Did call"));

        j = new Journal();
        p = new P();
        run(j, p, "a.1", "screen", "{}");
        j.lost("a.1");
        check("a lost look holds nothing up", run(j, p, "b.1", "tap", send).startsWith("Did tap"));

        j = new Journal();
        p = new P();
        j.lost("a.1"); // the link went before the phone got to it
        run(j, p, "a.1", "tap", send);
        check("dropped before it began, done anyway: known", run(j, p, "b.1", "tap", send).startsWith("NOT DONE AGAIN") && p.done.size() == 1);

        Journal k = new Journal();
        k.waitMs = 300;
        P q = new P();
        Journal.Entry hang = k.begin("a.1", "tap", a(send));
        k.lost("a.1");
        long t0 = System.nanoTime();
        t = run(k, q, "b.1", "tap", send);
        check("still running after the wait: says so, does nothing", t.contains("is still being done from before") && q.done.isEmpty() && RelayClient.ms(System.nanoTime() - t0) >= 290);
        k.answered("b.1");
        k.end(hang, result("Did tap", false));
        t = run(k, q, "b.2", "tap", send);
        check("and how it ended comes with the next one", t.contains("already done") && q.done.isEmpty());

        // Two chats use the phone. The one that didn't lose anything gets the report first.
        for (String how : new String[]{"screen", "press_key", "tap"}) {
            j = new Journal();
            p = new P();
            run(j, p, "a.1", "one", "tap", send);
            j.lost("a.1");
            t = run(j, p, "b.1", "two", how, how.equals("tap") ? send : "{}");
            boolean told = t.contains("- tap: it was done");
            j.answered("b.1");
            Thread.sleep(Journal.TOGETHER_MS + 100);
            int n = p.done.size();
            t = run(j, p, "b.2", "two", "type_text", "{\"text\":\"hi\"}");
            check("two chats, the other's " + how + " got the report: its next action isn't held", told && t.startsWith("Did type_text") && p.done.size() == n + 1);
            t = run(j, p, "b.3", "one", "tap", send);
            check("two chats, the other's " + how + " got the report: the first chat's repeat is still held", t.startsWith("NOT DONE AGAIN") && p.done.size() == n + 1);
            j.lost("b.3");
            check("and that report lost too: held again", run(j, p, "c.1", "one", "tap", send).startsWith("NOT DONE AGAIN"));
            j.answered("c.1");
            Thread.sleep(Journal.TOGETHER_MS + 100);
            check("then once more means once more", run(j, p, "c.2", "one", "tap", send).startsWith("Did tap"));
        }

        // Unknown tools count as acting; reading ones don't. Every tool in tools.json is one or the other on purpose.
        StringBuilder reads = new StringBuilder();
        JSONArray specs = new JSONObject(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("assets/tools.json")), "UTF-8")).getJSONArray("tools");
        for (int i = 0; i < specs.length(); i++) if (!Journal.acts(specs.getJSONObject(i).getString("name"), a("{}"))) reads.append(specs.getJSONObject(i).getString("name")).append(' ');
        java.util.TreeSet<String> r = new java.util.TreeSet<>(java.util.Arrays.asList(reads.toString().trim().split(" ")));
        check("tools that only look with no arguments: " + r, r.toString().equals("[device_setting, list_apps, media, notifications, phone_data, phone_status, reveal_masked, screen, wait]"));
        check("the fingerprint isn't the text", !Journal.print("type_text", a("{\"text\":\"secret\"}")).contains("secret"));

        System.out.println("JournalTest: " + pass + " passed, " + fail + " failed");
        System.exit(fail > 0 ? 1 : 0);
    }
}
