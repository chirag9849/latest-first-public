package app.latestfirst;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Spam filter: promos, subscription pushes and scam messages are not shown as cards. Each one
 * goes into the hidden list inside the app ("See hidden spam"), where "Not spam" brings it back
 * and never skips that sender/text again. Nothing about it appears in the shade.
 * The "Spam" button marks one by hand: later ones like it are hidden too ({@link SpamMarks}).
 */
final class Spam {
    private static final int MAX_LOG = 150;
    private static final int MAX_MARKS = 200;
    private static final String MARKED = "you marked it as spam", LIKE_MARKED = "like one you marked as spam";
    private static final long KEEP_MS = 7L * 24 * 60 * 60_000L;

    private static final Set<String> SMS_APPS = new HashSet<>(Arrays.asList(
            "com.google.android.apps.messaging", "com.android.mms", "com.oneplus.mms",
            "com.samsung.android.messaging", "com.truecaller"));
    /** Never filtered: email (shortlists, deadlines), your own alerts, calendars, tasks, clocks. */
    private static final Set<String> NEVER_APPS = new HashSet<>(Arrays.asList(
            "com.microsoft.office.outlook", "com.google.android.gm", "io.heckel.ntfy",
            "com.google.android.calendar", "com.google.android.apps.tasks", "com.google.android.keep",
            "com.brainrot.android", "com.microsoft.teams", "us.zoom.videomeetings",
            "com.google.android.apps.meetings"));

    static final class Entry {
        String id, pkg, title, text, reason, allowKey;
        long time;
        /** When it was hidden (an old notification moved to Spam keeps its own time above). */
        long added = System.currentTimeMillis();
        boolean newContent = true;
        /** From a chat or a text: what is already on that sender's card stays there. */
        boolean chat;
        /** Only messages hidden before, sent again: removed again, not listed again. */
        boolean resent;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("lf_spam", Context.MODE_PRIVATE);
    }

    static boolean on(Context c) {
        return prefs(c).getBoolean("on", true);
    }

    static void setOn(Context c, boolean v) {
        prefs(c).edit().putBoolean("on", v).apply();
    }

    // ---------------------------------------------------------------- the check

    /** Content last judged per notification key: an app re-sending the same thing isn't a new sighting. */
    private static final HashMap<String, Integer> lastHash = new HashMap<>();
    /** Tap targets of skipped notifications (lost when the app restarts: then the app itself opens). */
    private static final HashMap<String, PendingIntent> intents = new HashMap<>();

