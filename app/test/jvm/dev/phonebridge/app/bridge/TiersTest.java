package dev.phonebridge.app.bridge;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Fails if a tool of the full app can leak into Thumbwire Lite (the Google Play build), or if the
 * full app holds any tool back. Checks the tool map against tools.json, what tools/list offers in
 * each build, which calls are let through, the Lite instructions and descriptions, and the Lite manifest.
 * Run: app/test/jvm/run.sh (it says what it needs). Runs from app/.
 */
public class TiersTest {
    /** The Lite split decided on Dec 23, 2026. Changing it means changing this line on purpose. */
    static final Set<String> LITE = new TreeSet<>(Arrays.asList("phone_status", "notifications", "media", "open_app", "list_apps", "phone_data"));

    /** The only permissions Thumbwire Lite may ask for. Adding one means deciding Google Play is fine with it. */
    static final Set<String> LITE_PERMISSIONS = new TreeSet<>(Arrays.asList(
            "android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.ACCESS_WIFI_STATE",
            "android.permission.FOREGROUND_SERVICE", "android.permission.POST_NOTIFICATIONS", "android.permission.SYSTEM_ALERT_WINDOW", "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.WAKE_LOCK", "android.permission.READ_CONTACTS"));

    static int fails = 0, passes = 0;

    static void check(boolean ok, String what) {
        if (ok) passes++;
        else { fails++; System.out.println("FAIL " + what); }
    }

    public static void main(String[] args) throws Exception {
        JSONObject d = new JSONObject(new String(Files.readAllBytes(new File("assets/tools.json").toPath()), StandardCharsets.UTF_8));
        JSONArray specs = d.getJSONArray("tools");
        Set<String> all = new TreeSet<>(Tiers.names(specs));
        Set<String> fullTools = new TreeSet<>(all);
        fullTools.removeAll(LITE);

        // 1. One map, covering every tool, and the Lite set is the decided one.
        check(all.equals(Tiers.TIER.keySet()), "Tiers.TIER lists exactly the tools in tools.json; tools.json " + all + " vs map " + Tiers.TIER.keySet());
        Set<String> liteInMap = new TreeSet<>();
        for (String t : Tiers.TIER.keySet()) if (Tiers.tierOf(t) == Tiers.Tier.LITE) liteInMap.add(t);
        check(liteInMap.equals(LITE), "the Lite tools are " + LITE + ", map says " + liteInMap);
        check(Tiers.tierOf("some_new_tool") == Tiers.Tier.FULL, "a tool missing from the map is for the full app only");

        // 2. tools/list in Lite: Lite tools only, Lite values only, Lite descriptions.
        JSONArray lite = Tiers.listing(specs, false), full = Tiers.listing(specs, true);
        check(Tiers.names(lite).equals(LITE), "in Lite, tools/list offers exactly the Lite tools; got " + Tiers.names(lite));
        check(Tiers.names(full).equals(all), "in the full app, tools/list offers every tool");
        check(!lite.toString().contains("lite_description") && !full.toString().contains("lite_description"), "lite_description never goes out");
        for (int i = 0; i < specs.length(); i++) {
            JSONObject s = specs.getJSONObject(i);
            if (LITE.contains(s.getString("name")))
                check(s.has("lite_description"), s.getString("name") + " has a lite_description (its full one describes tools Lite lacks)");
        }
        check(enumOf(lite, "notifications", "action").equals(new TreeSet<>(Arrays.asList("list", "new", "history", "open", "dismiss", "reply", "press", "snooze"))),
                "notifications in Lite: no open_shade; got " + enumOf(lite, "notifications", "action"));
        check(enumOf(lite, "phone_data", "kind").equals(new TreeSet<>(Arrays.asList("contacts"))), "phone_data in Lite: contacts only");
        check(enumOf(full, "notifications", "action").contains("open_shade") && enumOf(full, "phone_data", "kind").contains("sms"),
                "in the full app, the full enums stay");

        // 3. Nothing Claude reads in Lite names or offers a tool Lite lacks.
        List<String> texts = new ArrayList<>();
        texts.add(lite.toString());
        texts.add(d.getString("instructions_lite"));
        check(!texts.get(1).contains("{"), "nothing left to fill in");
        check(texts.get(1).contains("the full version of Thumbwire (see thumbwire.com)"), "Lite says what needs the full version");
        for (String text : texts) {
            for (String t : fullTools)
                if (t.contains("_") || Arrays.asList("tap", "swipe", "scroll", "unlock", "clipboard").contains(t))
                    check(!Pattern.compile("\\b" + t + "\\b").matcher(text).find(), "Lite text doesn't mention the full app's tool " + t);
            check(!text.contains("full control"), "Lite text doesn't claim full control");
        }

        // 4. Thumbwire Lite itself names the full version and the site, with no offer or link.
        String liteBuildText = texts.get(1);
        for (String t : all) liteBuildText += "\n" + Tiers.refusal(t);
        check(!liteBuildText.contains("Plus"), "the Lite build sells nothing");
        check(!liteBuildText.contains("http") && !liteBuildText.contains("download"), "the Lite build carries no download link");

        // 5. Calls: in Lite only Lite calls run; in the full app everything does.
        for (String t : fullTools) {
            check(!Tiers.allowed(t, new JSONObject(), false), t + " is refused in Lite");
            check(Tiers.allowed(t, new JSONObject(), true), t + " runs in the full app");
        }
        check(!Tiers.allowed("no_such_tool", new JSONObject(), false), "an unknown tool is refused in Lite");
        check(Tiers.allowed("notifications", new JSONObject(), false), "notifications with no action (list) runs in Lite");
        for (String a : new String[]{"list", "new", "history", "open", "dismiss", "reply", "press", "snooze"})
            check(Tiers.allowed("notifications", new JSONObject().put("action", a), false), "notifications " + a + " runs in Lite");
        check(!Tiers.allowed("notifications", new JSONObject().put("action", "open_shade"), false), "notifications open_shade is refused in Lite");
        check(!Tiers.allowed("notifications", new JSONObject().put("action", 3), false), "a notifications action that isn't text is refused");
        check(Tiers.allowed("phone_data", new JSONObject().put("kind", "contacts"), false), "phone_data contacts runs in Lite");
        for (String k : new String[]{"sms", "calls", "calendar", "Contacts", ""})
            check(!Tiers.allowed("phone_data", new JSONObject().put("kind", k), false), "phone_data kind=" + k + " is refused in Lite");
        check(!Tiers.allowed("phone_data", new JSONObject(), false), "phone_data with no kind is refused in Lite");
        for (String t : new String[]{"phone_status", "media", "open_app", "list_apps"})
            check(Tiers.allowed(t, new JSONObject(), false), t + " runs in Lite");

        // 6. Which build it is decides the tools, and nothing else does: no plan, no price.
        check(new Flavor(true).lite, "the Lite build has the Lite tools");
        check(!new Flavor(false).lite, "the full app has every tool");
        for (String text : new String[]{specs.toString(), d.getString("instructions"), d.getString("instructions_lite")})
            check(!Pattern.compile("Thumbwire Plus|\\$\\d|subscri|upgrade", Pattern.CASE_INSENSITIVE).matcher(text).find(), "no plan or price in what Claude reads");

        // 7. The Lite manifest: no accessibility service, only allowed permissions, marked lite.
        Document lm = xml("AndroidManifest.lite.xml"), fm = xml("AndroidManifest.xml");
        Set<String> perms = attrs(lm, "uses-permission", "android:name");
        check(LITE_PERMISSIONS.containsAll(perms), "Lite asks only for allowed permissions; extra: " + minus(perms, LITE_PERMISSIONS));
        check(!attrs(lm, "service", "android:permission").contains("android.permission.BIND_ACCESSIBILITY_SERVICE"),
                "Lite declares no accessibility service");
        check(!lm.getDocumentElement().getTextContent().contains("AccessibilityService") && !serialize(lm).contains("accessibilityservice"),
                "Lite has no accessibility intent filter or meta-data");
        check(attrs(lm, "service", "android:name").equals(new TreeSet<>(Arrays.asList(".BridgeService", ".a11y.NotifListener"))),
                "Lite's services are BridgeService and the notification listener only; got " + attrs(lm, "service", "android:name"));
        check("lite".equals(metaData(lm, Flavor.FLAVOR_KEY)), "Lite is marked thumbwire.flavor=lite");
        check(metaData(fm, Flavor.FLAVOR_KEY) == null, "the full app isn't marked lite");
        check(attrs(lm, "category", "android:name").contains("android.intent.category.LAUNCHER")
                && lm.getElementsByTagName("queries").getLength() == 1, "Lite finds launchable apps through <queries>");
        check("Thumbwire Lite".equals(lm.getElementsByTagName("application").item(0).getAttributes().getNamedItem("android:label").getNodeValue()),
                "Lite is named Thumbwire Lite on the phone, so it can't be mistaken for the full app");
        for (String tag : new String[]{"activity", "service", "receiver"})
            check(attrs(fm, tag, "android:name").containsAll(attrs(lm, tag, "android:name")), "every Lite " + tag + " exists in the full app");

        System.out.println(fails == 0 ? "ALL PASS (" + passes + " checks)" : fails + " FAILED, " + passes + " passed");
        if (fails > 0) System.exit(1);
    }

