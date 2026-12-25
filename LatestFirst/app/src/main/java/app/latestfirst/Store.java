package app.latestfirst;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything the app remembers: settings, which messages have already alerted,
 * and the conversations it is currently showing. All access happens on the main thread.
 */
final class Store {
    /** A chat message stays "already seen" this long, so re-posts of it never alert again. */
    static final long MSG_TTL = 14L * 24 * 60 * 60 * 1000;
    /** Same for ordinary (non-chat) notifications, matched on title + text. */
    static final long NOTIF_TTL = 12L * 60 * 60 * 1000;
    /** The same with the app's own time too: that very notification, not just the same words. */
    static final long EVENT_TTL = 72L * 60 * 60 * 1000;
    private static final int MAX_SEEN = 6000;
    private static final int MAX_MSGS = 25;

    /** Off by default: calls, SMS/OTP, clocks and core system apps stay with the phone. */
    private static final Set<String> DEFAULT_OFF = new HashSet<>(Arrays.asList(
            "android", "com.android.systemui", "com.android.phone", "com.android.server.telecom",
            "com.android.mms", "com.oneplus.mms",
            "com.google.android.dialer", "com.android.dialer", "com.oplus.dialer",
            "com.android.incallui", "com.google.android.deskclock", "com.oneplus.deskclock",
            "com.coloros.alarmclock", "com.google.android.gms"));

    static final class Msg {
        final CharSequence sender;
        final CharSequence text;
        final long time;
        final boolean mine;
        final String id;

        Msg(CharSequence sender, CharSequence text, long time, boolean mine, String id) {
            this.sender = sender;
            this.text = text;
            this.time = time;
            this.mine = mine;
            this.id = id;
        }
    }

    static final class Conv {
        final String key;
        final String pkg;
        CharSequence title;
        boolean messaging;
        boolean groupChat;
        PendingIntent contentIntent;
        Notification.Action[] actions;
        Icon largeIcon;
        Icon smallIcon;
        int color;
        final ArrayList<Msg> msgs = new ArrayList<>();

        Conv(String key, String pkg) {
            this.key = key;
            this.pkg = pkg;
        }

        void add(Msg m) {
            for (Msg x : msgs) if (x.id.equals(m.id)) return;
            msgs.add(m);
            msgs.sort(Comparator.comparingLong(x -> x.time));
            while (msgs.size() > MAX_MSGS) msgs.remove(0);
        }

        Msg last() {
            return msgs.isEmpty() ? null : msgs.get(msgs.size() - 1);
        }

        long lastTime() {
            Msg m = last();
            return m == null ? 0 : m.time;
        }

        /** Saved inside our own notification so nothing is lost if Android restarts the app. */
        Bundle toBundle() {
            Bundle b = new Bundle();
            b.putString("key", key);
            b.putString("pkg", pkg);
            b.putCharSequence("title", title);
            b.putBoolean("messaging", messaging);
            b.putBoolean("group", groupChat);
            b.putParcelable("intent", contentIntent);
            b.putParcelableArray("actions", actions);
            b.putParcelable("icon", largeIcon);
            b.putParcelable("small", smallIcon);
            b.putInt("color", color);
            ArrayList<Bundle> list = new ArrayList<>();
            for (Msg m : msgs) {
                Bundle mb = new Bundle();
                mb.putCharSequence("sender", m.sender);
                mb.putCharSequence("text", m.text);
                mb.putLong("time", m.time);
                mb.putBoolean("mine", m.mine);
                mb.putString("id", m.id);
                list.add(mb);
            }
            b.putParcelableArrayList("msgs", list);
            return b;
        }

