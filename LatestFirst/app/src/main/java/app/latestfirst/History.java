package app.latestfirst;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What was put on a card in the last 30 days, kept on this phone so it can be searched after it was
 * cleared. Login codes are never kept. All database work runs on one thread, so a search also sees
 * every write that was asked for before it.
 */
final class History {
    private static final long DAY_MS = 24L * 60 * 60_000L;
    private static final long KEEP_MS = 30 * DAY_MS;
    private static final String DB = "lf_history.db";
    private static final int MAX_ROWS = 5000;
    private static final int MAX_TITLE = 400;
    private static final int MAX_TEXT = 4000;
    private static final int TRIM_EVERY = 100;
    private static final String TAG = "LatestFirst";

    static final class Row {
        String id, pkg, title, sender, text;
        long time;
        boolean chat, group;
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    // These three are only touched on IO.
    private static SQLiteOpenHelper helper;
    private static int writes;
    private static long trimmed;

    private History() {
    }

    static void add(Context ctx, String pkg, CharSequence title, Store.Msg m, boolean chat, boolean group) {
        if (m.mine || m.text == null) return;
        // Copied now: the caller's objects may change before the writer gets to them.
        Context app = ctx.getApplicationContext();
        String id = m.id;
        String head = title == null ? "" : title.toString();
        String sender = m.sender == null ? "" : m.sender.toString();
        String text = m.text.toString();
        long time = m.time;
        if (text.trim().isEmpty()) return;
        IO.execute(() -> {
            try {
                if (!on(app)) {
                    // Nothing new is kept, but what is there still goes after 30 days.
                    if (app.getDatabasePath(DB).exists()) trim(db(app));
                    return;
                }
                // With the title: an email may say "verification code" there and give only the number below.
                if (HistoryText.looksLikeCode(head + "\n" + text)) return;
                ContentValues v = new ContentValues();
                v.put("id", id);
                v.put("pkg", pkg);
                v.put("title", head.substring(0, Cut.end(head, MAX_TITLE)));
                v.put("sender", sender.substring(0, Cut.end(sender, MAX_TITLE)));
                v.put("text", text.substring(0, Cut.end(text, MAX_TEXT)));
                v.put("time", time);
                v.put("chat", chat ? 1 : 0);
                v.put("grp", group ? 1 : 0);
                SQLiteDatabase db = db(app);
                db.insertWithOnConflict("h", null, v, SQLiteDatabase.CONFLICT_IGNORE);
                writes++;
                trim(db);
            } catch (Exception e) {
                Dbg.e(TAG, "history: add", e);
            }
        });
    }

