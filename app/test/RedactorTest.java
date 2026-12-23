import dev.phonebridge.app.bridge.MaskVault;
import dev.phonebridge.app.bridge.Redactor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Corpus test for the Redactor: java RedactorTest app/test/redaction_corpus.json
 * Pass: recall >= 95% on the values that must be masked, false positives < 2% of ordinary-number cases.
 * Run from the repo root:
 *   javac -d /tmp/rt app/src/dev/phonebridge/app/bridge/MaskVault.java app/src/dev/phonebridge/app/bridge/Redactor.java app/test/RedactorTest.java
 *   java -cp /tmp/rt RedactorTest app/test/redaction_corpus.json
 */
public class RedactorTest {
    public static void main(String[] a) throws Exception {
        String json = new String(Files.readAllBytes(Paths.get(a.length > 0 ? a[0] : "app/test/redaction_corpus.json")), StandardCharsets.UTF_8);
        @SuppressWarnings("unchecked")
        List<Object> cases = (List<Object>) ((Map<String, Object>) new Json(json).value()).get("cases");
        int expected = 0, found = 0, negatives = 0, falsePos = 0;
        List<String> misses = new ArrayList<>(), fps = new ArrayList<>();
        for (Object o : cases) {
            @SuppressWarnings("unchecked")
            Map<String, Object> c = (Map<String, Object>) o;
            String text = (String) c.get("text");
            @SuppressWarnings("unchecked")
            List<Object> expect = (List<Object>) c.get("expect");
            Redactor r = new Redactor(new MaskVault());
            List<String> got = new ArrayList<>();
            for (Redactor.Hit h : r.find(text)) got.add(h.value);
            if (expect.isEmpty()) {
                negatives++;
                if (!got.isEmpty()) {
                    falsePos++;
                    fps.add(text + "  -> " + got);
                }
            } else {
                if (c.containsKey("note"))
                    for (String g : got) if (!expect.contains(g)) fps.add(text + "  -> extra " + g + " (" + c.get("note") + ")");
                for (Object e : expect) {
                    expected++;
                    if (got.contains(e)) found++;
                    else misses.add(text + "  (wanted " + e + ", got " + got + ")");
                }
            }
            // The masked text must not contain any expected value.
            String masked = r.mask(text, "test", null);
            for (Object e : expect)
                if (masked.contains((String) e)) misses.add("LEAK in masked text: " + masked);
        }
        double recall = expected == 0 ? 1 : 100.0 * found / expected, fpRate = negatives == 0 ? 0 : 100.0 * falsePos / negatives;
        for (String m : misses) System.out.println("MISS  " + m);
        for (String f : fps) System.out.println("FALSE " + f);
        System.out.printf("recall %.1f%% (%d/%d), false positives %.1f%% (%d/%d)%n", recall, found, expected, fpRate, falsePos, negatives);
        vaultChecks();
        boolean ok = recall >= 95 && fpRate < 2;
        System.out.println(ok ? "PASS" : "FAIL");
        System.exit(ok ? 0 : 1);
    }

    /** Stable placeholders, masking of known values without context, joined split codes, expiry. */
    static void vaultChecks() {
        MaskVault v = new MaskVault();
        Redactor r = new Redactor(v);
        String a = r.mask("Your verification code is 482913", "sms", null);
        String b = r.mask("Code 482913 again", "sms", null);
        String c = r.mask("Typed 482913 into the field", "app", null);
        String d = r.mask("Your WhatsApp code: 123-456. Link: v.whatsapp.com/123456", "sms", null);
        check(a.equals("Your verification code is [code·a1]"), "first mask: " + a);
        check(b.equals("Code [code·a1] again"), "stable placeholder: " + b);
        check(c.equals("Typed [code·a1] into the field"), "known value without context: " + c);
        check(!d.contains("123456") && !d.contains("123-456"), "joined split code: " + d);
        check("482913".equals(v.get("[code·a1]").value), "vault lookup");
        check(v.get("code.a1") != null, "dot spelling");
        check(r.mask("order 1482913", "x", null).equals("order 1482913"), "no partial-number masking");
        String twice = r.mask("Enter code 482913482913", "chrome", null);
        check(twice.equals("Enter code [code·a1][code·a1]"), "code typed twice stays masked: " + twice);
        String thrice = r.mask("482913482913482913", "chrome", null);
        check(thrice.equals("[code·a1][code·a1][code·a1]"), "code typed three times: " + thrice);
        check(r.hasSecret("field: 482913482913"), "hasSecret sees a doubled code");
        System.out.println("vault checks done");
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            System.out.println("VAULT FAIL: " + what);
            System.exit(1);
        }
    }

    /** Minimal JSON reader (objects, arrays, strings, numbers, true/false/null) for the corpus. */
    static final class Json {
        final String s;
        int i;

        Json(String s) { this.s = s; }

        Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> m = new LinkedHashMap<>();
                i++;
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                while (true) {
                    ws();
                    String k = (String) value();
                    ws();
                    i++; // :
                    m.put(k, value());
                    ws();
                    if (s.charAt(i++) == '}') return m;
                }
            }
            if (c == '[') {
                List<Object> l = new ArrayList<>();
                i++;
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i++) == ']') return l;
                }
            }
            if (c == '"') {
                StringBuilder b = new StringBuilder();
                i++;
                while (s.charAt(i) != '"') {
                    char ch = s.charAt(i++);
                    if (ch == '\\') {
                        char e = s.charAt(i++);
                        if (e == 'u') { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                        else b.append(e == 'n' ? '\n' : e == 't' ? '\t' : e);
                    } else b.append(ch);
                }
                i++;
                return b.toString();
            }
            int st = i;
            while (i < s.length() && ",]} \n\r\t".indexOf(s.charAt(i)) < 0) i++;
            String w = s.substring(st, i);
            return w.equals("true") ? Boolean.TRUE : w.equals("false") ? Boolean.FALSE : w.equals("null") ? null : (Object) Double.parseDouble(w);
        }

        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
    }
}