        @SuppressWarnings("deprecation")
        static Conv fromBundle(Bundle b) {
            String key = b.getString("key");
            String pkg = b.getString("pkg");
            if (key == null || pkg == null) return null;
            Conv c = new Conv(key, pkg);
            c.title = b.getCharSequence("title");
            c.messaging = b.getBoolean("messaging");
            c.groupChat = b.getBoolean("group");
            Parcelable pi = b.getParcelable("intent");
            if (pi instanceof PendingIntent) c.contentIntent = (PendingIntent) pi;
            Parcelable ic = b.getParcelable("icon");
            if (ic instanceof Icon) c.largeIcon = (Icon) ic;
            Parcelable si = b.getParcelable("small");
            if (si instanceof Icon) c.smallIcon = (Icon) si;
            c.color = b.getInt("color");
            Parcelable[] acts = b.getParcelableArray("actions");
            if (acts != null) {
                ArrayList<Notification.Action> out = new ArrayList<>();
                for (Parcelable p : acts) if (p instanceof Notification.Action) out.add((Notification.Action) p);
                c.actions = out.toArray(new Notification.Action[0]);
            }
            ArrayList<Bundle> msgs = b.getParcelableArrayList("msgs");
            if (msgs != null) {
                for (Bundle mb : msgs) {
                    CharSequence text = mb.getCharSequence("text");
                    String id = mb.getString("id");
                    if (text == null || id == null) continue;
                    c.add(new Msg(mb.getCharSequence("sender"), text, mb.getLong("time"), mb.getBoolean("mine"), id));
                }
            }
            return c;
        }
    }

    private static Store instance;

    static synchronized Store get(Context c) {
        if (instance == null) {
            Dbg.init(c);
            instance = new Store(c.getApplicationContext());
        }
        return instance;
    }

    private final SharedPreferences prefs;
    private final HashMap<String, Long> seen = new HashMap<>();
    private boolean seenDirty;
    final HashMap<String, Conv> convs = new HashMap<>();
    /** Cards you've tapped once: they show more lines, and the next tap opens the app. */
    final HashSet<String> peeked = new HashSet<>();
    /** Which state each stack is showing after your taps ("list" or "item:<key>"); absent = closed stack. */
    final HashMap<String, String> viewState = new HashMap<>();

    // ---- cards saved to storage, so they survive Latest First being updated or restarted ----

    private final java.io.File cardsFile;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable saveCards = this::saveCardsNow;

    void saveCardsSoon() {
        main.removeCallbacks(saveCards);
        main.postDelayed(saveCards, 1500);
    }