    static Set<String> enumOf(JSONArray listing, String tool, String prop) throws Exception {
        for (int i = 0; i < listing.length(); i++) {
            JSONObject s = listing.getJSONObject(i);
            if (!s.getString("name").equals(tool)) continue;
            JSONArray e = s.getJSONObject("inputSchema").getJSONObject("properties").getJSONObject(prop).getJSONArray("enum");
            Set<String> out = new TreeSet<>();
            for (int k = 0; k < e.length(); k++) out.add(e.getString(k));
            return out;
        }
        return new TreeSet<>();
    }

    static Document xml(String path) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        return f.newDocumentBuilder().parse(new File(path));
    }

    static Set<String> attrs(Document doc, String tag, String attr) {
        Set<String> out = new TreeSet<>();
        NodeList l = doc.getElementsByTagName(tag);
        for (int i = 0; i < l.getLength(); i++) {
            String v = ((Element) l.item(i)).getAttribute(attr);
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    static String metaData(Document doc, String name) {
        NodeList l = doc.getElementsByTagName("meta-data");
        for (int i = 0; i < l.getLength(); i++) {
            Element e = (Element) l.item(i);
            if (e.getAttribute("android:name").equals(name)) return e.getAttribute("android:value");
        }
        return null;
    }

    static String serialize(Document doc) {
        StringBuilder sb = new StringBuilder();
        NodeList l = doc.getElementsByTagName("*");
        for (int i = 0; i < l.getLength(); i++) {
            Element e = (Element) l.item(i);
            sb.append(e.getTagName());
            for (int k = 0; k < e.getAttributes().getLength(); k++) sb.append(' ').append(e.getAttributes().item(k).getNodeValue());
            sb.append('\n');
        }
        return sb.toString();
    }

    static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> s = new HashSet<>(a);
        s.removeAll(b);
        return s;
    }
}
