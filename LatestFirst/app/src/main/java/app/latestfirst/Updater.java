package app.latestfirst;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Updates from the phone itself, with no PC (owner, 25 Dec 2026: "never I have to connect again to update").
 *
 * Builds are kept as releases of the private repo (BuildConfig.UPDATE_REPO): tag "lf23", file "lf23.apk"
 * (kit/release_update.sh puts them there). Once a day, when the screen comes on, the app reads the release list
 * with the read-only key he pasted into Settings > Updates, downloads a build newer than its own versionCode and
 * shows "Update ready, tap to install". The tap goes to UpdateActivity, which hands the file to Android's installer.
 *
 * Safety: Android installs an update only when it is signed with the same key as the installed app, and the
 * file is checked for that here first, so a wrong file is never offered. The key is kept only in this app's own
 * storage on the phone, never in git. With no key (or no repo, as in the public copy) nothing ever goes online.
 */
final class Updater {
    static final String PREFS = "lf_update";
    static final String CHANNEL = "updates";
    static final int NOTIF_ID = 0x1F23;
    private static final long EVERY = 20L * 60 * 60 * 1000; // at most one automatic check per 20 hours
    private static final String API = "https://api.github.com/repos/";
    private static volatile boolean busy;

    private Updater() {
    }

    static boolean available() {
        return !BuildConfig.UPDATE_REPO.isEmpty();
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean hasKey(Context c) {
        return !prefs(c).getString("key", "").isEmpty();
    }

    static void setKey(Context c, String key) {
        String k = key == null ? "" : key.trim();
        prefs(c).edit().putString("key", k).putLong("last", 0).putString("status", k.isEmpty() ? "No key." : "Key saved. Not checked yet.").apply();
    }

    static String status(Context c) {
        return prefs(c).getString("status", "Not checked yet.");
    }

    /** "lf23" gives 23; any other tag gives -1. */
    static int buildOf(String tag) {
        if (tag == null || !tag.matches("lf\\d{1,6}")) return -1;
        return Integer.parseInt(tag.substring(2));
    }

    /** The downloaded build waiting to be installed, or null. */
    static File pending(Context c) {
        int n = prefs(c).getInt("ready", -1);
        if (n <= BuildConfig.VERSION_CODE) return null;
        File f = new File(dir(c), "lf" + n + ".apk");
        return f.isFile() ? f : null;
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "update");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** Screen came on: check if a day has passed since the last check. */
    static void maybeCheck(Context ctx) {
        if (!available() || !hasKey(ctx)) return;
        SharedPreferences p = prefs(ctx);
        if (p.getInt("ready", -1) > 0 && p.getInt("ready", -1) <= BuildConfig.VERSION_CODE) cleanUp(ctx); // installed
        if (System.currentTimeMillis() - p.getLong("last", 0) < EVERY) return;
        check(ctx, false, null);
    }

    /** Reads the release list, downloads a newer build and offers it. done (if any) gets the status line. */
    static void check(Context ctx, boolean byHand, Consumer<String> done) {
        Context app = ctx.getApplicationContext();
        if (!available() || !hasKey(app)) {
            if (done != null) done.accept("Paste the update key first.");
            return;
        }
        if (busy) {
            if (done != null) done.accept("Already checking.");
            return;
        }
        busy = true;
        new Thread(() -> {
            String s;
            try {
                s = run(app);
            } catch (KeyRefused e) {
                s = "The update key was not accepted (expired or wrong). Make a new one and paste it in Updates.";
                if (!byHand && !prefs(app).getBoolean("told_key", false)) {
                    prefs(app).edit().putBoolean("told_key", true).apply();
                    notifyUser(app, "Latest First: update key stopped working", "Open Latest First > Updates to paste a new key.", false);
                }
            } catch (Exception e) {
                s = "Could not check (" + e.getClass().getSimpleName()
                        + (e.getMessage() != null ? ": " + e.getMessage() : "") + "). It tries again tomorrow.";
                Dbg.d("LatestFirst", "update check failed: " + e);
            } finally {
                busy = false;
            }
            String line = s + "  (" + android.text.format.DateFormat.format("d MMM, HH:mm", System.currentTimeMillis()) + ")";
            prefs(app).edit().putLong("last", System.currentTimeMillis()).putString("status", line).apply();
            Dbg.d("LatestFirst", "update: " + line);
            if (done != null) done.accept(s);
        }, "lf-update").start();
    }

    private static final class KeyRefused extends Exception {
    }

    private static String run(Context c) throws Exception {
        String key = prefs(c).getString("key", "");
        HttpURLConnection h = open(API + BuildConfig.UPDATE_REPO + "/releases?per_page=30", key, "application/vnd.github+json");
        int code = h.getResponseCode();
        if (code == 401 || code == 403 || code == 404) throw new KeyRefused();
        if (code != 200) throw new java.io.IOException("HTTP " + code);
        prefs(c).edit().putBoolean("told_key", false).apply();
        JSONArray list = new JSONArray(read(h.getInputStream()));
        int best = -1;
        long assetId = -1, size = -1;
        for (int i = 0; i < list.length(); i++) {
            JSONObject r = list.getJSONObject(i);
            if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue;
            int n = buildOf(r.optString("tag_name"));
            if (n <= best) continue;
            JSONArray as = r.optJSONArray("assets");
            for (int j = 0; as != null && j < as.length(); j++) {
                JSONObject a = as.getJSONObject(j);
                if (("lf" + n + ".apk").equals(a.optString("name"))) {
                    best = n;
                    assetId = a.getLong("id");
                    size = a.optLong("size", -1);
                }
            }
        }
        int mine = BuildConfig.VERSION_CODE;
        if (best <= mine) return "Up to date (lf" + mine + ").";
        if (pending(c) != null && prefs(c).getInt("ready", -1) == best) {
            notifyReady(c, best);
            return "lf" + best + " is downloaded. Tap the notification to install.";
        }
        // Clear older builds first: download.part lives in the same folder (cleaning after the
        // download deleted it, and every update failed with "could not save"; lf23-lf24).
        cleanUp(c);
        File out = new File(dir(c), "lf" + best + ".apk");
        File part = new File(dir(c), "download.part");
        download(API + BuildConfig.UPDATE_REPO + "/releases/assets/" + assetId, key, part);
        if (size > 0 && part.length() != size) throw new java.io.IOException("short download");
        String bad = verify(c, part, best);
        if (bad != null) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            return "lf" + best + " was not offered: " + bad;
        }
        if (!part.renameTo(out)) throw new java.io.IOException("could not save");
        prefs(c).edit().putInt("ready", best).apply();
        notifyReady(c, best);
        return "lf" + best + " is ready. Tap the notification to install.";
    }