    /** Result of {@link #check}: null = show it. */
    static Entry check(Context ctx, Store store, StatusBarNotification sbn, boolean chatLike, String convKey) {
        if (!on(ctx)) return null;
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        Bundle ex = n.extras;
        SpamRules.Kind kind;
        if (NEVER_APPS.contains(pkg) || Notification.CATEGORY_EMAIL.equals(n.category)) kind = SpamRules.Kind.NEVER;
        else if (SMS_APPS.contains(pkg)) kind = SpamRules.Kind.SMS;
        else if (chatLike || store.isChatApp(pkg)) kind = SpamRules.Kind.CHAT;
        else kind = SpamRules.appKind(pkg);
        if (kind == SpamRules.Kind.NEVER) {
            if (Notification.CATEGORY_EMAIL.equals(n.category)) noteEmail(ctx, pkg);
            return null;
        }

        CharSequence ct = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        CharSequence tt = ex.getCharSequence(Notification.EXTRA_TITLE);
        String title = String.valueOf(ct != null ? ct : tt != null ? tt : "");
        // A chat or text sender already on a card: only what is new since then gets judged, and
        // only an advertisement among it is hidden.
        boolean chat = !SpamRules.isApp(kind);
        Store.Conv conv = chat ? store.convs.get(convKey) : null;
        boolean onCard = conv != null && !conv.msgs.isEmpty();
        long seenUpTo = 0;
        boolean replied = false;
        if (onCard) for (Store.Msg m : conv.msgs) {
            seenUpTo = Math.max(seenUpTo, m.time);
            if (m.mine) replied = true;
        }
        List<String> texts = new ArrayList<>();
        // Chat messages only: how the card knows each one, and whether it was hidden before.
        List<String> ids = new ArrayList<>();
        List<Boolean> hidden = new ArrayList<>();
        // What his marks are compared with: chat messages he has not already dealt with.
        List<String> unseen = new ArrayList<>();
        Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0) {
            for (int i = Math.max(0, msgs.length - 6); i < msgs.length; i++) {
                if (!(msgs[i] instanceof Bundle)) continue;
                Bundle b = (Bundle) msgs[i];
                boolean mine = b.getCharSequence("sender") == null && b.getParcelable("sender_person") == null;
                if (mine) { replied = true; continue; }
                CharSequence t = b.getCharSequence("text");
                if (t != null && (!onCard || b.getLong("time") > seenUpTo)) {
                    texts.add(t.toString());
                    ids.add(messageId(convKey, b, t));
                    hidden.add(store.isHidden(ids.get(ids.size() - 1)));
                    if (!store.isCleared(ids.get(ids.size() - 1))) unseen.add(t.toString());
                }
            }
            Parcelable[] hist = ex.getParcelableArray(Notification.EXTRA_HISTORIC_MESSAGES);
            if (hist != null) for (Parcelable p : hist) {
                if (p instanceof Bundle && ((Bundle) p).getCharSequence("sender") == null
                        && ((Bundle) p).getParcelable("sender_person") == null) replied = true;
            }
        } else {
            CharSequence t = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (TextUtils.isEmpty(t)) t = ex.getCharSequence(Notification.EXTRA_TEXT);
            CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) t = TextUtils.join("\n", lines);
            if (t != null) texts.add(t.toString());
            // Several texts in one notification: each line has to match by itself.
            if (chat && lines != null) for (CharSequence line : lines) unseen.add(String.valueOf(line));
            if (unseen.isEmpty() && t != null) unseen.add(t.toString().trim());
        }
        if (onCard && texts.isEmpty()) return null;
        boolean resent = false;
        if (hidden.contains(true)) {
            List<String> rest = SpamRules.unhidden(texts, hidden);
            resent = rest.isEmpty();
            if (!resent) texts = rest;
        }
        String body = TextUtils.join("\n", texts).trim();
        boolean group = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false);

        String allowKey = SpamRules.isApp(kind)
                ? "t|" + pkg + "|" + SpamRules.template(title, body)
                : "c|" + pkg + "|" + title;
        if (allowed(ctx, allowKey) || allowed(ctx, "c|" + pkg + "|" + title)) return null;

        SpamRules.Verdict v = chat ? SpamRules.judgeChat(kind, title, texts, group, replied, onCard)
                : SpamRules.judge(kind, title, body, group, replied);
        // What he marked as spam himself. A titled conversation counts as a group, as it does on the card.
        boolean marked = !group && !replied && !ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, msgs != null && ct != null)
                && SpamMarks.all(marks(ctx), pkg, chat, title, unseen);
        String reason = marked ? LIKE_MARKED : resent && !group && !replied ? "hidden before" : v.reason;
        int h = (title + "\n" + body).hashCode();
        Integer prev = lastHash.put(sbn.getKey(), h);
        if (lastHash.size() > 300) lastHash.clear();
        boolean newContent = prev == null || prev != h;
        // The same selling text over and over ("₹1 for 30 days", then "₹49 for 3 months"...): from
        // the third time in 3 days, even a milder one counts.
        if (reason == null && SpamRules.isApp(kind) && v.score >= 3 && newContent) {
            int seen = sightings(prefs(ctx), allowKey, true);
            if (seen >= 3) reason = "repeated promo (" + seen + "× in 3 days)";
        } else if (reason != null && SpamRules.isApp(kind) && newContent) {
            sightings(prefs(ctx), allowKey, true);
        }
        if (v.score >= 2) Dbg.d("LatestFirst", "spam? " + pkg + " score " + v.score + (reason != null ? " SKIP " + reason : " keep") + ": " + Dbg.name(title));
        if (reason == null) {
            try {
                Trial.look(ctx, kind, pkg, title, texts, group, replied, newContent);
            } catch (RuntimeException failed) {
                Dbg.e("LatestFirst", "trial failed", failed);   // the trial never changes what shows
            }
            return null;
        }

        Entry e = new Entry();
        e.time = System.currentTimeMillis();
        e.id = Long.toString(e.time, 36) + Integer.toHexString(h & 0xfff);
        e.pkg = pkg;
        e.title = title;
        e.text = body;
        e.reason = reason;
        e.allowKey = allowKey;
        e.chat = chat;
        e.resent = resent;
        if (n.contentIntent != null) intents.put(e.id, n.contentIntent);
        e.newContent = newContent;
        for (String id : ids) store.markHidden(id);
        return e;
    }

    /**
     * A Moneycontrol or ET notice whose text Android hid as "sensitive":
     * these apps send no real codes, and ET's "Profit Booked..." trade pushes arrive this way. Returns
     * its spam entry, or null to leave it with the phone. "Not spam" on one allows all of that app's.
     */
    static Entry hiddenByAndroid(Context ctx, StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (!on(ctx) || SpamRules.appKind(pkg) != SpamRules.Kind.PUBLISHER) return null;
        String allowKey = "t|" + pkg + "|hidden by Android";
        if (allowed(ctx, allowKey)) return null;
        Notification n = sbn.getNotification();
        CharSequence tt = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        Entry e = new Entry();
        e.time = System.currentTimeMillis();
        e.id = Long.toString(e.time, 36) + Integer.toHexString(sbn.getKey().hashCode() & 0xfff);
        e.pkg = pkg;
        e.title = tt == null ? "" : tt.toString();
        e.text = "(text hidden by Android)";
        e.reason = "text hidden by Android";
        e.allowKey = allowKey;
        Integer prev = lastHash.put(sbn.getKey(), e.title.hashCode());
        e.newContent = prev == null || prev != e.title.hashCode();
        if (n.contentIntent != null) intents.put(e.id, n.contentIntent);
        return e;
    }

    /** The same id MirrorService.absorb() gives a chat message: the two must stay alike. */
    private static String messageId(String convKey, Bundle b, CharSequence text) {
        CharSequence sender = b.getCharSequence("sender");
        Parcelable person = b.getParcelable("sender_person");
        if (sender == null && person instanceof android.app.Person) sender = ((android.app.Person) person).getName();
        return "m|" + convKey + "|" + b.getLong("time") + "|" + sender + "|" + text.toString().hashCode();
    }

    /** Counts this template's sightings in the last 3 days (adding one now if asked). */
    static int sightings(SharedPreferences store, String key, boolean add) {
        long now = System.currentTimeMillis();
        try {
            JSONObject all = new JSONObject(store.getString("tmpl", "{}"));
            JSONArray times = all.optJSONArray(key);
            JSONArray kept = new JSONArray();
            long last = 0;
            if (times != null) for (int i = 0; i < times.length(); i++) {
                long t = times.optLong(i);
                if (now - t < 3L * 24 * 60 * 60_000L) { kept.put(t); last = Math.max(last, t); }
            }
            if (add && now - last > 10 * 60_000L) kept.put(now);
            all.put(key, kept);
            if (all.length() > 300) {
                // Drop the oldest-used half.
                List<String> keys = new ArrayList<>();
                for (Iterator<String> it = all.keys(); it.hasNext(); ) keys.add(it.next());
                for (int i = 0; i < keys.size() / 2; i++) all.remove(keys.get(i));
            }
            store.edit().putString("tmpl", all.toString()).apply();
            return kept.length();
        } catch (Exception ex) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- marked by him

    /** An app that sends email: never filtered, so its cards must not offer the button either. */
    private static void noteEmail(Context ctx, String pkg) {
        Set<String> s = prefs(ctx).getStringSet("email_apps", java.util.Collections.emptySet());
        if (NEVER_APPS.contains(pkg) || s.contains(pkg)) return;
        Set<String> all = new HashSet<>(s);
        all.add(pkg);
        prefs(ctx).edit().putStringSet("email_apps", all).apply();
    }

    /** Whether he may mark this one as spam. */
    static boolean canMark(Context ctx, String pkg, boolean chat, boolean group, boolean replied) {
        return on(ctx) && !group && !replied && !NEVER_APPS.contains(pkg) && !Store.isSystemApp(pkg)
                && !prefs(ctx).getStringSet("email_apps", java.util.Collections.emptySet()).contains(pkg);
    }

    /** Whether the card gets the button: WhatsApp-like chats only have it in the search list. */
    static boolean cardButton(Context ctx, String pkg, boolean chat, boolean group, boolean replied) {
        return canMark(ctx, pkg, chat, group, replied) && (!chat || SMS_APPS.contains(pkg));
    }

    /** The "Spam" button: remembers the mark, hides this message and returns the line to show him. */
    static String mark(Context ctx, String pkg, String title, String text, long time, boolean chat, String msgId) {
        Store store = Store.get(ctx);
        if (title == null) title = "";
        text = text == null ? "" : text.trim();
        boolean bySender = chat || SMS_APPS.contains(pkg) || store.isChatApp(pkg);

        Entry e = new Entry();
        e.time = time;
        e.id = Long.toString(System.currentTimeMillis(), 36) + Integer.toHexString((title + "\n" + text).hashCode() & 0xfff);
        e.pkg = pkg;
        e.title = title;
        e.text = text;
        e.reason = MARKED;
        e.allowKey = bySender ? "c|" + pkg + "|" + title : "t|" + pkg + "|" + SpamRules.template(title, text);
        e.chat = bySender;
        // Where "Open" leads, taken before the message leaves its card.
        for (Store.Conv c : store.convs.values()) {
            for (Store.Msg m : c.msgs) {
                if (c.pkg.equals(pkg) && m.id.equals(msgId) && c.contentIntent != null) intents.put(e.id, c.contentIntent);
            }
        }

        String whyNot = SpamMarks.whyNotLearn(bySender, title, text);
        if (whyNot == null) {
            List<SpamMarks.Mark> marks = marks(ctx);
            String t = title, x = text;
            marks.removeIf(m -> m.pkg.equals(pkg) && m.title.equals(t) && m.text.equals(x));
            marks.add(new SpamMarks.Mark(pkg, title, text.substring(0, Cut.end(text, SpamMarks.KEEP_CHARS)), bySender));
            saveMarks(ctx, marks);
            // An earlier "Not spam" must not let it through again.
            Set<String> s = new HashSet<>(prefs(ctx).getStringSet("allow", java.util.Collections.emptySet()));
            s.remove("t|" + pkg + "|" + SpamRules.template(title, text));
            s.remove("c|" + pkg + "|" + title);
            prefs(ctx).edit().putStringSet("allow", s).apply();
        }
        record(ctx, e);
        if (msgId != null) {
            History.remove(ctx, msgId, time);
            if (chat) store.markHidden(msgId);
            Poster.clearMessage(ctx, pkg, msgId);
        }
        if (whyNot != null) return "Hidden this one only. Similar ones will keep showing because " + whyNot + ".";
        String from = bySender && !title.isEmpty() ? title : Poster.label(ctx, pkg).toString();
        return "Hidden. Similar ones from " + from + " will be hidden too. Undo: See hidden spam.";
    }

    private static List<SpamMarks.Mark> marks(Context c) {
        List<SpamMarks.Mark> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("marks", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new SpamMarks.Mark(o.optString("pkg"), o.optString("title"), o.optString("text"), o.optBoolean("sender")));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** The newest ones, oldest first. */
    private static void saveMarks(Context c, List<SpamMarks.Mark> marks) {
        JSONArray a = new JSONArray();
        for (int i = Math.max(0, marks.size() - MAX_MARKS); i < marks.size(); i++) {
            SpamMarks.Mark m = marks.get(i);
            try {
                a.put(new JSONObject().put("pkg", m.pkg).put("title", m.title).put("text", m.text).put("sender", m.bySender));
            } catch (Exception ignored) {
            }
        }
        prefs(c).edit().putString("marks", a.toString()).apply();
    }

    // ---------------------------------------------------------------- log + allow list

    static boolean allowed(Context c, String key) {
        return prefs(c).getStringSet("allow", java.util.Collections.emptySet()).contains(key);
    }

    static void allow(Context c, String key) {
        Set<String> s = new HashSet<>(prefs(c).getStringSet("allow", java.util.Collections.emptySet()));
        s.add(key);
        prefs(c).edit().putStringSet("allow", s).apply();
    }

    static List<Entry> log(Context c) {
        List<Entry> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("log", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.id = o.optString("id");
                e.time = o.optLong("t");
                e.pkg = o.optString("pkg");
                e.title = o.optString("title");
                e.text = o.optString("text");
                e.reason = o.optString("why");
                e.allowKey = o.optString("allow");
                e.added = o.optLong("a", e.time);
                if (now - e.added < KEEP_MS) out.add(e);
            }
        } catch (Exception ignored) {
        }
        out.sort((x, y) -> Long.compare(y.time, x.time));
        return out;
    }

    private static void saveLog(Context c, List<Entry> list) {
        JSONArray a = new JSONArray();
        for (int i = 0; i < list.size() && i < MAX_LOG; i++) {
            Entry e = list.get(i);
            try {
                a.put(new JSONObject().put("id", e.id).put("t", e.time).put("pkg", e.pkg).put("title", e.title)
                        .put("text", e.text.length() > 600 ? e.text.substring(0, Cut.end(e.text, 600)) : e.text)
                        .put("why", e.reason).put("allow", e.allowKey).put("a", e.added));
            } catch (Exception ignored) {
            }
        }
        prefs(c).edit().putString("log", a.toString()).apply();
    }

    /** Adds a skipped notification (a re-send of the same one replaces its earlier entry). */
    static void record(Context c, Entry e) {
        if (e.resent) return;
        List<Entry> list = log(c);
        for (Iterator<Entry> it = list.iterator(); it.hasNext(); ) {
            Entry o = it.next();
            if (o.pkg.equals(e.pkg) && o.title.equals(e.title) && o.text.equals(e.text)) {
                if (!e.newContent) { e.id = o.id; e.time = o.time; e.added = o.added; }
                it.remove();
            }
        }
        list.add(0, e);
        saveLog(c, list);
        Dbg.d("LatestFirst", "spam skipped " + e.pkg + ": " + e.reason + " | " + Dbg.name(e.title));
    }

    static void remove(Context c, String id) {
        List<Entry> list = log(c);
        list.removeIf(x -> x.id.equals(id));
        saveLog(c, list);
        intents.remove(id);
    }

    /**
     * One plain (non-chat) notification already on a card, judged by the same rules as new ones.
     * Returns its spam entry (not yet recorded), or null to leave it.
     */
    static Entry judgeExisting(Context ctx, String pkg, String title, String text, long time) {
        if (!on(ctx) || NEVER_APPS.contains(pkg) || SMS_APPS.contains(pkg)) return null;
        String allowKey = "t|" + pkg + "|" + SpamRules.template(title, text);
        if (allowed(ctx, allowKey) || allowed(ctx, "c|" + pkg + "|" + title)) return null;
        SpamRules.Verdict v = SpamRules.judge(SpamRules.appKind(pkg), title, text, false, false);
        String reason = SpamMarks.all(marks(ctx), pkg, false, title, java.util.Collections.singletonList(text))
                ? LIKE_MARKED : v.reason;
        if (reason == null) return null;
        Entry e = new Entry();
        e.time = time;
        e.id = Long.toString(time, 36) + Integer.toHexString((title + "\n" + text).hashCode() & 0xfff);
        e.pkg = pkg;
        e.title = title;
        e.text = text;
        e.reason = reason;
        e.allowKey = allowKey;
        return e;
    }

    /** Test hook: forget one app's spam entries, allow-list lines and repeat counts (e.g. the test apps). */
    static void forgetPkg(Context c, String pkg) {
        if (pkg == null) return;
        List<Entry> list = log(c);
        list.removeIf(x -> pkg.equals(x.pkg));
        saveLog(c, list);
        Set<String> s = new HashSet<>(prefs(c).getStringSet("allow", java.util.Collections.emptySet()));
        s.removeIf(k -> k.startsWith("t|" + pkg + "|") || k.startsWith("c|" + pkg + "|"));
        prefs(c).edit().putStringSet("allow", s).apply();
        List<SpamMarks.Mark> marks = marks(c);
        marks.removeIf(m -> pkg.equals(m.pkg));
        saveMarks(c, marks);
        try {
            JSONObject all = new JSONObject(prefs(c).getString("tmpl", "{}"));
            List<String> keys = new ArrayList<>();
            for (Iterator<String> it = all.keys(); it.hasNext(); ) keys.add(it.next());
            for (String k : keys) if (k.startsWith("t|" + pkg + "|")) all.remove(k);
            prefs(c).edit().putString("tmpl", all.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    static PendingIntent intentOf(String id) {
        return intents.get(id);
    }

    /** "Not spam": never skip this sender (chats/SMS) or this text (apps) again, and show it now. */
    static void notSpam(Context c, Entry e) {
        allow(c, e.allowKey);
        if (e.allowKey.startsWith("t|")) allow(c, "c|" + e.pkg + "|" + e.title); // the same title from this app too
        // Every mark that would hide it again goes; for a chat or text sender, all of that sender's.
        boolean bySender = e.allowKey.startsWith("c|");
        List<SpamMarks.Mark> marks = marks(c);
        marks.removeIf(m -> bySender
                ? m.pkg.equals(e.pkg) && SpamMarks.sender(m.title).equals(SpamMarks.sender(e.title))
                : SpamMarks.matches(m, e.pkg, false, e.title, e.text));
        saveMarks(c, marks);
        Store store = Store.get(c);
        Store.Conv conv = store.conv(e.pkg + "|spam|" + e.id, e.pkg);
        conv.title = e.title;
        conv.messaging = false;
        conv.contentIntent = intents.get(e.id);
        conv.add(new Store.Msg(null, e.text, e.time, false, "n|" + e.pkg + "|" + (e.title + "\n" + e.text).hashCode()));
        if (store.isMirrored(c, e.pkg)) Poster.postCard(c, Poster.cardKey(conv), false);
        remove(c, e.id);
    }

    /** Removes the Spam notification that builds up to lf17 posted, with its category. */
    static void dropShadeCard(Context c) {
        c.getSystemService(NotificationManager.class).deleteNotificationChannel("lf_spam");
    }
}