    /** You marked it as spam: it is in that list now. */
    static void remove(Context ctx, String id, long time) {
        Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            try {
                db(app).delete("h", "id = ? AND time = ?", new String[]{id, String.valueOf(time)});
            } catch (Exception e) {
                Dbg.e(TAG, "history: remove", e);
            }
        });
    }

    /** Newest first, only rows older than {@code beforeTime} (Long.MAX_VALUE: from the newest). */
    static List<Row> search(Context ctx, String query, long beforeTime, int limit) {
        Context app = ctx.getApplicationContext();
        try {
            return IO.submit(() -> find(app, query, beforeTime, limit)).get();
        } catch (Exception e) {
            Dbg.e(TAG, "history: search", e);
            return new ArrayList<>();
        }
    }

    static boolean on(Context c) {
        return prefs(c).getBoolean("on", true);
    }

    static void setOn(Context c, boolean on) {
        prefs(c).edit().putBoolean("on", on).apply();
    }

    static void clear(Context ctx) {
        Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            try {
                SQLiteDatabase db = db(app);
                db.delete("h", null, null);
                // Deleted text would otherwise stay readable in the file and its write-ahead log.
                db.execSQL("VACUUM");
                try (Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                    c.moveToFirst();
                }
            } catch (Exception e) {
                Dbg.e(TAG, "history: clear", e);
            }
        });
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("lf_history", Context.MODE_PRIVATE);
    }

    private static SQLiteDatabase db(Context app) {
        if (helper == null) {
            helper = new SQLiteOpenHelper(app, DB, null, 1) {
                @Override
                public void onCreate(SQLiteDatabase db) {
                    db.execSQL("CREATE TABLE h (id TEXT NOT NULL, pkg TEXT NOT NULL, title TEXT NOT NULL, "
                            + "sender TEXT NOT NULL, text TEXT NOT NULL, time INTEGER NOT NULL, "
                            + "chat INTEGER NOT NULL, grp INTEGER NOT NULL, UNIQUE (id, time))");
                    db.execSQL("CREATE INDEX h_time ON h (time)");
                }

                @Override
                public void onUpgrade(SQLiteDatabase db, int from, int to) {
                }
            };
        }
        return helper.getWritableDatabase();
    }

    /** Drops what is too old or over the limit: once a day, or after every 100 writes. */
    private static void trim(SQLiteDatabase db) {
        long now = System.currentTimeMillis();
        if (writes < TRIM_EVERY && now - trimmed < DAY_MS) return;
        writes = 0;
        trimmed = now;
        db.delete("h", "time < ?", new String[]{String.valueOf(now - KEEP_MS)});
        db.execSQL("DELETE FROM h WHERE rowid IN (SELECT rowid FROM h ORDER BY time DESC LIMIT -1 OFFSET " + MAX_ROWS + ")");
    }

    private static List<Row> find(Context app, String query, long beforeTime, int limit) {
        SQLiteDatabase db = db(app);
        trim(db);
        StringBuilder where = new StringBuilder("time >= ? AND time < ?");
        List<String> args = new ArrayList<>();
        args.add(String.valueOf(System.currentTimeMillis() - KEEP_MS)); // rows not trimmed yet stay unseen
        args.add(String.valueOf(beforeTime));
        List<String> words = HistoryText.words(query);
        List<String[]> apps = words.isEmpty() ? new ArrayList<>() : apps(app, db);
        for (String word : words) {
            // SQLite's LIKE ignores case for English letters only. That is fine here.
            where.append(" AND (title LIKE ? ESCAPE '\\' OR sender LIKE ? ESCAPE '\\' OR text LIKE ? ESCAPE '\\'");
            String like = HistoryText.like(word);
            args.add(like);
            args.add(like);
            args.add(like);
            String low = word.toLowerCase(Locale.ROOT);
            for (String[] a : apps) {
                if (!a[1].contains(low)) continue;
                where.append(" OR pkg = ?");
                args.add(a[0]);
            }
            where.append(')');
        }
        List<Row> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT id, pkg, title, sender, text, time, chat, grp FROM h WHERE " + where
                + " ORDER BY time DESC, rowid DESC LIMIT " + Math.max(0, limit), args.toArray(new String[0]))) {
            while (c.moveToNext()) {
                Row r = new Row();
                r.id = c.getString(0);
                r.pkg = c.getString(1);
                r.title = c.getString(2);
                r.sender = c.getString(3);
                r.text = c.getString(4);
                r.time = c.getLong(5);
                r.chat = c.getInt(6) != 0;
                r.group = c.getInt(7) != 0;
                out.add(r);
            }
        }
        return out;
    }

    /**
     * {package, visible name in lower case} for every app in the history. The same name as
     * Poster.label, read here because Poster's cache belongs to the main thread.
     */
    private static List<String[]> apps(Context app, SQLiteDatabase db) {
        PackageManager pm = app.getPackageManager();
        List<String[]> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT DISTINCT pkg FROM h", null)) {
            while (c.moveToNext()) {
                String pkg = c.getString(0);
                CharSequence name;
                try {
                    name = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                } catch (PackageManager.NameNotFoundException e) {
                    name = pkg;
                }
                out.add(new String[]{pkg, name.toString().toLowerCase(Locale.ROOT)});
            }
        }
        return out;
    }
}