    private void saveCardsNow() {
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Conv c : convs.values()) {
                if (c.msgs.isEmpty()) continue;
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("key", c.key).put("pkg", c.pkg).put("title", str(c.title))
                        .put("messaging", c.messaging).put("group", c.groupChat);
                org.json.JSONArray ms = new org.json.JSONArray();
                for (Msg m : c.msgs) {
                    ms.put(new org.json.JSONObject().put("sender", str(m.sender)).put("text", str(m.text))
                            .put("time", m.time).put("mine", m.mine).put("id", m.id));
                }
                o.put("msgs", ms);
                arr.put(o);
            }
            java.io.File tmp = new java.io.File(cardsFile.getPath() + ".tmp");
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(cardsFile);
        } catch (Exception ignored) {
        }
    }

    /** Cards that were showing last time, without tap targets (those can't be saved to disk). */
    List<Conv> loadSavedCards() {
        List<Conv> out = new ArrayList<>();
        if (!cardsFile.exists()) return out;
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(cardsFile.toPath());
            org.json.JSONArray arr = new org.json.JSONArray(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
              try {
                org.json.JSONObject o = arr.getJSONObject(i);
                Conv c = new Conv(o.getString("key"), o.getString("pkg"));
                c.title = o.isNull("title") ? null : o.optString("title", null);
                c.messaging = o.optBoolean("messaging");
                c.groupChat = o.optBoolean("group");
                org.json.JSONArray ms = o.getJSONArray("msgs");
                for (int j = 0; j < ms.length(); j++) {
                    org.json.JSONObject m = ms.getJSONObject(j);
                    c.add(new Msg(m.isNull("sender") ? null : m.optString("sender", null), m.optString("text", ""),
                            m.optLong("time"), m.optBoolean("mine"), m.getString("id")));
                }
                if (!c.msgs.isEmpty()) out.add(c);
              } catch (Exception bad) {
                // one damaged entry: skip it, keep the rest
              }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static Object str(CharSequence s) {
        return s == null ? org.json.JSONObject.NULL : s.toString();
    }

    private Store(Context c) {
        cardsFile = new java.io.File(c.getFilesDir(), "cards.json");
        prefs = c.getSharedPreferences("latestfirst", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        for (String s : prefs.getStringSet("seen", Collections.emptySet())) {
            int i = s.indexOf('|');
            if (i <= 0) continue;
            try {
                long exp = Long.parseLong(s.substring(0, i));
                if (exp > now) seen.put(s.substring(i + 1), exp);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    // ---- "already alerted" memory ----

    /** Records the id and returns true only if it was not seen before (or has expired). */
    boolean markSeen(String id, long ttl) {
        long now = System.currentTimeMillis();
        Long exp = seen.get(id);
        if (exp != null && exp > now) return false; // known: nothing to save
        seen.put(id, now + ttl);
        seenDirty = true;
        return true;
    }

    /** One notification at the time its app gave it: the same words with a later time are a new event. */
    static String eventId(String id, long time) {
        return id + "@" + time;
    }

    /** You cleared this one message with its "x": it must not come back when the app re-posts. */
    void markCleared(String msgId) {
        putCleared(msgId, 0);
        saveSeen();
    }

    void markCleared(Msg m) {
        putCleared(m.id, m.time);
        saveSeen();
    }

    private void putCleared(String msgId, long time) {
        long now = System.currentTimeMillis();
        seen.put("x|" + msgId, now + clearTtl(msgId));
        if (time > 0 && msgId.startsWith("n|")) seen.put("x|" + eventId(msgId, time), now + EVENT_TTL);
        seenDirty = true;
    }

    /** When you last cleared a notification with these words; 0 if you didn't. */
    long clearedAt(String msgId) {
        Long exp = seen.get("x|" + msgId);
        return exp == null ? 0 : exp - clearTtl(msgId);
    }

    /** The same words mean something new now (see Fresh.newEvent): neither seen nor cleared any more. */
    void forget(String msgId) {
        seen.remove("x|" + msgId);
        seen.remove(msgId);
        seenDirty = true;
    }

    /** A notification of this group came with real content, so a header left alone is only a leftover. */
    void noteGroup(String groupKey) {
        String k = "g|" + groupKey.hashCode();
        long now = System.currentTimeMillis();
        Long exp = seen.get(k);
        if (exp != null && exp > now + MSG_TTL / 2) return;
        seen.put(k, now + MSG_TTL);
        seenDirty = true;
    }

    boolean groupSeen(String groupKey) {
        Long exp = seen.get("g|" + groupKey.hashCode());
        return exp != null && exp > System.currentTimeMillis();
    }

    /** Plain notifications are known by their text only: a same-text one tomorrow is new again. */
    private static long clearTtl(String msgId) {
        return msgId != null && msgId.startsWith("n|") ? NOTIF_TTL : MSG_TTL;
    }

    /** You dismissed these: they go, and an app re-sending them can't bring them back. */
    void clearConvs(java.util.Collection<Conv> list) {
        for (Conv c : new ArrayList<>(list)) {
            for (Msg m : c.msgs) if (m.id != null) putCleared(m.id, m.time);
            convs.remove(c.key);
        }
        saveSeen();
    }

    void clearLiveChannels() {
        prefs.edit().remove("live_channels").apply();
    }

    boolean isCleared(String msgId) {
        Long exp = seen.get("x|" + msgId);
        return exp != null && exp > System.currentTimeMillis();
    }

    /** The spam filter hid this message: it stays off the card, like one you cleared. */
    void markHidden(String msgId) {
        markSeen("h|" + msgId, MSG_TTL);
        markCleared(msgId); // saves both
    }

    boolean isHidden(String msgId) {
        Long exp = seen.get("h|" + msgId);
        return exp != null && exp > System.currentTimeMillis();
    }

    void saveSeen() {
        if (!seenDirty) return;
        seenDirty = false;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator();
        while (it.hasNext()) if (it.next().getValue() <= now) it.remove();
        if (seen.size() > MAX_SEEN) {
            List<Map.Entry<String, Long>> list = new ArrayList<>(seen.entrySet());
            list.sort(Map.Entry.comparingByValue());
            for (int i = 0; i < list.size() - MAX_SEEN; i++) seen.remove(list.get(i).getKey());
        }
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, Long> e : seen.entrySet()) out.add(e.getValue() + "|" + e.getKey());
        prefs.edit().putStringSet("seen", out).apply();
    }

    // ---- conversations currently shown ----

    Conv conv(String key, String pkg) {
        Conv c = convs.get(key);
        if (c == null) {
            c = new Conv(key, pkg);
            convs.put(key, c);
        }
        return c;
    }

    List<Conv> convsFor(String pkg) {
        List<Conv> out = new ArrayList<>();
        for (Conv c : convs.values()) if (c.pkg.equals(pkg) && !c.msgs.isEmpty()) out.add(c);
        out.sort((a, b) -> Long.compare(b.lastTime(), a.lastTime()));
        return out;
    }

    // ---- settings ----

    boolean enabled() {
        return prefs.getBoolean("enabled", true);
    }

    void setEnabled(boolean on) {
        prefs.edit().putBoolean("enabled", on).apply();
    }

    boolean clearOnOpen() {
        return prefs.getBoolean("clear_on_open", true);
    }

    void setClearOnOpen(boolean on) {
        prefs.edit().putBoolean("clear_on_open", on).apply();
    }

    boolean isMirrored(Context c, String pkg) {
        // Status notices of the phone itself (charging, heating, hotspot, USB, downloads...) are
        // withdrawn by the phone when that state ends. Once we have replaced one, Android can never
        // tell us it's gone, so our copy would stay forever. They always stay with the phone.
        if (isSystemApp(pkg)) return false;
        String k = "app:" + pkg;
        if (prefs.contains(k)) return prefs.getBoolean(k, true);
        return defaultOn(c, pkg);
    }

    void setMirrored(String pkg, boolean on) {
        prefs.edit().putBoolean("app:" + pkg, on).apply();
    }

    private static final String[] SYSTEM_PREFIXES = {
            "android", "com.android.", "com.oplus.", "com.oneplus.", "com.coloros.", "com.heytap.",
            "com.google.android.permissioncontroller", "com.google.android.packageinstaller",
            "com.google.android.gms", "com.google.android.ext."};

    /** Built-in phone/system packages (Battery, Settings, Phone Manager, System UI...). */
    static boolean isSystemApp(String pkg) {
        if (pkg == null) return false;
        for (String p : SYSTEM_PREFIXES) {
            if (pkg.equals(p) || (p.endsWith(".") && pkg.startsWith(p))) return true;
        }
        return false;
    }

    /** Never taken over: the status bar itself, the call screen and the telephony core. */
    private static final Set<String> NEVER = new HashSet<>(Arrays.asList(
            "android", "com.android.systemui",
            "com.android.phone", "com.google.android.gms"));

    private static boolean defaultOn(Context c, String pkg) {
        if (NEVER.contains(pkg)) return false;
        // Any app with a helper (real name + logo) is on, built-in apps included (Phone, Clock,
        // Settings...). Calls, alarms, timers and other ongoing alerts are still left alone by
        // the listener's own filter. Apps without a helper stay as normal notifications.
        return Proxies.forSource(c, pkg) != null;
    }

    /** App channels whose notices are live statuses ("pkg|channel"): always left with the phone. */
    Set<String> liveChannels() {
        return prefs.getStringSet("live_channels", Collections.emptySet());
    }

    /** Apps that send chat messages (they have, or had, a chat on a card). Never "live status". */
    boolean isChatApp(String pkg) {
        if (pkg == null) return false;
        if (prefs.getStringSet("chat_apps", Collections.emptySet()).contains(pkg)) return true;
        for (Conv c : convs.values()) {
            if (c.messaging && pkg.equals(c.pkg)) {
                Set<String> n = new HashSet<>(prefs.getStringSet("chat_apps", Collections.emptySet()));
                n.add(pkg);
                // A chat app's channels were never really live: forget any learned by mistake.
                Set<String> live = new HashSet<>(liveChannels());
                live.removeIf(k -> k.startsWith(pkg + "|"));
                prefs.edit().putStringSet("chat_apps", n).putStringSet("live_channels", live).apply();
                return true;
            }
        }
        return false;
    }

    void addLiveChannel(String k) {
        Set<String> n = new HashSet<>(liveChannels());
        if (n.add(k)) prefs.edit().putStringSet("live_channels", n).apply();
    }

    /** Remembers every app that has sent a notification, for the list in the settings screen. */
    void noteApp(String pkg) {
        Set<String> s = prefs.getStringSet("apps", Collections.emptySet());
        if (s.contains(pkg)) return;
        Set<String> n = new HashSet<>(s);
        n.add(pkg);
        prefs.edit().putStringSet("apps", n).apply();
    }

    Set<String> apps() {
        return new HashSet<>(prefs.getStringSet("apps", Collections.emptySet()));
    }
}