    /** Null when the file is our app, newer than this one and signed with the same key; else the reason. */
    static String verify(Context c, File f, int build) {
        PackageManager pm = c.getPackageManager();
        PackageInfo a = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (a == null) return "the file is not an app";
        if (!c.getPackageName().equals(a.packageName)) return "it is a different app";
        if (a.getLongVersionCode() <= BuildConfig.VERSION_CODE) return "it is not newer than this one";
        if (a.getLongVersionCode() != build) return "its number does not match the release";
        try {
            PackageInfo me = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (a.signingInfo != null && me.signingInfo != null) {
                Signature[] x = a.signingInfo.getApkContentsSigners(), y = me.signingInfo.getApkContentsSigners();
                if (!Arrays.equals(x, y)) return "it is signed with a different key";
            }
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return null;
    }

    private static void cleanUp(Context c) {
        File[] old = dir(c).listFiles();
        if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
            f.delete();
        prefs(c).edit().remove("ready").apply();
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_ID);
    }

    private static HttpURLConnection open(String url, String key, String accept) throws java.io.IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20000);
        h.setReadTimeout(60000);
        h.setInstanceFollowRedirects(false);
        h.setRequestProperty("Accept", accept);
        h.setRequestProperty("User-Agent", "LatestFirst-updater");
        h.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        if (key != null) h.setRequestProperty("Authorization", "Bearer " + key);
        return h;
    }

    /** GitHub answers an asset download with a redirect to a signed link; that link must get no key. */
    private static void download(String url, String key, File to) throws Exception {
        HttpURLConnection h = open(url, key, "application/octet-stream");
        int code = h.getResponseCode();
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
            String loc = h.getHeaderField("Location");
            h.disconnect();
            if (loc == null || !loc.startsWith("https://")) throw new java.io.IOException("bad redirect");
            h = open(loc, null, "application/octet-stream");
            code = h.getResponseCode();
        }
        if (code == 401 || code == 403 || code == 404) throw new KeyRefused();
        if (code != 200) throw new java.io.IOException("HTTP " + code);
        try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] b = new byte[64 * 1024];
            for (int r; (r = in.read(b)) > 0; ) out.write(b, 0, r);
        }
    }

    private static String read(InputStream in) throws java.io.IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[16 * 1024];
            for (int r; (r = i.read(b)) > 0; ) o.write(b, 0, r);
            return o.toString("UTF-8");
        }
    }

    private static void notifyReady(Context c, int build) {
        notifyUser(c, "Latest First update ready", "lf" + build + ". Tap to install; your settings stay.", true);
    }

    private static void notifyUser(Context c, String title, String text, boolean install) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        Intent i = install ? new Intent(c, UpdateActivity.class) : new Intent(c, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(c, install ? 1 : 2, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(!install)
                .build();
        nm.notify(NOTIF_ID, n);
    }
}
