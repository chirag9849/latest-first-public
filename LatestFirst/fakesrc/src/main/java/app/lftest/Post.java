package app.lftest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * TEST ONLY. Posts notifications the way real apps do, driven by adb:
 *   am broadcast -n <pkg>/app.lftest.Post --es cmd <cmd> ...
 * cmd chat     --es chat C --es sender S --es text T [--ez group true] [--ez nonew true] [--ez nohist true]
 *              (every post re-sends the chat's whole unread history, like WhatsApp; nonew = re-post only)
 *              [--ez edit true] = T replaces the text of the last stored message (same time, same sender)
 * cmd news     --es title T --es text X [--ei id N] [--ez pic true] [--el when MS] [--ez once true]
 *              (when = the event's own time, default now; once = setOnlyAlertOnce)
 * cmd quiet    [--es title T] [--es text X] [--ei id N] [--el when MS]   (on a silent channel)
 * cmd summary  --es title T --es text X [--ei id N]   (a group header with no children)
 * cmd live     --ei id N --es text X           (same id, new text each time = a status counter)
 * cmd ongoing  --ei id N --es text X
 * cmd progress --ei id N --ei p 0..100
 * cmd cancel   --ei id N | --es chat C
 * cmd clear                                   (cancel everything, forget history)
 * cmd burst    --ei n N --ei chats K --ei gap MS [--ez group true]   (runs in the background)
 * cmd weird    --es kind empty|notitle|long|huge|emoji|rtl|newlines|nointent|summaryonly|zeromsgs|bigpic|nullsender|samekey
 * cmd postcancel --ei ms MS                   (post a message, cancel it MS later)
 * Default cmd: chat for app.lftest.chat / com.whatsapp, news otherwise.
 */
public class Post extends BroadcastReceiver {
    static final String TAG = "FAKESRC";

    @Override
    public void onReceive(Context ctx, Intent in) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel("msg") == null) {
            nm.createNotificationChannel(new NotificationChannel("msg", "Messages", NotificationManager.IMPORTANCE_HIGH));
        }
        if (nm.getNotificationChannel("status") == null) {
            nm.createNotificationChannel(new NotificationChannel("status", "Status", NotificationManager.IMPORTANCE_LOW));
        }
        SharedPreferences p = ctx.getSharedPreferences("fake", Context.MODE_PRIVATE);
        String cmd = in.getStringExtra("cmd");
        boolean chatApp = ctx.getPackageName().equals("com.whatsapp") || ctx.getPackageName().equals("app.lftest.chat");
        if (cmd == null) cmd = chatApp ? "chat" : "news";
        try {
            switch (cmd) {
                case "clear":
                    nm.cancelAll();
                    p.edit().clear().commit();
                    break;
                case "chat": {
                    boolean edit = in.getBooleanExtra("edit", false); // the sender corrects the last message
                    if (edit) editLast(p, in.getStringExtra("chat"), in.getStringExtra("text"));
                    postChat(ctx, nm, p, in.getStringExtra("chat"), in.getStringExtra("sender"), in.getStringExtra("text"),
                            in.getBooleanExtra("group", false), edit || in.getBooleanExtra("nonew", false),
                            in.getBooleanExtra("nohist", false));
                    break;
                }
                case "news":
                    postNews(ctx, nm, in.getStringExtra("title"), in.getStringExtra("text"),
                            in.getIntExtra("id", 0), in.getBooleanExtra("pic", true),
                            in.getLongExtra("when", System.currentTimeMillis()), in.getBooleanExtra("once", false));
                    break;
                case "quiet": // an ordinary notification on a silent (low) channel
                    nm.notify(in.getIntExtra("id", 555), base(ctx, "status").setContentTitle(in.hasExtra("title") ? in.getStringExtra("title") : "Quiet promo")
                            .setContentText(in.hasExtra("text") ? in.getStringExtra("text") : "Silent channel item")
                            .setContentIntent(open(ctx, "quiet", 555)).setAutoCancel(true)
                            .setWhen(in.getLongExtra("when", System.currentTimeMillis())).build());
                    break;
                case "summary": // a group header on its own, carrying the only copy of its text
                    nm.notify(in.getIntExtra("id", 4646), base(ctx, "msg").setContentTitle(in.getStringExtra("title"))
                            .setContentText(in.getStringExtra("text")).setGroup("lone").setGroupSummary(true)
                            .setContentIntent(open(ctx, "summary", 4646)).setAutoCancel(true).build());
                    break;
                case "samekey": // one id reused for different headlines, each one buzzing
                    nm.notify(4343, base(ctx, "msg").setContentTitle("Breaking")
                            .setContentText(in.getStringExtra("text")).setContentIntent(open(ctx, "same", 4343)).setAutoCancel(true).build());
                    break;
                case "live":
                    nm.notify(in.getIntExtra("id", 777), base(ctx, "msg").setContentTitle("Status")
                            .setContentText(in.getStringExtra("text")).setOnlyAlertOnce(true)
                            .setContentIntent(open(ctx, "live", 777)).build());
                    break;
                case "ongoing":
                    nm.notify(in.getIntExtra("id", 888), base(ctx, "msg").setContentTitle("Running")
                            .setContentText(in.getStringExtra("text")).setOngoing(true).build());
                    break;
                case "progress":
                    nm.notify(in.getIntExtra("id", 999), base(ctx, "status").setContentTitle("Downloading")
                            .setContentText(in.getIntExtra("p", 0) + "%")
                            .setProgress(100, in.getIntExtra("p", 0), false).build());
                    break;
                case "cancel":
                    if (in.hasExtra("chat")) {
                        String c = in.getStringExtra("chat");
                        nm.cancel(c.hashCode());
                        p.edit().remove("chat:" + c).commit();
                    } else nm.cancel(in.getIntExtra("id", 0));
                    break;
                case "burst": {
                    final PendingResult pr = goAsync();
                    final int n = in.getIntExtra("n", 20), chats = in.getIntExtra("chats", 3), gap = in.getIntExtra("gap", 50);
                    final boolean group = in.getBooleanExtra("group", false);
                    final String prefix = in.hasExtra("prefix") ? in.getStringExtra("prefix") : "Burst";
                    new Thread(() -> {
                        try {
                            for (int i = 0; i < n; i++) {
                                String c = prefix + " " + (i % chats + 1);
                                postChat(ctx, nm, p, c, group ? "Member " + (i % 4 + 1) : c, "Message " + (i + 1) + " of " + n,
                                        group, false, false);
                                if (gap > 0) SystemClock.sleep(gap);
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "burst", e);
                        } finally {
                            pr.finish();
                        }
                    }).start();
                    break;
                }
                case "weird":
                    weird(ctx, nm, p, in.getStringExtra("kind"));
                    break;
                case "postcancel": {
                    String c = "Flash";
                    postChat(ctx, nm, p, c, c, "This one is withdrawn at once", false, false, false);
                    SystemClock.sleep(in.getIntExtra("ms", 0));
                    nm.cancel(c.hashCode());
                    p.edit().remove("chat:" + c).commit();
                    break;
                }
                default:
                    Log.w(TAG, "unknown cmd " + cmd);
            }
            Log.d(TAG, "done " + cmd);
        } catch (Exception e) {
            Log.e(TAG, "post failed", e);
        }
    }

    private static Notification.Builder base(Context ctx, String ch) {
        return new Notification.Builder(ctx, ch).setSmallIcon(android.R.drawable.stat_notify_chat)
                .setWhen(System.currentTimeMillis()).setShowWhen(true);
    }

    private static PendingIntent open(Context ctx, String what, int code) {
        Intent i = new Intent(ctx, Opened.class).putExtra("what", what)
                .setData(android.net.Uri.parse("lftest://" + code))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static Icon avatar(String name, int color) {
        Bitmap b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        c.drawCircle(48, 48, 48, paint);
        paint.setColor(Color.WHITE);
        paint.setTextSize(48);
        paint.setTextAlign(Paint.Align.CENTER);
        c.drawText(name.isEmpty() ? "?" : name.substring(0, 1), 48, 64, paint);
        return Icon.createWithBitmap(b);
    }

    static synchronized void postChat(Context ctx, NotificationManager nm, SharedPreferences p, String chat, String sender,
                                      String text, boolean group, boolean noNew, boolean noHist) throws Exception {
        if (chat == null) chat = "Test chat";
        if (sender == null) sender = chat;
        if (text == null) text = "hello";
        long now = System.currentTimeMillis();
        JSONArray hist = new JSONArray(p.getString("chat:" + chat, "[]"));
        if (!noNew) {
            hist.put(new JSONObject().put("s", sender).put("t", text).put("w", now));
            p.edit().putString("chat:" + chat, hist.toString()).commit();
        }
        Person me = new Person.Builder().setName("You").build();
        Notification.MessagingStyle st = new Notification.MessagingStyle(me);
        if (group) st.setConversationTitle(chat).setGroupConversation(true);
        int from = noHist ? Math.max(0, hist.length() - 1) : Math.max(0, hist.length() - 25);
        long last = now;
        for (int i = from; i < hist.length(); i++) {
            JSONObject m = hist.getJSONObject(i);
            Person who = new Person.Builder().setName(m.getString("s")).build();
            st.addMessage(new Notification.MessagingStyle.Message(m.getString("t"), m.getLong("w"), who));
            last = m.getLong("w");
        }
        int id = chat.hashCode();
        int color = 0xFF000000 | (id & 0x007F7F7F) | 0x00404040;
        Notification n = new Notification.Builder(ctx, "msg")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setLargeIcon(avatar(chat, color))
                .setStyle(st)
                .setContentTitle(chat)
                .setContentText(text)
                .setWhen(last)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setGroup("chats")
                .setContentIntent(open(ctx, "chat:" + chat, id))
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
        Notification sum = new Notification.Builder(ctx, "msg")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(hist.length() + " messages")
                .setGroup("chats").setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .build();
        nm.notify(1, sum);
    }

    /** The newest stored message gets new text; its time and sender stay, as with "edit" in a chat app. */
    static synchronized void editLast(SharedPreferences p, String chat, String text) throws Exception {
        if (chat == null) chat = "Test chat";
        JSONArray hist = new JSONArray(p.getString("chat:" + chat, "[]"));
        hist.getJSONObject(hist.length() - 1).put("t", text);
        p.edit().putString("chat:" + chat, hist.toString()).commit();
    }

    private static void postNews(Context ctx, NotificationManager nm, String title, String text, int id, boolean pic,
                                 long when, boolean once) {
        if (title == null) title = "Headline";
        if (text == null) text = "Story text";
        if (id == 0) id = (title + text).hashCode();
        Notification.Builder b = base(ctx, "msg")
                .setSmallIcon(android.R.drawable.stat_notify_more)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open(ctx, "article:" + title, id))
                .setAutoCancel(true)
                .setWhen(when)
                .setOnlyAlertOnce(once);
        if (pic) {
            Bitmap bm = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
            new Canvas(bm).drawColor(0xFF2E7D32);
            b.setLargeIcon(bm);
        }
        nm.notify(id, b.build());
    }

    private static void weird(Context ctx, NotificationManager nm, SharedPreferences p, String kind) throws Exception {
        if (kind == null) kind = "empty";
        int id = ("weird" + kind).hashCode();
        Notification.Builder b = base(ctx, "msg").setContentIntent(open(ctx, "weird:" + kind, id)).setAutoCancel(true);
        switch (kind) {
            case "empty": // no title, no text at all
                break;
            case "notitle":
                b.setContentText("A message without a title");
                break;
            case "long": {
                StringBuilder s = new StringBuilder();
                for (int i = 0; i < 60; i++) s.append("Long text line ").append(i).append(" with some more words. ");
                b.setContentTitle("Long one").setContentText(s).setStyle(new Notification.BigTextStyle().bigText(s));
                break;
            }
            case "huge": { // ~60 KB of text
                StringBuilder s = new StringBuilder();
                while (s.length() < 60000) s.append("Huge text 0123456789 abcdefghij. ");
                b.setContentTitle("Huge").setContentText(s).setStyle(new Notification.BigTextStyle().bigText(s));
                break;
            }
            case "emoji":
                b.setContentTitle("🎉 Party 👨‍👩‍👧‍👦").setContentText("Emoji test 😀🔥🚀 ❤️ 🇮🇳 — ok ✅");
                break;
            case "rtl":
                b.setContentTitle("مرحبا بالعالم").setContentText("שלום עולם — Hindi नमस्ते दुनिया — mixed text 123");
                break;
            case "newlines":
                b.setContentTitle("Line\nbreaks\n\n").setContentText("first\n\n\nsecond\r\nthird\t\ttabs   spaces   ");
                break;
            case "nointent":
                b.setContentTitle("No intent").setContentText("Tapping this has nowhere to go").setContentIntent(null);
                break;
            case "summaryonly": // a group summary with no children
                b.setContentTitle("Summary only").setContentText("2 new").setGroup("orphan").setGroupSummary(true);
                break;
            case "zeromsgs": // MessagingStyle with no messages
                b.setStyle(new Notification.MessagingStyle(new Person.Builder().setName("You").build()))
                        .setContentTitle("Zero messages").setContentText("style but empty").setCategory(Notification.CATEGORY_MESSAGE);
                break;
            case "nullsender": { // message with a null person (= from me) and a group title
                Notification.MessagingStyle st = new Notification.MessagingStyle(new Person.Builder().setName("You").build())
                        .setConversationTitle("Null sender group").setGroupConversation(true);
                st.addMessage(new Notification.MessagingStyle.Message("sent by me", System.currentTimeMillis(), (Person) null));
                st.addMessage(new Notification.MessagingStyle.Message("from Ann", System.currentTimeMillis(),
                        new Person.Builder().setName("Ann").build()));
                b.setStyle(st).setContentTitle("Null sender group").setCategory(Notification.CATEGORY_MESSAGE);
                break;
            }
            case "bigpic": {
                Bitmap bm = Bitmap.createBitmap(1440, 1440, Bitmap.Config.ARGB_8888);
                new Canvas(bm).drawColor(0xFF1565C0);
                b.setContentTitle("Big picture").setContentText("1440 px image")
                        .setLargeIcon(bm).setStyle(new Notification.BigPictureStyle().bigPicture(bm));
                break;
            }
            case "samekey": // same id, 5 different messages in a row 300 ms apart (an app that reuses one id)
                for (int i = 1; i <= 5; i++) {
                    nm.notify(4242, base(ctx, "msg").setContentTitle("Reused id")
                            .setContentText("Different news " + i + " " + System.currentTimeMillis())
                            .setContentIntent(open(ctx, "same", 4242)).setAutoCancel(true).build());
                    SystemClock.sleep(300);
                }
                return;
            default:
                b.setContentTitle("Unknown kind").setContentText(kind);
        }
        nm.notify(id, b.build());
    }
}
