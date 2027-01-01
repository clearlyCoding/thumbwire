package dev.phonebridge.app.bridge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks secrets in text before it leaves the phone: one-time codes, card numbers, IBANs, bank
 * account numbers, government IDs, and (if switched on) email addresses and phone numbers. Each
 * value becomes a placeholder such as [code·a1]; the real value stays in the {@link MaskVault}, and
 * any later appearance of it is masked too, even without context. Plain Java (no Android), so the
 * corpus test (app/test) runs on a computer.
 */
public final class Redactor {
    public static final class Options {
        public boolean codes = true, cards = true, banks = true, ids = true, emails = false, phones = false;
    }

    public static final class Hit {
        public final int start, end;
        public final String kind, value;

        Hit(int start, int end, String kind, String value) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.value = value;
        }
    }

    public final MaskVault vault;
    public volatile Options opts = new Options();
    private final Map<String, Integer> today = new LinkedHashMap<>();
    private String day = "";

    public Redactor(MaskVault vault) {
        this.vault = vault;
    }

    // ------------------------------------------------------------------ patterns

    /** Words that put a nearby number in "one-time code" territory, in the languages people text in most. */
    static final String CODE_WORDS_LATIN = "codes?|otp|one[- ]?time|passcode|pass code|password|pin|2fa|two[- ]?factor|verif(?!ied)\\w*|authenticat(?!ed)\\w*|auth"
            + "|security code|log ?in|log-in|sign[- ]?in|confirm(?:ation)?|access code|token|tan|mtan"
            + "|c[oó]digo|clave|contrase[ñn]a|senha|verifica[cç][aã]o|v[ée]rification|mot de passe|best[aä]tigung\\w*|sicherheitscode"
            + "|passwort|codice|verifica|kode|kod|verifikasi|sandi|do[gğ]rulama|[şs]ifre|m[aã] x[aá]c (?:nh[aậ]n|th[uự]c)";
    static final String CODE_WORDS_OTHER = "код|пароль|подтвержд|رمز|كود|التحقق|كلمة المرور|کوڈ|تصدیق|کد|تایید|او ٹی پی|कोड|ओटीपी|सत्यापन|पासवर्ड|पिन"
            + "|验证码|驗證碼|校验码|动态码|动态密码|密码|認証コード|確認コード|ワンタイム|パスワード|인증번호|인증 번호|인증코드|비밀번호|รหัส";
    static final Pattern CODE_WORDS = Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + CODE_WORDS_LATIN + ")(?![\\p{L}])|(?:" + CODE_WORDS_OTHER + ")",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** "Code" in these phrases is never a secret. */
    static final Pattern NOT_SECRET_CODE = Pattern.compile("(?:postal|zip|post|area|country|dial(?:l?ing)?|promo|discount|coupon|referral|error|status"
            + "|reason|product|item|sku|airport|tax|bar|qr|source|colou?r|dress)\\s*$", Pattern.CASE_INSENSITIVE);

    /** A number right after "from" or "to" is a sender or recipient (a short code or phone number), not a code. */
    static final Pattern SENDER = Pattern.compile("(?:\\bfrom|\\bsender|\\d:\\d\\d\\s+to)\\s*:?\\s*$", Pattern.CASE_INSENSITIVE);

    static final String NOT_BEFORE = "(?<![\\p{L}\\p{N}$€£¥₹#@+/=_.:,-])";
    static final String NOT_AFTER = "(?![\\p{L}\\p{N}/:%_=-]|[.,][\\p{N}]|\\s?(?:%|px|ms|mb|gb|kb|km|kg|mg|min|mins|hrs?|years?|days?|am|pm|usd|eur|gbp|inr|rs)\\b)";
    /** 4-8 digits standing alone, or 3+3 / 4+4 digits split by a space or dash. */
    static final Pattern CODE_NUM = Pattern.compile(NOT_BEFORE + "(\\d{4,8}|\\d{3}[ -]\\d{3}|\\d{4}[ -]\\d{4})" + NOT_AFTER, Pattern.CASE_INSENSITIVE);
    /** The same, written out: one digit at a time (4 8 2 9 1 3) or in pairs (48 29 13). */
    static final Pattern CODE_SPACED = Pattern.compile("(?<![\\p{L}\\p{N}$€£¥₹#@+/=_.:,-])(?<!\\d[ -])(\\d(?:[ -]\\d){3,7}|\\d\\d(?:[ -]\\d\\d){2,3})(?![\\p{L}\\p{N}/:%_=-]|[.,]\\d|[ -]\\d)");
    /** A line that is nothing but the number, as it is or as one element of a screen listing. */
    static final Pattern ALONE = Pattern.compile("[\\s\\p{Pi}\\p{Pf}\\p{Ps}\\p{Pe}\"'*>.:-]*");
    static final Pattern LISTED = Pattern.compile("^\\s*\\[\\d+\\] \\S+ \"([^\"]*)\"");
    /** Letters and digits mixed, 6-8 long (X7K9P2), or a short prefix and digits (G-482913). */
    static final Pattern CODE_ALNUM = Pattern.compile("(?<![\\p{L}\\p{N}_#-])((?=[A-Z0-9]*\\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{6,8}|[A-Z]{1,3}-\\d{4,8})(?![\\p{L}\\p{N}_-])");

    static final Pattern CARD = Pattern.compile("(?<![\\d-])(?:\\d[ -]?){12,18}\\d(?![\\d-])");
    static final Pattern CARD_WORDS = Pattern.compile("card|visa|master ?card|amex|american express|discover|debit|credit|kart|tarjeta|carte|karte", Pattern.CASE_INSENSITIVE);
    static final Pattern IBAN = Pattern.compile("(?<![A-Z0-9])[A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30}(?![A-Z0-9])");
    static final Pattern ACCOUNT_WORDS = Pattern.compile("(?<![\\p{L}])(?:account|acct|a/c|routing|aba|sort ?code|bsb|clabe|cuenta|compte|konto|conto|rekening|iban)(?![\\p{L}])|حساب|खाता|اکاؤنٹ|сч[её]т",
            Pattern.CASE_INSENSITIVE);
    static final Pattern ACCOUNT_NUM = Pattern.compile("(?<![\\d.,-])\\d(?:[ -]?\\d){5,16}(?![\\d.,]\\d|\\d)");
    static final Pattern SSN = Pattern.compile("(?<![\\d-])(?!000|666|9\\d\\d)\\d{3}-(?!00)\\d{2}-(?!0000)\\d{4}(?![\\d-])");
    static final Pattern NINE = Pattern.compile("(?<![\\d-])\\d{3}[ -]?\\d{2,3}[ -]?\\d{3,4}(?![\\d-])");
    static final Pattern ID_WORDS = Pattern.compile("ssn|social security|social insurance|\\bsin\\b|\\bnas\\b", Pattern.CASE_INSENSITIVE);
    static final Pattern EMAIL = Pattern.compile("(?<![\\w.+-])[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+");
    static final Pattern PHONE = Pattern.compile("(?<![\\w+])\\+?\\d[\\d ().-]{7,18}\\d(?![\\w])");

    // ------------------------------------------------------------------ checks

    static String digits(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) if (c >= '0' && c <= '9') b.append(c);
        return b.toString();
    }

    static boolean luhn(String d) {
        int sum = 0;
        boolean dbl = false;
        for (int i = d.length() - 1; i >= 0; i--) {
            int v = d.charAt(i) - '0';
            if (dbl) {
                v *= 2;
                if (v > 9) v -= 9;
            }
            sum += v;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }

    /** A card network's number range and length (Visa, Mastercard, Amex, Discover, JCB, Diners, UnionPay, Maestro). */
    static boolean cardShape(String d) {
        int n = d.length();
        int p2 = Integer.parseInt(d.substring(0, 2)), p3 = Integer.parseInt(d.substring(0, 3)), p4 = Integer.parseInt(d.substring(0, 4));
        if (d.startsWith("4")) return n == 13 || n == 16 || n == 19;
        if ((p2 >= 51 && p2 <= 55) || (p4 >= 2221 && p4 <= 2720)) return n == 16;
        if (p2 == 34 || p2 == 37) return n == 15;
        if (p4 == 6011 || (p3 >= 644 && p3 <= 649) || p2 == 65) return n >= 16;
        if (p4 >= 3528 && p4 <= 3589) return n >= 16;
        if (p2 == 36 || p2 == 38 || (p3 >= 300 && p3 <= 305)) return n >= 14;
        if (p2 == 62) return n >= 16;
        return (p2 == 50 || (p2 >= 56 && p2 <= 69)) && n >= 12;
    }

    static boolean grouped(String s) {
        return s.matches("\\d{4}([ -]\\d{4}){2,3}([ -]?\\d{1,3})?") || s.matches("\\d{4}[ -]\\d{6}[ -]\\d{4,5}");
    }

    static boolean iban(String raw) {
        String s = raw.replace(" ", "");
        if (s.length() < 15 || s.length() > 34) return false;
        String r = s.substring(4) + s.substring(0, 4);
        int mod = 0;
        for (char c : r.toCharArray()) {
            int v = Character.isDigit(c) ? c - '0' : Character.isLetter(c) ? c - 'A' + 10 : -1;
            if (v < 0) return false;
            mod = (int) ((v > 9 ? mod * 100L + v : mod * 10L + v) % 97);
        }
        return mod == 1;
    }

    /** Whether a match of p lies within maxDist characters of [start, end) in line. */
    static boolean near(Pattern p, String line, int start, int end, int maxDist) {
        Matcher m = p.matcher(line);
        while (m.find()) {
            int d = m.end() <= start ? start - m.end() : m.start() >= end ? m.start() - end : 0;
            if (d > maxDist) continue;
            if (p == CODE_WORDS && NOT_SECRET_CODE.matcher(line.substring(Math.max(0, m.start() - 16), m.start())).find()) continue;
            return true;
        }
        return false;
    }

    static boolean isYear(String d) {
        if (d.length() != 4) return false;
        int y = Integer.parseInt(d);
        return y >= 1950 && y <= 2099;
    }

    // ------------------------------------------------------------------ find

    /**
     * The text as a reader sees it: every script's digits as 0-9, every kind of space and hyphen as the plain one,
     * and nothing invisible in between. from and to say where each character came from.
     */
    private static final class Plain {
        final String text;
        final int[] from, to;

        Plain(String s) {
            StringBuilder b = new StringBuilder(s.length());
            from = new int[s.length()];
            to = new int[s.length()];
            for (int i = 0, n; i < s.length(); i += n) {
                int c = s.codePointAt(i);
                n = Character.charCount(c);
                if (c > 0x7f) {
                    int t = Character.getType(c);
                    if (t == Character.FORMAT) continue;
                    if (t == Character.DECIMAL_DIGIT_NUMBER) c = '0' + Character.digit(c, 10);
                    else if (t == Character.SPACE_SEPARATOR) c = ' ';
                    else if (c == 0x2010 || c == 0x2011 || c == 0x2212) c = '-';
                }
                if (c <= 0x7f) {
                    from[b.length()] = i;
                    to[b.length()] = i + n;
                    b.append((char) c);
                } else for (int k = 0; k < n; k++) {
                    from[b.length()] = i + k;
                    to[b.length()] = i + k + 1;
                    b.append(s.charAt(i + k));
                }
            }
            text = b.toString();
        }
    }

    private static boolean ascii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 0x7f) return false;
        return true;
    }

    /** Secrets in text, by line: non-overlapping, in order. A value is as a reader sees it, in plain digits. */
    public List<Hit> find(String text) {
        if (text == null || text.isEmpty()) return new ArrayList<>();
        if (ascii(text)) return findPlain(text);
        Plain p = new Plain(text);
        List<Hit> hits = new ArrayList<>();
        for (Hit h : findPlain(p.text)) hits.add(new Hit(p.from[h.start], p.to[h.end - 1], h.kind, h.value));
        return hits;
    }

    /** A line's own words: an element's label in a screen listing, the whole line otherwise. */
    private static String words(String line) {
        Matcher m = LISTED.matcher(line);
        return m.find() ? m.group(1) : line;
    }

    /** The number stands alone on its line, and the line before or after it says that it's a code. */
    private static boolean named(String[] lines, int at, int start, int end) {
        String line = lines[at];
        Matcher l = LISTED.matcher(line);
        int from = 0, to = line.length();
        boolean listed = l.find();
        if (listed) {
            if (start < l.start(1) || end > l.end(1)) return false;
            from = l.start(1);
            to = l.end(1);
        }
        if (!ALONE.matcher(line.substring(from, start)).matches() || !ALONE.matcher(line.substring(end, to)).matches()) return false;
        for (int way = -1; way <= 1; way += 2) {
            int i = at + way;
            for (int blank = 0; blank < 2 && i >= 0 && i < lines.length && lines[i].trim().isEmpty(); blank++) i += way;
            if (i < 0 || i >= lines.length) continue;
            String w = words(lines[i]);
            if (listed != LISTED.matcher(lines[i]).find()) continue;
            if (way < 0 ? near(CODE_WORDS, w, w.length(), w.length(), 60) : near(CODE_WORDS, w, 0, 0, 60)) return true;
        }
        return false;
    }

    private List<Hit> findPlain(String text) {
        List<Hit> hits = new ArrayList<>();
        Options o = opts;
        int base = 0;
        String[] lines = text.split("\n", -1);
        for (int at = 0; at < lines.length; at++) {
            String line = lines[at];
            List<Hit> lh = new ArrayList<>();
            if (o.cards) {
                Matcher m = CARD.matcher(line);
                while (m.find()) {
                    String d = digits(m.group());
                    if (d.length() >= 13 && d.length() <= 19 && luhn(d)
                            && (grouped(m.group()) || cardShape(d) || near(CARD_WORDS, line, m.start(), m.end(), 40)))
                        add(lh, new Hit(base + m.start(), base + m.end(), "card", m.group()));
                }
            }
            if (o.banks) {
                Matcher m = IBAN.matcher(line);
                while (m.find()) if (iban(m.group())) add(lh, new Hit(base + m.start(), base + m.end(), "iban", m.group()));
                m = ACCOUNT_NUM.matcher(line);
                while (m.find()) {
                    if (near(ACCOUNT_WORDS, line, m.start(), m.end(), 30))
                        add(lh, new Hit(base + m.start(), base + m.end(), "account", m.group()));
                }
            }
            if (o.ids) {
                Matcher m = SSN.matcher(line);
                while (m.find()) add(lh, new Hit(base + m.start(), base + m.end(), "id", m.group()));
                m = NINE.matcher(line);
                while (m.find()) {
                    String d = digits(m.group());
                    if (d.length() == 9 && near(ID_WORDS, line, m.start(), m.end(), 30))
                        add(lh, new Hit(base + m.start(), base + m.end(), "id", m.group()));
                }
            }
            if (o.codes) {
                Matcher m = CODE_NUM.matcher(line);
                while (m.find()) {
                    String v = m.group(1), d = digits(v);
                    if (SENDER.matcher(line.substring(Math.max(0, m.start(1) - 12), m.start(1))).find()) continue;
                    int dist = isYear(d) ? 8 : 60;
                    if (near(CODE_WORDS, line, m.start(1), m.end(1), dist) || !isYear(d) && named(lines, at, m.start(1), m.end(1)))
                        add(lh, new Hit(base + m.start(1), base + m.end(1), "code", v));
                }
                m = CODE_SPACED.matcher(line);
                while (m.find()) {
                    if (near(CODE_WORDS, line, m.start(1), m.end(1), 60) || named(lines, at, m.start(1), m.end(1)))
                        add(lh, new Hit(base + m.start(1), base + m.end(1), "code", m.group(1)));
                }
                m = CODE_ALNUM.matcher(line);
                while (m.find()) {
                    if (near(CODE_WORDS, line, m.start(1), m.end(1), 60))
                        add(lh, new Hit(base + m.start(1), base + m.end(1), "code", m.group(1)));
                }
            }
            if (o.emails) {
                Matcher m = EMAIL.matcher(line);
                while (m.find()) add(lh, new Hit(base + m.start(), base + m.end(), "email", m.group()));
            }
            if (o.phones) {
                Matcher m = PHONE.matcher(line);
                while (m.find()) {
                    String d = digits(m.group());
                    if (d.length() >= 10 && d.length() <= 15) add(lh, new Hit(base + m.start(), base + m.end(), "phone", m.group()));
                }
            }
            lh.sort((a, b) -> Integer.compare(a.start, b.start));
            hits.addAll(lh);
            base += line.length() + 1;
        }
        return hits;
    }

    /** Adds h unless it overlaps a hit already found (earlier kinds win: card, IBAN, account, ID, code...). */
    private static void add(List<Hit> l, Hit h) {
        for (Hit x : l) if (h.start < x.end && x.start < h.end) return;
        l.add(h);
    }

    // ------------------------------------------------------------------ mask

    /**
     * Masks text: values already in the vault wherever they appear (also a code's digits without
     * its space or dash), then newly found secrets. count[0] grows by the number of values masked.
     */
    public String mask(String text, String source, int[] count) {
        if (text == null || text.isEmpty()) return text;
        String out = text;
        int n = 0;
        for (MaskVault.Entry e : vault.entries()) {
            String ph = "[" + e.id + "]";
            if (out.contains(e.value)) {
                String r = maskRepeats(out, e.value, ph);
                r = r.replaceAll("(?<![\\p{L}\\p{N}])" + Pattern.quote(e.value) + "(?![\\p{L}\\p{N}])", Matcher.quoteReplacement(ph));
                if (!r.equals(out)) n++;
                out = r;
            }
            if (e.kind.equals("code")) {
                String d = digits(e.value);
                if (d.length() >= 4 && !d.equals(e.value) && out.contains(d)) {
                    out = maskRepeats(out, d, ph);
                    out = out.replaceAll("(?<!\\d)" + Pattern.quote(d) + "(?!\\d)", Matcher.quoteReplacement(ph));
                    n++;
                }
                if (d.length() >= 6) { // the same code written out: 4 8 2 9 1 3
                    String r = out.replaceAll("(?<![\\p{L}\\p{N}])" + String.join("[ -]?", d.split("")) + "(?![\\p{L}\\p{N}])", Matcher.quoteReplacement(ph));
                    if (!r.equals(out)) n++;
                    out = r;
                }
            }
        }
        List<Hit> hits = find(out);
        if (!hits.isEmpty()) {
            StringBuilder b = new StringBuilder();
            int pos = 0;
            for (Hit h : hits) {
                boolean[] created = new boolean[1];
                String id = vault.idFor(h.kind, h.value, source, created);
                if (created[0]) bump(h.kind);
                b.append(out, pos, h.start).append('[').append(id).append(']');
                pos = h.end;
                n++;
            }
            b.append(out.substring(pos));
            out = b.toString();
            // A split code ("123-456") can also appear joined elsewhere, such as in a link.
            for (Hit h : hits) {
                if (!h.kind.equals("code")) continue;
                String d = digits(h.value);
                if (d.length() >= 4 && !d.equals(h.value) && out.contains(d))
                    out = out.replaceAll("(?<!\\d)" + Pattern.quote(d) + "(?!\\d)",
                            Matcher.quoteReplacement("[" + vault.idFor(h.kind, h.value, source, null) + "]"));
            }
        }
        if (count != null) count[0] += n;
        return out;
    }

    /**
     * Masks a value typed twice or more in a row with nothing between ("482913482913", when a field
     * got the same code twice), one placeholder per copy, so the doubling stays visible but the
     * value doesn't. A value inside an unrelated longer number ("1482913") is left alone.
     */
    static String maskRepeats(String text, String value, String ph) {
        if (value.isEmpty() || text.indexOf(value) == text.lastIndexOf(value)) return text;
        Matcher m = Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + Pattern.quote(value) + "){2,}(?![\\p{L}\\p{N}])").matcher(text);
        StringBuilder b = new StringBuilder();
        int pos = 0;
        while (m.find()) {
            b.append(text, pos, m.start());
            for (int i = 0; i < m.group().length() / value.length(); i++) b.append(ph);
            pos = m.end();
        }
        return pos == 0 ? text : b.append(text.substring(pos)).toString();
    }

    /** Whether text holds something that would be masked (a found secret or a vault value). */
    public boolean hasSecret(String text) {
        if (text == null || text.isEmpty()) return false;
        for (MaskVault.Entry e : vault.entries())
            if (Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + Pattern.quote(e.value) + ")+(?![\\p{L}\\p{N}])").matcher(text).find()) return true;
        return !find(text).isEmpty();
    }

    // ------------------------------------------------------------------ counts

    private synchronized void bump(String kind) {
        String d = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
        if (!d.equals(day)) {
            today.clear();
            day = d;
        }
        today.merge(kind, 1, Integer::sum);
    }

    /** "3 codes, 1 card" masked today (distinct values). */
    public synchronized String todaySummary() {
        String d = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
        if (!d.equals(day) || today.isEmpty()) return "nothing yet";
        List<String> parts = new ArrayList<>();
        Map<String, String> plural = new HashMap<>();
        plural.put("code", "codes");
        plural.put("card", "card numbers");
        plural.put("iban", "IBANs");
        plural.put("account", "account numbers");
        plural.put("id", "ID numbers");
        plural.put("email", "email addresses");
        plural.put("phone", "phone numbers");
        for (Map.Entry<String, Integer> e : today.entrySet())
            parts.add(e.getValue() + " " + (e.getValue() == 1 ? (e.getKey().equals("card") ? "card number" : e.getKey().equals("iban") ? "IBAN"
                    : e.getKey().equals("account") ? "account number" : e.getKey().equals("id") ? "ID number"
                    : e.getKey().equals("email") ? "email address" : e.getKey().equals("phone") ? "phone number" : e.getKey())
                    : plural.getOrDefault(e.getKey(), e.getKey() + "s")));
        return String.join(", ", parts);
    }
}
