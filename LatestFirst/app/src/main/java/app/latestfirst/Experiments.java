package app.latestfirst;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Setup helper, run over USB: saves each app's real icon (and name) so matching helper apps
 * can be built on the computer with the exact same logo.
 * Output: files/icons/<pkg>.fg.png + <pkg>.bg.png (adaptive) or <pkg>.png (legacy), and list.txt.
 */
final class Experiments {
    private Experiments() {
    }

    static void exportIcons(Context ctx, String csv) {
        File dir = new File(ctx.getFilesDir(), "icons");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        StringBuilder list = new StringBuilder();
        PackageManager pm = ctx.getPackageManager();
        for (String pkg : csv.split(",")) {
            pkg = pkg.trim();
            if (pkg.isEmpty()) continue;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                CharSequence label = pm.getApplicationLabel(ai);
                Drawable d = ai.loadUnbadgedIcon(pm);
                String kind;
                if (d instanceof AdaptiveIconDrawable) {
                    AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
                    write(a.getForeground(), 432, new File(dir, pkg + ".fg.png"));
                    write(a.getBackground(), 432, new File(dir, pkg + ".bg.png"));
                    kind = "adaptive";
                } else {
                    write(d, 192, new File(dir, pkg + ".png"));
                    kind = "legacy";
                }
                list.append(pkg).append('|').append(label.toString().replace('|', ' ')).append('|').append(kind).append('\n');
            } catch (Exception e) {
                list.append(pkg).append("|?|missing\n");
            }
        }
        try (OutputStream o = new FileOutputStream(new File(dir, "list.txt"))) {
            o.write(list.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    /** Test-only: a few WhatsApp-style chats, shown exactly as real ones would be. */
    static void demoChats(Context ctx) {
        Store s = Store.get(ctx);
        long now = System.currentTimeMillis();
        String[][] chats = {
                {"Rohan (demo)", "Bro did you submit the FA assignment?", "Deadline is 11:59 tonight", "Also send me your DCF sheet if you can, mine is not balancing",
                        "Wait", "Found the error", "It was the tax rate cell", "Ok all good now, thanks anyway"},
                {"Mom (demo)", "Call me when you are free", "Did you eat lunch?"},
                {"Case Comp Team (demo)", "Priya: Final deck is in the drive", "Arjun: I fixed slide 7 numbers, please check before 9",
                        "Priya: Presenting at 10 tomorrow, wear formals. Also please bring printed copies of the appendix, two each, and keep the Q&A backup slides ready on your laptop in case the projector fails"},
        };
        // A few ET-style news items too: a news stack with no chats in it.
        String[][] news = {
                {"Markets (demo)", "Sensex ends 400 points higher as banks and IT lead a broad rally"},
                {"Economy (demo)", "Retail inflation eases to a five-month low on cheaper vegetables"},
                {"Companies (demo)", "Tata Power signs a large renewable supply deal with Maharashtra discom"},
        };
        for (int n = 0; n < news.length; n++) {
            Store.Conv c = s.conv("com.et.reader.activities|demo|" + news[n][0], "com.et.reader.activities");
            c.messaging = false;
            c.title = news[n][0];
            c.msgs.clear();
            c.add(new Store.Msg(null, news[n][1], now - (10 - n) * 60_000L, false, "demo|et|" + n));
        }
        Poster.postCard(ctx, "app|com.et.reader.activities", false);
        int i = 0;
        for (String[] chat : chats) {
            Store.Conv c = s.conv("com.whatsapp|demo|" + chat[0], "com.whatsapp");
            c.messaging = true;
            c.groupChat = chat[0].startsWith("Case");
            c.title = chat[0];
            c.msgs.clear();
            for (int m = 1; m < chat.length; m++) {
                String text = chat[m];
                CharSequence sender = chat[0];
                int colon = text.indexOf(": ");
                if (c.groupChat && colon > 0) {
                    sender = text.substring(0, colon);
                    text = text.substring(colon + 2);
                }
                long t = now - (chats.length - i) * 60_000L + m * 5_000L;
                c.add(new Store.Msg(sender, text, t, false, "demo|" + chat[0] + "|" + m));
            }
            Poster.postCard(ctx, Poster.cardKey(c), false);
            i++;
        }
        // 15 s later a new message arrives with a pop-up banner, so it can be tried from the home screen.
        // Only one is ever pending: another tap restarts the wait, and "Remove samples" cancels it.
        Context app = ctx.getApplicationContext();
        cancelDemo();
        demoLate = () -> {
            demoLate = null;
            Store st = Store.get(app);
            Store.Conv c = st.conv("com.whatsapp|demo|Mom (demo)", "com.whatsapp");
            for (Store.Msg x : c.msgs) if (DEMO_LATE_ID.equals(x.id)) return; // already shown: no second buzz
            c.messaging = true;
            c.title = "Mom (demo)";
            c.add(new Store.Msg("Mom (demo)", "Reached home safely. Papa says the electrician is coming on Saturday morning, "
                    + "so if you want anything fixed in your room tell me by Friday. Also Nani is asking when your exams end "
                    + "and whether you will come home for Diwali. Call me after class, no rush.", System.currentTimeMillis(), false,
                    DEMO_LATE_ID));
            Poster.postCard(app, Poster.cardKey(c), true);
        };
        DEMO_HANDLER.postDelayed(demoLate, 15_000);
    }

    private static final String DEMO_LATE_ID = "demo|Mom|late";
    private static final android.os.Handler DEMO_HANDLER = new android.os.Handler(android.os.Looper.getMainLooper());
    private static Runnable demoLate;

    /** Cancels the sample banner that is still waiting, if any. Main thread only. */
    static void cancelDemo() {
        if (demoLate != null) DEMO_HANDLER.removeCallbacks(demoLate);
        demoLate = null;
    }

    static final String ACTION_TAPTEST = "app.latestfirst.TAPTEST";
    static int tapsB;

    /** Test-only: three notifications to learn what a tap can do on this phone. */
    static void tapTests(Context ctx) {
        android.app.NotificationManager nm = ctx.getSystemService(android.app.NotificationManager.class);
        String body = "Line one of a long message so we can see how much shows. Line two keeps going with more words. "
                + "Line three has even more text in it. Line four is here too. Line five. Line six. Line seven. End.";
        // A: no tap action at all, posted as the WhatsApp helper.
        nm.notifyAsPackage(Proxies.nameFor("com.whatsapp"), null, 9001,
                testCard(ctx, Proxies.QUIET, "Test A: tap me (no action)", body, null, null).build());
        // B: tapping the text reports back to us, posted as the ET helper.
        android.content.Intent i = new android.content.Intent(ctx, ActionReceiver.class).setAction(ACTION_TAPTEST);
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 9002, i,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        postB(ctx, pi, "Test B: tap the text");
        // C: a real Android stack of two separate cards (own app).
        for (int n = 1; n <= 2; n++) {
            Notification.Builder c = testCard(ctx, Poster.CHANNEL_QUIET, "Test C card " + n, body, null, null)
                    .setGroup("taptest").setSortKey("" + n);
            nm.notify(9010 + n, c.build());
        }
        nm.notify(9010, new Notification.Builder(ctx, Poster.CHANNEL_QUIET)
                .setSmallIcon(R.drawable.ic_notif).setContentTitle("Test C stack").setContentText("2 cards")
                .setGroup("taptest").setGroupSummary(true).build());
    }

    static void postB(Context ctx, android.app.PendingIntent pi, String title) {
        android.app.NotificationManager nm = ctx.getSystemService(android.app.NotificationManager.class);
        String body = "Tapped " + tapsB + " times. If the shade stayed open after tapping, this number goes up.";
        nm.notifyAsPackage(Proxies.nameFor("com.et.reader.activities"), null, 9002,
                testCard(ctx, Proxies.QUIET, title, body, pi, null).setOnlyAlertOnce(true).build());
    }

    static void onTapB(Context ctx) {
        tapsB++;
        android.content.Intent i = new android.content.Intent(ctx, ActionReceiver.class).setAction(ACTION_TAPTEST);
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 9002, i,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        postB(ctx, pi, "Test B: tapped!");
        Dbg.d("LatestFirst", "TAPTEST B tapped " + tapsB);
    }

    private static Notification.Builder testCard(Context ctx, String channel, String title, String body,
                                                 android.app.PendingIntent textTap, android.app.PendingIntent contentIntent) {
        android.widget.RemoteViews small = new android.widget.RemoteViews(ctx.getPackageName(), R.layout.lf_card);
        small.setTextViewText(R.id.title, title);
        small.setTextViewText(R.id.body, body);
        android.widget.RemoteViews big = new android.widget.RemoteViews(ctx.getPackageName(), R.layout.lf_card_big);
        big.setTextViewText(R.id.title, title);
        big.setTextViewText(R.id.body, body);
        if (textTap != null) {
            small.setOnClickPendingIntent(R.id.body, textTap);
            small.setOnClickPendingIntent(R.id.title, textTap);
        }
        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title).setContentText(body)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomContentView(small).setCustomBigContentView(big);
        if (contentIntent != null) b.setContentIntent(contentIntent);
        return b;
    }

    private static void write(Drawable d, int px, File f) throws Exception {
        Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        if (d != null) {
            d.setBounds(0, 0, px, px);
            d.draw(new Canvas(b));
        }
        try (OutputStream o = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }

    /** Test-only: the phone's own grouping (summary + children) under the WhatsApp helper, to see how OxygenOS draws it. */
    static void nativeGroup(Context ctx) {
        android.app.NotificationManager nm = ctx.getSystemService(android.app.NotificationManager.class);
        String proxy = Proxies.forSource(ctx, "com.whatsapp");
        if (proxy == null) return;
        long now = System.currentTimeMillis();
        String[][] msgs = {
                {"Rohan (test)", "Ok all good now, thanks anyway"},
                {"Case Comp Team (test)", "Priya: Presenting at 10 tomorrow, wear formals. Also please bring printed copies of the appendix"},
                {"Mom (test)", "Did you eat lunch?"},
                {"Rohan (test)", "Found the error, it was the tax rate cell"},
        };
        android.graphics.drawable.Icon logo = null;
        try {
            logo = android.graphics.drawable.Icon.createWithResource("com.whatsapp",
                    ctx.getPackageManager().getApplicationInfo("com.whatsapp", 0).icon);
        } catch (Exception ignored) {
        }
        for (int i = msgs.length - 1; i >= 0; i--) {
            android.widget.RemoteViews v = new android.widget.RemoteViews(ctx.getPackageName(), R.layout.lf_one);
            v.setViewVisibility(R.id.one_header, android.view.View.GONE);
            v.setViewVisibility(R.id.clear, android.view.View.GONE);
            v.setViewVisibility(R.id.one_more, android.view.View.GONE);
            if (logo != null) v.setImageViewIcon(R.id.icon, logo);
            v.setTextViewText(R.id.title, msgs[i][0]);
            v.setTextViewText(R.id.time, i == 0 ? "now" : (i * 2) + "m ago");
            v.setTextViewText(R.id.body, msgs[i][1]);
            android.app.Notification n = new android.app.Notification.Builder(ctx, Proxies.CHANNEL)
                    .setSmallIcon(R.drawable.ic_notif)
                    .setContentTitle(msgs[i][0]).setContentText(msgs[i][1])
                    .setCustomContentView(v)
                    .setWhen(now - i * 120_000L).setShowWhen(true)
                    .setGroup("lfg|test").setSortKey(String.format(java.util.Locale.US, "%02d", i))
                    .setGroupAlertBehavior(android.app.Notification.GROUP_ALERT_SUMMARY)
                    .setOnlyAlertOnce(true)
                    .build();
            nm.notifyAsPackage(proxy, null, 7700 + i, n);
        }
        android.app.Notification sum = new android.app.Notification.Builder(ctx, Proxies.CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("WhatsApp").setContentText(msgs.length + " messages")
                .setStyle(new android.app.Notification.InboxStyle())
                .setWhen(now).setShowWhen(true)
                .setGroup("lfg|test").setGroupSummary(true)
                .setGroupAlertBehavior(android.app.Notification.GROUP_ALERT_SUMMARY)
                .setOnlyAlertOnce(true)
                .build();
        nm.notifyAsPackage(proxy, null, 7699, sum);
    }

    static void nativeGroupClear(Context ctx) {
        android.app.NotificationManager nm = ctx.getSystemService(android.app.NotificationManager.class);
        String proxy = Proxies.forSource(ctx, "com.whatsapp");
        if (proxy == null) return;
        for (int id = 7699; id <= 7704; id++) {
            try {
                nm.cancelAsPackage(proxy, null, id);
            } catch (RuntimeException ignored) {
            }
        }
    }
}
