package app.latestfirst;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Trial of two checks that do not depend on known advert wording. It only records what it
 * WOULD hide; nothing is hidden or posted. The list is in the app, kept 14 days, on the phone only.
 * 1. Company texts (-S / -T) in which {@link FactCheck} finds no real fact.
 * 2. Moneycontrol / ET messages with no news, from the third time the same one arrives in 3 days.
 */
final class Trial {
    private static final int MAX_LOG = 300, MAX_SEEN = 1500;
    private static final long KEEP_MS = 14L * 24 * 60 * 60_000L;
    private static final Pattern SERVICE_CODE = Pattern.compile("^[A-Z]{2}-[A-Z0-9]{2,9}-[ST]$");
    private static final Pattern ANY_CODE = Pattern.compile("^[A-Z]{2}-[A-Z0-9]{2,9}(-[PG])?$");

    static final class Item {
        String pkg, title, text, why;
        long time;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("lf_trial", Context.MODE_PRIVATE);
    }

    /** Called for a notification the real filter is about to show. */
    static void look(Context c, SpamRules.Kind kind, String pkg, String title, List<String> texts,
                     boolean group, boolean replied, boolean newContent) {
        if (group || replied) return;
        if (kind == SpamRules.Kind.SMS) texts(c, pkg, title.trim(), texts);
        else if (kind == SpamRules.Kind.PUBLISHER && newContent) repeat(c, pkg, title, String.join("\n", texts).trim());
    }

    private static void texts(Context c, String pkg, String sender, List<String> texts) {
        // Which kind of sender the notification shows: only -S and -T codes can be judged.
        String type = SERVICE_CODE.matcher(sender).matches() ? "judged"
                : ANY_CODE.matcher(sender).matches() ? "othercode"
                : SpamRules.isPhoneNumber(sender) ? "phone" : "name";
        for (String m : texts) {
            if (m.trim().isEmpty() || !firstSight(c, pkg + "|" + sender + "|" + m)) continue;
            count(c, type);
            if (!type.equals("judged")) continue;
            String fact = FactCheck.fact(m);
            Dbg.d("LatestFirst", "trial text: " + (fact == null ? "would hide" : "keep (" + fact + ")"));
            if (fact == null) add(c, pkg, sender, m, "no real fact found");
        }
    }

    private static void repeat(Context c, String pkg, String title, String body) {
        if (!SpamRules.noNews(title, body)) return;
        int times = Spam.sightings(prefs(c), "r|" + pkg + "|" + SpamRules.template(title, body), true);
        if (times < 3) return;
        Dbg.d("LatestFirst", "trial repeat: would hide " + pkg + " (" + times + " times)");
        add(c, pkg, title, body, "no news, " + times + " times in 3 days");
    }

    private static boolean firstSight(Context c, String what) {
        String h = what.length() + ":" + what.hashCode();
        try {
            JSONArray seen = new JSONArray(prefs(c).getString("seen", "[]"));
            for (int i = 0; i < seen.length(); i++) if (h.equals(seen.optString(i))) return false;
            seen.put(h);
            while (seen.length() > MAX_SEEN) seen.remove(0);
            prefs(c).edit().putString("seen", seen.toString()).apply();
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static void count(Context c, String type) {
        prefs(c).edit().putInt("n_" + type, number(c, type) + 1).apply();
    }

    /** How many message texts of one sender type were seen: judged, othercode, phone or name. */
    static int number(Context c, String type) {
        return prefs(c).getInt("n_" + type, 0);
    }

    private static void add(Context c, String pkg, String title, String text, String why) {
        List<Item> list = log(c);
        // The same message again replaces its earlier line.
        list.removeIf(x -> x.pkg.equals(pkg) && x.title.equals(title) && x.text.equals(text));
        Item it = new Item();
        it.time = System.currentTimeMillis();
        it.pkg = pkg;
        it.title = title;
        it.text = text.length() > 600 ? text.substring(0, 600) : text;
        it.why = why;
        list.add(0, it);
        JSONArray a = new JSONArray();
        for (int i = 0; i < list.size() && i < MAX_LOG; i++) {
            Item x = list.get(i);
            try {
                a.put(new JSONObject().put("t", x.time).put("pkg", x.pkg).put("title", x.title)
                        .put("text", x.text).put("why", x.why));
            } catch (Exception ignored) {
            }
        }
        prefs(c).edit().putString("log", a.toString()).apply();
    }

    static List<Item> log(Context c) {
        List<Item> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("log", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item it = new Item();
                it.time = o.optLong("t");
                it.pkg = o.optString("pkg");
                it.title = o.optString("title");
                it.text = o.optString("text");
                it.why = o.optString("why");
                if (now - it.time < KEEP_MS) out.add(it);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Test hook: forget one app's trial lines (the test apps). */
    static void forgetPkg(Context c, String pkg) {
        if (pkg == null) return;
        List<Item> list = log(c);
        JSONArray a = new JSONArray();
        for (Item x : list) {
            if (pkg.equals(x.pkg)) continue;
            try {
                a.put(new JSONObject().put("t", x.time).put("pkg", x.pkg).put("title", x.title)
                        .put("text", x.text).put("why", x.why));
            } catch (Exception ignored) {
            }
        }
        SharedPreferences.Editor e = prefs(c).edit().putString("log", a.toString());
        try {
            JSONObject all = new JSONObject(prefs(c).getString("tmpl", "{}"));
            List<String> keys = new ArrayList<>();
            for (Iterator<String> it = all.keys(); it.hasNext(); ) keys.add(it.next());
            for (String k : keys) if (k.startsWith("r|" + pkg + "|")) all.remove(k);
            e.putString("tmpl", all.toString());
        } catch (Exception ignored) {
        }
        e.apply();
    }

    /** Counts only: safe to put in the log. */
    static String report(Context c) {
        return "trial: texts judged " + number(c, "judged") + ", other codes " + number(c, "othercode")
                + ", named senders " + number(c, "name") + ", phone senders " + number(c, "phone")
                + ", would hide " + log(c).size();
    }
}
