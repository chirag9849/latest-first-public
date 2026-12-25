package app.latestfirst;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * Draws the cards. Like iPhone / Pixel:
 *  - each chat (WhatsApp etc.) gets its own card; every other app gets one card;
 *  - the name is shown once on the first line, the content underneath on several lines;
 *  - first tap shows a few more lines, second tap opens the app.
 */
final class Poster {
    static final String CHANNEL_ID = "latest_first_alerts";
    static final String EX_CARD = "app.latestfirst.CARD";
    static final String EX_PKG = "app.latestfirst.PKG";
    static final String EX_SUMMARY = "app.latestfirst.SUMMARY";
    static final String EX_DATA = "app.latestfirst.DATA";
    static final String EX_HEAD = "app.latestfirst.HEAD";

    /** Each card sits in its own one-card group so Android 16 doesn't bundle them all together. */
    static final boolean GROUP_PER_CARD = true;
    private static final int MAX_CARDS = 22;
    private static final int APP_CARD_ITEMS = 12;

    private static final int LINES_COLLAPSED = 3;
    private static final int LINES_PEEK = 7;

    private static final HashMap<String, CharSequence> labels = new HashMap<>();
    private static final HashMap<String, Icon> appIcons = new HashMap<>();

    private Poster() {
    }

    // ---------------------------------------------------------------- setup / helpers

    static final String CHANNEL_QUIET = "latest_first_quiet";
    static final String CHANNEL_SHOWN = "latest_first_shown";

    /**
     * Channel for anything that isn't a brand-new alert (opened boxes, headers, redraws): same
     * priority as alerts but silent, so Android sorts it purely by time instead of lifting it to
     * the top for ~10 s. Helpers older than v4 don't have it: they use their alerts channel.
     */
    static String shownChannel(Context ctx, String carrier) {
        if (carrier == null) return CHANNEL_SHOWN;
        return Proxies.hasShown(ctx, carrier) ? Proxies.SHOWN : Proxies.CHANNEL;
    }
    private static final long DEMOTE_AFTER_MS = 10_000;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final HashMap<String, Runnable> demotes = new HashMap<>();

    /** After the pop-up has had its moment, drop the card to normal priority (silently). */
    private static void scheduleDemote(Context ctx, String cardKey) {
        Runnable old = demotes.remove(cardKey);
        if (old != null) main.removeCallbacks(old);
        Context app = ctx.getApplicationContext();
        Runnable r = () -> {
            demotes.remove(cardKey);
            if (!convsOfCard(Store.get(app), cardKey).isEmpty()) postCard(app, cardKey, false);
        };
        demotes.put(cardKey, r);
        main.postDelayed(r, DEMOTE_AFTER_MS);
    }

    static void ensureChannel(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL_SHOWN) == null) {
            // Top priority like the alerts channel (so it keeps its place by time) but silent:
            // Android ranks anything that can buzz/beep above everything for ~10 s after posting.
            NotificationChannel sh = new NotificationChannel(CHANNEL_SHOWN, "Shown (top)", NotificationManager.IMPORTANCE_HIGH);
            sh.setSound(null, null);
            sh.enableVibration(false);
            nm.createNotificationChannel(sh);
        }
        if (nm.getNotificationChannel(CHANNEL_QUIET) == null) {
            NotificationChannel q = new NotificationChannel(CHANNEL_QUIET, "Shown", NotificationManager.IMPORTANCE_DEFAULT);
            q.setSound(null, null);
            q.enableVibration(false);
            nm.createNotificationChannel(q);
        }
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                ctx.getString(R.string.channel_name), NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription(ctx.getString(R.string.channel_desc));
        ch.enableVibration(true);
        // Longer, double buzz: easier to feel than the default short tick.
        ch.setVibrationPattern(new long[]{0, 450, 150, 450});
        ch.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
        ch.setShowBadge(true);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        nm.createNotificationChannel(ch);
    }

    static CharSequence label(Context ctx, String pkg) {
        CharSequence l = labels.get(pkg);
        if (l != null) return l;
        PackageManager pm = ctx.getPackageManager();
        try {
            l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        } catch (PackageManager.NameNotFoundException e) {
            l = pkg;
        }
        labels.put(pkg, l);
        return l;
    }

    private static Icon appIcon(Context ctx, String pkg) {
        if (appIcons.containsKey(pkg)) return appIcons.get(pkg);
        Icon icon = null;
        try {
            // A reference to the app's own icon (no picture data): far lighter for the phone to draw
            // when a group opens into many boxes.
            int res = ctx.getPackageManager().getApplicationInfo(pkg, 0).icon;
            if (res != 0) {
                icon = Icon.createWithResource(pkg, res);
                appIcons.put(pkg, icon);
                return icon;
            }
        } catch (Exception ignored) {
        }
        try {
            Drawable d = ctx.getPackageManager().getApplicationIcon(pkg);
            int px = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 40,
                    ctx.getResources().getDisplayMetrics()));
            Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, px, px);
            d.draw(c);
            icon = Icon.createWithBitmap(bmp);
        } catch (Exception ignored) {
        }
        appIcons.put(pkg, icon);
        return icon;
    }

    private static PendingIntent launch(Context ctx, String pkg) {
        Intent li = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (li == null) return null;
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(ctx, pkg.hashCode(), li,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static String cardKey(Store.Conv c) {
        return "app|" + c.pkg; // one stack per app
    }

    /** Each fresh post of a stack uses a new id, so the new copy can go up before the old one goes. */
    private static final HashMap<String, Integer> gens = new HashMap<>();
    private static final long SWAP_DELAY_MS = 250;

    /** The notification a stack currently lives in, when it isn't the default one (see postOpen). */
    private static final HashMap<String, Integer> idOverride = new HashMap<>();
    /** For an opened group: which notification shows which message. */
    private static final HashMap<String, java.util.LinkedHashMap<String, Integer>> boxIds = new HashMap<>();

    static int cardId(String cardKey) {
        Integer o = idOverride.get(cardKey);
        if (o != null) return o;
        Integer g = gens.get(cardKey);
        return g == null || g == 0 ? cardKey.hashCode() : (cardKey + "#g" + g).hashCode();
    }

    private static int nextCardId(String cardKey) {
        int old = cardId(cardKey);
        idOverride.remove(cardKey);
        for (int i = 0; i < 3; i++) {
            Integer g = gens.get(cardKey);
            gens.put(cardKey, (g == null ? 0 : g) + 1);
            if (cardId(cardKey) != old) break;
        }
        return cardId(cardKey);
    }

    /** After a restart: the card that's still up keeps its notification. */
    static void adoptCard(String cardKey, int id) {
        if (id == cardId(cardKey)) return;
        idOverride.put(cardKey, id);
    }

    static int summaryId(String cardKey) {
        return ("sum|" + cardKey).hashCode();
    }

    /** The conversations shown on one card, newest first. */
    static List<Store.Conv> convsOfCard(Store s, String cardKey) {
        List<Store.Conv> out = new ArrayList<>();
        if (cardKey.startsWith("app|")) {
            String pkg = cardKey.substring(4);
            out.addAll(s.convsFor(pkg));
        } else {
            Store.Conv c = s.convs.get(cardKey);
            if (c != null && !c.msgs.isEmpty()) out.add(c);
        }
        return out;
    }

    // ---------------------------------------------------------------- the card

    /** Returns true once the card is definitely showing. */
    static boolean postCard(Context ctx, String cardKey, boolean alert) {
        // A new message must land on top, so it goes up as a new copy. Until 24 Dec a message that
        // came with the screen off was updated in place, on the idea that Android re-sorts by time
        // before you look. It doesn't on his phone: such a card said "now" but sat lower down
        // (his report, 24 Dec). An in-place update wakes the screen just the same, so a new copy
        // costs nothing extra.
        // Already the newest thing in the shade (nothing else posted since its last fresh copy): an
        // in-place update keeps it on top, buzzes the same, and spares the remove/add animation.
        boolean onTop = cardKey.equals(topCard);
        return postCard(ctx, cardKey, alert, alert && !onTop);
    }

    /** When each card last went up as a new notification (the look at the shade can be a moment old). */
    private static final HashMap<String, Long> freshAt = new HashMap<>();

    /** The card that was posted fresh most recently, while nothing else has been posted since. */
    static String topCard;

    /** Something else just appeared in the shade (a notification left with the phone, boxes...). */
    static void somethingPosted() {
        topCard = null;
    }

    /**
     * @param fresh post it as a new notification (OxygenOS puts fresh posts on top). The new copy
     *              goes up first and the old one is removed after, so there's never a gap or flicker.
     */
    static boolean postCard(Context ctx, String cardKey, boolean alert, boolean fresh) {
        return postCard(ctx, cardKey, alert, fresh, alert);
    }

    /** Something new on the card: it goes on top, whether or not it may buzz. */
    static boolean postNews(Context ctx, String cardKey, boolean alert) {
        return postCard(ctx, cardKey, alert, !cardKey.equals(topCard), true);
    }

    /** @param news the card has something new on it (alerting or silent): an open stack folds. */
    private static boolean postCard(Context ctx, String cardKey, boolean alert, boolean fresh, boolean news) {
        Store s = Store.get(ctx);
        s.saveCardsSoon();
        List<Store.Conv> list = convsOfCard(s, cardKey);
        // An app card keeps its newest few items only.
        while (list.size() > APP_CARD_ITEMS) {
            Store.Conv old = list.remove(list.size() - 1);
            s.convs.remove(old.key);
        }
        if (list.isEmpty()) {
            cancelCard(ctx, cardKey);
            return false;
        }
        String src = sourceOfCard(cardKey);
        if (!s.isMirrored(ctx, src)) {
            // Not an app we handle (switched off, or no working helper): never draw it under
            // Latest First's name. Its own notifications show normally instead.
            Dbg.d("LatestFirst", "dropping card for unhandled app " + src);
            for (Store.Conv c : list) s.convs.remove(c.key);
            cancelCard(ctx, cardKey);
            return false;
        }
        if (news) s.peeked.remove(cardKey);
        if (alert) lastAlertAt.put(cardKey, android.os.SystemClock.uptimeMillis());
        boolean peek = s.peeked.contains(cardKey);

        // One card per app = an iPhone-style stack. The newest notification is on top.
        Store.Conv head = list.get(0);
        String pkg = head.pkg;
        CharSequence title = head.title != null ? head.title : label(ctx, pkg);
        CharSequence shortBody = head.messaging ? chatText(head, 200) : head.last().text;
        int more = list.size() - 1;

        // Post as the app's helper if there is one: then OxygenOS shows the real logo and name.
        String proxy = Proxies.forSource(ctx, pkg);
        // Always the high-priority channel, so cards are never ranked below other apps' urgent
        // notifications. Quiet updates are silenced per post (see the group setting below).
        String channel = alert ? (proxy != null ? Proxies.CHANNEL : CHANNEL_ID) : shownChannel(ctx, proxy);
        // Header: "WhatsApp · 2 more" (with a helper, the app name is already shown by the phone).
        String extra = more > 0 ? more + " more" : null;
        CharSequence sub = proxy != null ? extra : (extra == null ? label(ctx, pkg) : label(ctx, pkg) + " · " + extra);

        // Right-hand picture: the person's photo for chats; the app logo only when the left
        // icon can't show it (no helper app).
        Icon avatar = head.largeIcon != null ? shrink(ctx, head.largeIcon) : (proxy == null ? appIcon(ctx, pkg) : null);

        // iPhone flow:
        //   closed (default) -> ONE box: the newest message, older ones peeking out underneath.
        //   open (after a tap) -> every message is its OWN notification box, newest on top; the top
        //                         box carries "Show less" (folds them back into one) and "x" (clear).
        // Something new arrived: the stack starts fresh, closed. Unless it's open on screen right
        // now: then it stays open and the new message comes in as a new box on top (and buzzes).
        // (Keeping it open put the new box above everything, away from its header: Android ranks a
        // notification that just buzzed above all others. So a new message folds the stack.)
        boolean stayOpen = false;
        if (news && !stayOpen) {
            s.viewState.remove(cardKey);
            pages.remove(cardKey);
            java.util.LinkedHashSet<Integer> boxes = openIds.remove(cardKey);
            if (boxes != null) {
                // The open stack's boxes go now (incl. the bottom box on the app's own helper), so
                // the new card is the only one of ours on that helper: never merged.
                boxIds.remove(cardKey);
                idOverride.remove(cardKey);
                String px0 = Proxies.forSource(ctx, sourceOfCard(cardKey));
                for (int bid : boxes) cancelBox(ctx, px0, bid);
                fresh = true;
            }
        }
        if (news || !"open".equals(s.viewState.get(cardKey))) boxOffset.remove(cardKey);
        List<Item> allItems = items(list);
        if (nativeGroups(ctx)) return postGroup(ctx, cardKey, allItems, proxy, channel, alert);
        if ("open".equals(s.viewState.get(cardKey)))
            return postOpen(ctx, cardKey, allItems, proxy, shownChannel(ctx, proxy), stayOpen ? allItems.get(0).key : null);
        // Closed: 2 lines. Expanded (a tap on a long message, or the phone opening the top card
        // itself): the newest message in full. The banner is drawn the same way.
        RemoteViews small = stateView(ctx, cardKey, list, "stack", avatar);
        // Expanded (tap; the phone opens it in place): every message as its own row, name on top and
        // the text underneath. One message: that message in full.
        String vs = s.viewState.get(cardKey);
        String bigState = allItems.size() == 1 || openAsBoxes(ctx, cardKey) ? "full"
                : (vs != null && vs.startsWith("item:") ? vs : "list");
        RemoteViews big = stateView(ctx, cardKey, list, bigState, avatar);
        // Leftovers of older layouts: cleaned once per card while the app runs, not on every post
        // (that was dozens of system calls per message).
        boolean firstPost = cleaned.add(cardKey);
        if (firstPost) {
            cancelOne(ctx, proxy, groupSummaryId(cardKey));
            for (Item it : allItems) cancelOne(ctx, proxy, itemId(cardKey, it));
        }
        groupIds.remove(cardKey);
        RemoteViews heads = stateView(ctx, cardKey, list, "stack", avatar);
        // Taps are handled by the card's own content, so the shade stays open between taps.
        PendingIntent tap = null;
        boolean firstTapPeeks = true;

        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_HEAD, head.key);
        ex.putString(EX_PKG, pkg);
        ex.putParcelableArrayList(EX_DATA, slimData(ctx, list));
        // OxygenOS draws this as the round app logo on the left of the card; ask for the real app's logo.
        Icon logo = appIcon(ctx, pkg);
        if (logo != null) ex.putParcelable("oplus_small_icon", logo);

        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(sourceSmallIcon(ctx, head))
                .setSubText(sub)
                .setContentTitle(title)
                .setContentText(shortBody)
                .setCustomContentView(small)
                .setCustomBigContentView(big)
                .setCustomHeadsUpContentView(heads)
                .setWhen(head.lastTime())
                .setShowWhen(true)
                .setAutoCancel(!firstTapPeeks)
                .setContentIntent(tap)
                .setOnlyAlertOnce(!alert)
                .addExtras(ex);
        if (head.color != 0) b.setColor(head.color);
        // This one card *is* the app's stack. Android mutes a group member whose alert behaviour is
        // "summary", so quiet updates use that; new messages use "children" and buzz normally.
        b.setGroup("lf|" + cardKey)
                .setGroupAlertBehavior(alert ? Notification.GROUP_ALERT_CHILDREN : Notification.GROUP_ALERT_SUMMARY);
        if (head.messaging) b.setCategory(Notification.CATEGORY_MESSAGE);

        if (head.actions != null) {
            int n = 0;
            for (int i = 0; i < head.actions.length && n < 3; i++) {
                Notification.Action a = head.actions[i];
                if (a == null || a.actionIntent == null) continue;
                b.addAction(wrap(ctx, head, a, i));
                n++;
            }
        }

        Notification card = b.build();
        // OxygenOS orders the shade by when a notification was first posted, not by updates.
        // So for anything new, post a fresh copy (lands on top), then remove the old one.
        int oldId = cardId(cardKey);
        Integer oldGen = gens.get(cardKey);
        Integer oldOverride = idOverride.get(cardKey);
        // A quiet update of a card that isn't up (it comes back after being away) lands on top too.
        Long lastFresh = freshAt.get(cardKey);
        boolean landsNew = !fresh && !cardKey.equals(topCard) && !openIds.containsKey(cardKey)
                && (lastFresh == null || android.os.SystemClock.uptimeMillis() - lastFresh > 2000)
                && Boolean.FALSE.equals(MirrorService.isShowing(proxy == null ? ctx.getPackageName() : proxy, oldId));
        int id = fresh ? nextCardId(cardKey) : oldId;
        boolean ok = notify(ctx, proxy, id, card);
        if (!ok) {
            // Probably too big (huge photo / very long chat). Retry without the photo and buttons.
            b.setActions();
            b.setExtras(new Bundle()).addExtras(minimalExtras(cardKey, pkg));
            ok = notify(ctx, proxy, id, b.build());
        }
        if (!ok && fresh && id != oldId) {
            // The new copy didn't go up: the card stays where it was.
            if (oldGen == null) gens.remove(cardKey); else gens.put(cardKey, oldGen);
            if (oldOverride != null) idOverride.put(cardKey, oldOverride);
        }
        if (ok && fresh) {
            topCard = cardKey;
            freshAt.put(cardKey, android.os.SystemClock.uptimeMillis());
        }
        // A new message on another card that was updated in place: that card may now be above the
        // one we last posted fresh. Not sure any more. (Since 24 Dec only a top card is updated in
        // place for a new message, so this is a safety net.)
        else if (ok && news && !cardKey.equals(topCard)) topCard = null;
        if (ok && landsNew) {
            topCard = null;
            freshAt.put(cardKey, android.os.SystemClock.uptimeMillis());
            orderAfterFold(ctx, cardKey);
        }
        if (ok && alert) Buzz.expect(proxy == null ? ctx.getPackageName() : proxy, id);
        if (ok && fresh && id != oldId) {
            // The phone takes ~0.1 s to draw a new post but removes instantly: keep the old copy
            // up a moment so nothing blinks.
            final int gone = oldId;
            final String px = proxy;
            final Context app = ctx.getApplicationContext();
            main.postDelayed(() -> cancelOne(app, px, gone), SWAP_DELAY_MS);
        }
        // Folding an opened group: the bottom box has just turned back into the stack (same
        // notification, so it never left the screen); the boxes above it can go now.
        if (ok && openIds.containsKey(cardKey)) {
            final java.util.LinkedHashSet<Integer> boxes = openIds.remove(cardKey);
            boxIds.remove(cardKey);
            // The stack went back as a new notification (it was not its own bottom box): it landed
            // on top, above newer cards. Put those back above it (strict time order, 24 Dec).
            if (!boxes.contains(id)) orderAfterFold(ctx, cardKey);
            if (fresh) {
                final String px2 = proxy;
                final Context app2 = ctx.getApplicationContext();
                main.postDelayed(() -> {
                    for (int bid : boxes) if (bid != id) cancelBox(app2, px2, bid);
                }, SWAP_DELAY_MS);
            } else {
                for (int bid : boxes) if (bid != id) cancelBox(ctx, proxy, bid);
            }
            boxPkg.remove(id);
        }
        if (!ok) return false;
        checkNotMerged(ctx, cardKey, proxy, id);
        if (!firstPost) {
            trim(ctx);
            return true;
        }
        cleanupOldLayouts(ctx, proxy, pkg, list);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        // Clean up headers left by the older one-group-per-card layout.
        nm.cancel(summaryId(cardKey));
        if (proxy != null) {
            try {
                nm.cancelAsPackage(proxy, null, summaryId(cardKey));
            } catch (RuntimeException ignored) {
            }
            // A helper was installed after this card first appeared: drop our old copy.
            nm.cancel(cardId(cardKey));
            nm.cancel(appSummaryId(pkg));
        }
        trim(ctx);
        return true;
    }

    // ---------------------------------------------------------------- iPhone-style states

    static final String ACTION_STATE = "app.latestfirst.STATE";
    static final String EX_STATE = "app.latestfirst.STATE_VALUE";
    private static final int MAX_CARDS_SHOWN = 6;
    private static final long REVERT_AFTER_MS = 120_000;
    private static final HashMap<String, Runnable> reverts = new HashMap<>();

    /** A tap that switches the card to another state; the shade stays open. */
    private static PendingIntent stateTap(Context ctx, String cardKey, String state) {
        Intent i = new Intent(ctx, ActionReceiver.class)
                .setAction(ACTION_STATE)
                .setData(android.net.Uri.parse("lf://state/" + android.net.Uri.encode(cardKey) + "/" + android.net.Uri.encode(state)))
                .putExtra(EX_CARD, cardKey)
                .putExtra(EX_STATE, state);
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /**
     * What a tap that opens the app uses: the original notification's own action (that chat,
     * that article), handed straight to the phone. No in-between screen, so it opens instantly.
     * Cards of an app you open are cleared afterwards by the opened-app check.
     */
    static PendingIntent directOpen(Context ctx, Store.Conv c) {
        if (c.contentIntent != null) return c.contentIntent;
        PendingIntent li = launch(ctx, c.pkg);
        return li != null ? li : null;
    }

    /** Opens a chat / article from code (a tap that first came to us). */
    static void sendOpen(Context ctx, Store.Conv c) {
        PendingIntent pi = directOpen(ctx, c);
        if (pi == null) return;
        try {
            Bundle opts = null;
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                opts = android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
            }
            pi.send(ctx, 0, null, null, null, null, opts);
        } catch (PendingIntent.CanceledException e) {
            PendingIntent li = launch(ctx, c.pkg);
            try {
                if (li != null) li.send();
            } catch (PendingIntent.CanceledException ignored) {
            }
        }
    }

    /** The app last opened from one of our cards, and when (so opening it doesn't clear its other cards). */
    static volatile String tappedPkg;
    static volatile long tappedAt;

    /**
     * Opens one chat / email / article from its card. Only that one is cleared, and only after the
     * shade has closed (so nothing visibly disappears first). The app's other notifications stay.
     */
    static void openConv(Context ctx, String cardKey, Store.Conv c) {
        Context app = ctx.getApplicationContext();
        tappedPkg = c.pkg;
        tappedAt = System.currentTimeMillis();
        sendOpen(app, c);
        ShadeHelper.closeShade();
        main.postDelayed(() -> {
            Store s = Store.get(app);
            Store.Conv now = s.convs.get(c.key);
            if (now != null) removeConvs(app, java.util.Collections.singletonList(now));
        }, 800);
    }

    /** The final tap: opens exactly that chat / article and clears it from the stack. */
    private static PendingIntent openTap(Context ctx, String cardKey, Store.Conv c) {
        Intent i = new Intent(ctx, OpenActivity.class)
                .setData(android.net.Uri.parse("lf://open/" + android.net.Uri.encode(c.key)))
                .putExtra(EX_CARD, cardKey)
                .putExtra(OpenActivity.EX_CONV, c.key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Design of the closed stack (see stateView). A demo can try several side by side. */
    static final HashMap<String, Integer> styleOverride = new HashMap<>();

    static int stackStyle(Context ctx, String cardKey) {
        Integer o = styleOverride.get(cardKey);
        if (o != null) return o;
        return ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).getInt("style", 1);
    }

    /** Text the shade helper looks for to find this card on screen. */
    static String marker(String cardKey) {
        return "Latest First stack " + Integer.toHexString(cardKey.hashCode());
    }

    static String itemMarker(String itemKey) {
        return "Latest First item " + Integer.toHexString(itemKey.hashCode());
    }

    // ---------------------------------------------------------------- opened group: one box per message

    static final String EX_ITEM = "app.latestfirst.ITEM";
    private static final int MAX_OPEN = 40; // all of them (Android allows ~50 notifications per app)
    /** Notification ids of the separate boxes currently shown for each opened group. */
    private static final HashMap<String, java.util.LinkedHashSet<Integer>> openIds = new HashMap<>();

    static int itemId(String cardKey, Item it) {
        return ("item|" + cardKey + "|" + it.key).hashCode();
    }

    /** Opened group: each message as its own notification, newest on top. */
    private static boolean postOpen(Context ctx, String cardKey, List<Item> all, String proxy, String channel, String buzzKey) {
        // Known to be the top card? Only then may it open in place (see OpenPlace).
        boolean onTop = cardKey.equals(topCard);
        topCard = null; // boxes go up as new notifications
        List<String> fam = Proxies.family(ctx, sourceOfCard(cardKey));
        if (fam.size() >= 3) return postOpenFamily(ctx, cardKey, all, proxy, fam, buzzKey, onTop);
        int n = Math.min(MAX_OPEN, all.size());
        int rest = all.size() - n;
        long base = all.get(0).time();
        java.util.LinkedHashMap<String, Integer> prev = boxIds.get(cardKey);
        boolean first = prev == null || prev.isEmpty();
        // The stack's own notification normally becomes the bottom box (it changes in place). Not
        // if it buzzed a moment ago: Android keeps a just-buzzed notification at the very top for
        // ~10 s, so the oldest message would sit above everything. Then every box is new.
        final int cardNow = cardId(cardKey);
        Long alerted = lastAlertAt.get(cardKey);
        // A stack lower in the shade is not adopted either: its new boxes would land on top and
        // leave it behind, with other apps' cards in between (the split stack).
        boolean adopt = OpenPlace.stackBecomesBottomBox(first, 0, alerted, android.os.SystemClock.uptimeMillis(), onTop);
        if (prev == null) prev = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, Integer> next = new java.util.LinkedHashMap<>();
        boolean ok = false;
        // Oldest first, so the newest ends up on top. The first time, the stack's own notification
        // becomes the bottom (oldest) box: it changes in place instead of vanishing, and the newer
        // boxes slide in above it. Boxes that already exist are updated in place.
        // Android 16 merges an app's loose notifications into one phone-drawn group (one-line rows)
        // once a package has a few of them. So the boxes are spread over the helper apps, at most
        // two per package; they look the same (we draw them), only the carrier differs.
        for (int i = n - 1; i >= 0; i--) {
            Item it = all.get(i);
            Integer id = prev.get(it.key);
            if (id == null) {
                if (adopt && i == n - 1) {
                    id = cardNow;
                    boxPkg.put(id, proxy == null ? "" : proxy);
                } else {
                    id = itemId(cardKey, it);
                }
            }
            String carrier;
            String was = boxPkg.get(id);
            if (was == null || (!was.isEmpty() && badCarriers(ctx).contains(was))) {
                // New box, or its helper turned out to be switched off: pick a (new) carrier.
                if (was != null && !was.isEmpty()) cancelOne(ctx, was, id);
                carrier = pickCarrier(ctx, proxy);
                boxPkg.put(id, carrier == null ? "" : carrier);
            } else {
                carrier = was.isEmpty() ? null : was;
            }
            boolean buzz = it.key.equals(buzzKey) && !prev.containsKey(it.key);
            next.put(it.key, id);
            Notification bn = itemNotification(ctx, cardKey, it, buzz
                    ? (carrier == null ? CHANNEL_ID : Proxies.CHANNEL) : shownChannel(ctx, carrier),
                    false, i == n - 1 ? rest : 0, base - i, buzz);
            boolean posted = notify(ctx, carrier, id, bn);
            if (posted && carrier != null && !carrier.equals(proxy)) watchBox(ctx, cardKey, carrier, id);
            ok |= posted;
        }
        // The group's header ("WhatsApp  Show less  x") is its own slim box, on top.
        int hid = headerId(cardKey);
        String hc;
        String hwas = boxPkg.get(hid);
        if (hwas == null || (!hwas.isEmpty() && badCarriers(ctx).contains(hwas))) {
            if (hwas != null && !hwas.isEmpty()) cancelOne(ctx, hwas, hid);
            hc = pickCarrier(ctx, proxy);
            boxPkg.put(hid, hc == null ? "" : hc);
        } else {
            hc = hwas.isEmpty() ? null : hwas;
        }
        if (notify(ctx, hc, hid, headerNotification(ctx, cardKey, all.get(0).conv,
                shownChannel(ctx, hc), base + 1)) && hc != null && !hc.equals(proxy))
            watchBox(ctx, cardKey, hc, hid);
        // Boxes whose message is gone (cleared) are removed.
        for (Integer old : prev.values()) if (!next.containsValue(old)) cancelBox(ctx, proxy, old);
        boxIds.put(cardKey, next);
        // "Show less" folds the group back into its bottom box (same notification, in place).
        int bottom = next.get(all.get(n - 1).key);
        if (bottom == cardNow) {
            idOverride.put(cardKey, bottom);
        } else {
            // The stack wasn't adopted as a box: it goes now that the boxes are up.
            idOverride.remove(cardKey);
            if (first) cancelOne(ctx, proxy, cardNow);
        }
        java.util.LinkedHashSet<Integer> ids = new java.util.LinkedHashSet<>(next.values());
        ids.add(hid);
        openIds.put(cardKey, ids);
        trim(ctx);
        return ok;
    }

    /** Opened stack, page offset (first message shown) and how many boxes the last page held. */
    private static final HashMap<String, Integer> boxOffset = new HashMap<>();
    private static final HashMap<String, Integer> boxPageSize = new HashMap<>();
    /** Cards whose boxes are being paged: reuse the same notifications (no add/remove, nothing moves). */
    private static final java.util.HashSet<String> pagedNow = new java.util.HashSet<>();

    /**
     * Opened stack, one box per message, spread over the app's OWN helpers (all carry its name and
     * logo), one notification per helper: Android 16 merges a package's notifications into one-line
     * rows once it holds two, so one each means never merged. The main helper keeps only the stack
     * (which becomes the bottom box); the header sits on an extra helper. "N more" on the last box
     * pages to the next messages.
     */
    private static boolean postOpenFamily(Context ctx, String cardKey, List<Item> all, String proxy,
                                          List<String> fam, String buzzKey, boolean onTop) {
        java.util.LinkedHashMap<String, Integer> prev = boxIds.get(cardKey);
        boolean first = prev == null || prev.isEmpty();
        if (prev == null) prev = new java.util.LinkedHashMap<>();
        final int cardNow = cardId(cardKey);
        Long alerted = lastAlertAt.get(cardKey);
        java.util.Set<String> bad = badCarriers(ctx);
        java.util.List<String> extras = new java.util.ArrayList<>();
        for (int i = 1; i < fam.size(); i++) if (!bad.contains(fam.get(i))) extras.add(fam.get(i));
        Integer offObj = boxOffset.get(cardKey);
        int off = offObj == null ? 0 : offObj;
        if (off >= all.size()) off = 0;
        // The stack itself turns into the bottom box (in place) on the first page, unless it just
        // buzzed (Android keeps a just-buzzed notification on top for ~10 s).
        boolean positional = pagedNow.remove(cardKey) && !first;
        // Paging keeps the same boxes, bottom first. The stack becomes the bottom box on the first
        // page unless it just buzzed, and stays it for as long as the group is open.
        java.util.List<Integer> slots = new java.util.ArrayList<>(prev.values());
        boolean bottomOnMain = positional ? slots.contains(cardNow) : prev.containsValue(cardNow)
                || OpenPlace.stackBecomesBottomBox(first, off, alerted, android.os.SystemClock.uptimeMillis(), onTop);
        int cap = Math.max(1, extras.size() - 1 + (bottomOnMain ? 1 : 0)); // one extra keeps the header
        // The last page is a full one (it repeats a few newer messages): no box is removed, so
        // nothing moves and the older ones appear in the bottom boxes, where the tap was. A page
        // of only the leftovers removed most boxes, and this phone left the rest far apart.
        off = Math.min(off, Math.max(0, all.size() - cap));
        java.util.List<Item> page = all.subList(off, Math.min(all.size(), off + cap));
        int n = page.size();
        int rest = all.size() - off - n;           // older messages after this page
        int footer = rest > 0 ? rest : (off > 0 ? -1 : 0); // -1 = "Back to newest"
        boxPageSize.put(cardKey, n);
        long base = all.get(0).time();

        // Which notification each shown message lives in.
        java.util.LinkedHashMap<String, Integer> next = new java.util.LinkedHashMap<>();
        if (positional) {
            java.util.HashSet<Integer> taken = new java.util.HashSet<>(slots);
            for (int i = n - 1; i >= 0; i--) {
                int pos = n - 1 - i;
                int id;
                if (pos < slots.size()) id = slots.get(pos);
                else {
                    id = itemId(cardKey, page.get(i));
                    while (!taken.add(id)) id++;
                }
                next.put(page.get(i).key, id);
            }
        }
        for (int i = n - 1; i >= 0 && !positional; i--) {
            Item it = page.get(i);
            Integer id;
            if (bottomOnMain && i == n - 1) {
                id = cardNow; // the stack's own notification is the bottom box
            } else {
                id = prev.get(it.key);
                if (id == null || id == cardNow) id = itemId(cardKey, it);
            }
            next.put(it.key, id);
        }
        // Boxes no longer shown go FIRST, so their helpers are free (never two in one helper).
        for (Integer old : prev.values()) if (!next.containsValue(old)) cancelBox(ctx, proxy, old);
        int hid = headerId(cardKey);
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (int id : next.values()) {
            String c = boxPkg.get(id);
            if (id == cardNow) boxPkg.put(id, proxy == null ? "" : proxy);
            else if (c != null && extras.contains(c) && used.add(c)) continue;
            else if (c != null) {
                cancelOne(ctx, c.isEmpty() ? null : c, id);
                boxPkg.remove(id);
            }
        }
        String hc = boxPkg.get(hid);
        if (hc != null && (!extras.contains(hc) || !used.add(hc))) {
            cancelOne(ctx, hc.isEmpty() ? null : hc, hid);
            boxPkg.remove(hid);
            hc = null;
        }
        boolean ok = false;
        int bottomId = next.isEmpty() ? -1 : next.get(page.get(n - 1).key);
        for (int i = n - 1; i >= 0; i--) {
            Item it = page.get(i);
            int id = next.get(it.key);
            String carrier;
            if (id == cardNow) carrier = proxy;
            else {
                carrier = boxPkg.get(id);
                if (carrier == null) {
                    for (String e : extras) if (!used.contains(e)) { carrier = e; break; }
                    if (carrier == null) { next.remove(it.key); continue; } // no free helper
                    used.add(carrier);
                    boxPkg.put(id, carrier);
                }
            }
            boolean buzz = it.key.equals(buzzKey) && !prev.containsKey(it.key);
            Notification bn = itemNotification(ctx, cardKey, it, buzz ? Proxies.CHANNEL : shownChannel(ctx, carrier),
                    false, id == bottomId ? footer : 0, base - (off + i), buzz);
            boolean posted = notify(ctx, carrier, id, bn);
            if (posted && carrier != null && !carrier.equals(proxy)) watchBox(ctx, cardKey, carrier, id);
            ok |= posted;
        }
        if (hc == null) {
            for (String e : extras) if (!used.contains(e)) { hc = e; break; }
            if (hc != null) {
                used.add(hc);
                boxPkg.put(hid, hc);
            }
        }
        if (hc != null && notify(ctx, hc, hid, headerNotification(ctx, cardKey, all.get(0).conv,
                shownChannel(ctx, hc), base + 1))) watchBox(ctx, cardKey, hc, hid);
        boxIds.put(cardKey, next);
        if (next.containsValue(cardNow)) {
            idOverride.put(cardKey, cardNow);
        } else {
            idOverride.remove(cardKey);
            if (first || prev.containsValue(cardNow)) cancelOne(ctx, proxy, cardNow);
        }
        java.util.LinkedHashSet<Integer> ids = new java.util.LinkedHashSet<>(next.values());
        if (hc != null) ids.add(hid);
        openIds.put(cardKey, ids);
        Dbg.d("LatestFirst", "opened " + cardKey + " as " + n + " boxes (from " + off + ", " + rest + " more) over " + used.size() + " helpers");
        return ok;
    }

    // ---------------------------------------------------------------- spreading boxes over helpers

    private static final HashMap<String, Long> lastUnmerge = new HashMap<>();
    /** When each stack last buzzed (see postOpen). */
    private static final HashMap<String, Long> lastAlertAt = new HashMap<>();

    /**
     * Android 16 may pull a card into one of its own groups (one-line rows) when its package holds
     * a group like that already. A moment after posting, check; if so, take the card out and post
     * it afresh (at most once every 10 s per card).
     */
    private static void checkNotMerged(Context ctx, String cardKey, String proxy, int id) {
        if (!mayMerge(ctx)) return;
        final Context app = ctx.getApplicationContext();
        final String pkgUsed = proxy != null ? proxy : app.getPackageName();
        main.postDelayed(() -> {
            if ("open".equals(Store.get(app).viewState.get(cardKey)) || cardId(cardKey) != id) return;
            if (!MirrorService.aggregated(pkgUsed).contains(id)) return;
            long now = android.os.SystemClock.uptimeMillis();
            Long last = lastUnmerge.get(cardKey);
            if (last != null && now - last < 10_000) return;
            lastUnmerge.put(cardKey, now);
            Dbg.d("LatestFirst", "card was merged by Android, re-posting: " + cardKey);
            cancelOne(app, proxy, id);
            idOverride.remove(cardKey);
            main.postDelayed(() -> {
                if (!convsOfCard(Store.get(app), cardKey).isEmpty()) postCard(app, cardKey, false, true);
            }, 400);
        }, 1500);
    }

    /** Most of our notifications one package may hold before Android 16 merges them. */
    private static final int PER_PACKAGE = 2;
    /** Which package each separate box was posted as ("" = Latest First itself). */
    private static final HashMap<Integer, String> boxPkg = new HashMap<>();
    /** Boxes just posted on another helper, not yet seen showing ("pkg|id"). */
    private static final java.util.HashSet<String> unseen = new java.util.HashSet<>();
    private static java.util.ArrayList<String> carrierCache;
    private static long carrierCacheTime;

    /** The listener saw one of our notifications appear. */
    static void boxShown(String pkg, int id) {
        unseen.remove(pkg + "|" + id);
    }

    private static final long BAD_FOR_MS = 6 * 60 * 60_000L;

    /** Helpers whose notifications recently failed to appear ("pkg|until" entries, kept 6 h). */
    private static java.util.Set<String> badCarriers(Context ctx) {
        java.util.Set<String> out = new java.util.HashSet<>();
        long now = System.currentTimeMillis();
        for (String e : ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE)
                .getStringSet("bad_carriers3", java.util.Collections.emptySet())) {
            int i = e.lastIndexOf('|');
            if (i <= 0) continue;
            try {
                if (Long.parseLong(e.substring(i + 1)) > now) out.add(e.substring(0, i));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    static void resetBadHelpers(Context ctx) {
        ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).edit()
                .remove("bad_carriers3").remove("bad_carriers2").apply();
        Dbg.d("LatestFirst", "bad helper list cleared");
    }

    /** If a box never shows up, that helper's notifications are off: never use it again. */
    private static void watchBox(Context ctx, String cardKey, String carrier, int id) {
        final String k = carrier + "|" + id;
        unseen.add(k);
        final Context app = ctx.getApplicationContext();
        main.postDelayed(() -> {
            // Only if the phone never showed it at all (no "posted" event) and we still want it:
            // a box we removed ourselves (page, Show less, swipe) says nothing about the helper.
            boolean neverShown = unseen.remove(k);
            java.util.LinkedHashSet<Integer> want = openIds.get(cardKey);
            if (!neverShown || want == null || !want.contains(id)) return;
            if (!Boolean.FALSE.equals(MirrorService.isShowing(carrier, id))) return; // showing / unknown
            android.content.SharedPreferences p = app.getSharedPreferences("lf_style", Context.MODE_PRIVATE);
            java.util.Set<String> bad = new java.util.HashSet<>(p.getStringSet("bad_carriers3", java.util.Collections.emptySet()));
            if (badCarriers(app).contains(carrier)) return;
            bad.removeIf(e -> e.startsWith(carrier + "|"));
            bad.add(carrier + "|" + (System.currentTimeMillis() + BAD_FOR_MS));
            p.edit().putStringSet("bad_carriers3", bad).apply();
            Dbg.d("LatestFirst", "helper doesn't show notifications: " + carrier);
            if ("open".equals(Store.get(app).viewState.get(cardKey))) postCard(app, cardKey, false);
        }, 1500);
    }

    /** Installed helpers we may post as (any app's helper will do: the box is drawn by us). */
    private static java.util.List<String> carriers(Context ctx) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (carrierCache != null && now - carrierCacheTime < 60_000) return carrierCache;
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        try {
            for (android.content.pm.PackageInfo pi : ctx.getPackageManager().getInstalledPackages(0)) {
                if (!Proxies.isProxy(pi.packageName) || pi.getLongVersionCode() < 3) continue;
                try {
                    if (nm.canNotifyAsPackage(pi.packageName)) out.add(pi.packageName);
                } catch (RuntimeException ignored) {
                }
            }
        } catch (RuntimeException ignored) {
        }
        java.util.Collections.sort(out);
        carrierCache = out;
        carrierCacheTime = now;
        return out;
    }

    /** Boxes stay with their own app's helper: never another app's (see notify()). */
    private static String pickCarrier(Context ctx, String own) {
        return own;
    }

    /** Removes one box from whichever package carries it. */
    private static void cancelBox(Context ctx, String own, int id) {
        String c = boxPkg.remove(id);
        cancelOne(ctx, c == null ? own : (c.isEmpty() ? null : c), id);
    }

    // ---------------------------------------------------------------- the phone's own groups

    static final String EX_GROUP_SUMMARY = "app.latestfirst.GROUP_SUMMARY";
    private static final int MAX_CHILDREN = 8;
    /** For each app: which messages are posted (item key -> notification id) and what they showed. */
    private static final HashMap<String, java.util.LinkedHashMap<String, Integer>> groupIds = new HashMap<>();
    private static final HashMap<String, HashMap<String, Integer>> groupLooks = new HashMap<>();

    /** Opening a stack splits it into separate notification boxes (one per message, up to 6). */
    /** Opening this card splits it into one box per message: possible when its app has extra helpers. */
    static boolean openAsBoxes(Context ctx, String cardKey) {
        return openAsBoxes(ctx) || Proxies.family(ctx, sourceOfCard(cardKey)).size() >= 3;
    }

    static boolean anyOpen() {
        return !openIds.isEmpty();
    }

    static boolean openAsBoxes(Context ctx) {
        // Off: separate boxes need other apps' helpers to carry them (Android 16 merges several from
        // one app), which showed wrong app icons/names. A tap now opens the card in place instead.
        return ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).getBoolean("open_boxes2", false);
    }

    static boolean nativeGroups(Context ctx) {
        return ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).getBoolean("native_groups", false);
    }

    static int groupSummaryId(String cardKey) {
        return ("gsum|" + cardKey).hashCode();
    }

    /**
     * Every message is its own notification inside the app's group; the phone stacks them, opens
     * and closes the group with its own animation, and keeps it in place. Nothing is re-posted when
     * you tap, and a message is only redrawn when it actually changed.
     */
    private static boolean postGroup(Context ctx, String cardKey, List<Item> all, String proxy, String channel, boolean alert) {
        int n = Math.min(MAX_CHILDREN, all.size());
        String group = "lfg|" + cardKey;
        java.util.LinkedHashMap<String, Integer> prev = groupIds.get(cardKey);
        if (prev == null) prev = new java.util.LinkedHashMap<>();
        HashMap<String, Integer> looks = groupLooks.get(cardKey);
        if (looks == null) looks = new HashMap<>();
        java.util.LinkedHashMap<String, Integer> next = new java.util.LinkedHashMap<>();
        boolean ok = false;
        // The phone lists a group's most recently posted messages first. Normally the new message is
        // also the newest, so posting it is enough. If an older one shows up after newer ones, post
        // the whole group again, oldest first, so it reads newest-first.
        long newestKept = Long.MIN_VALUE, oldestNew = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            Item it = all.get(i);
            Integer was = looks.get(it.key);
            boolean same = was != null && was == lookOf(it) && prev.containsKey(it.key);
            if (same) newestKept = Math.max(newestKept, it.time());
            else oldestNew = Math.min(oldestNew, it.time());
        }
        if (oldestNew < newestKept) looks.clear();
        // Oldest first; only the newest message may buzz, and only if it's new.
        for (int i = n - 1; i >= 0; i--) {
            Item it = all.get(i);
            int id = itemId(cardKey, it);
            next.put(it.key, id);
            int look = lookOf(it);
            Integer was = looks.get(it.key);
            if (was != null && was == look && prev.containsKey(it.key)) {
                ok = true;
                continue; // unchanged: leave it exactly where it is
            }
            boolean buzz = alert && i == 0 && !prev.containsKey(it.key);
            if (notify(ctx, proxy, id, childNotification(ctx, cardKey, it, channel, group, buzz))) {
                looks.put(it.key, look);
                ok = true;
            }
        }
        // The group's own entry: the phone shows it as the closed stack (logo, newest time).
        Item head = all.get(0);
        Notification sumN = groupSummary(ctx, cardKey, all, channel, group);
        if (ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).getBoolean("summary_card", true)) {
            // Ask the phone to draw the closed group as our card: name on its own line, message below.
            RemoteViews card = stateView(ctx, cardKey, convsOfCard(Store.get(ctx), cardKey), "stack", null);
            card.setOnClickPendingIntent(R.id.stack_root, null); // a tap opens the group (the phone's own)
            sumN.contentView = card;
            sumN.bigContentView = card;
        }
        notify(ctx, proxy, groupSummaryId(cardKey), sumN);
        for (java.util.Map.Entry<String, Integer> e : prev.entrySet()) {
            if (!next.containsKey(e.getKey())) {
                cancelOne(ctx, proxy, e.getValue());
                looks.remove(e.getKey());
            }
        }
        groupIds.put(cardKey, next);
        groupLooks.put(cardKey, looks);
        // Leftovers from the separate-box design.
        cancelOne(ctx, proxy, cardId(cardKey));
        cancelOne(ctx, proxy, headerId(cardKey));
        java.util.LinkedHashSet<Integer> boxes = openIds.remove(cardKey);
        if (boxes != null) for (int b : boxes) if (!next.containsValue(b)) cancelOne(ctx, proxy, b);
        trim(ctx);
        return ok;
    }

    private static int lookOf(Item it) {
        Store.Conv c = it.conv;
        return java.util.Objects.hash(it.key, c.title == null ? null : c.title.toString(),
                it.msg == null || it.msg.text == null ? null : it.msg.text.toString(), it.time() / 60_000);
    }

    private static Notification childNotification(Context ctx, String cardKey, Item it, String channel, String group, boolean buzz) {
        Store.Conv c = it.conv;
        boolean more = hasMore(it);
        RemoteViews small = oneView(ctx, cardKey, it, false, false, 0, !more, false);
        RemoteViews big = oneView(ctx, cardKey, it, false, more, 0, true, true);
        small.setViewVisibility(R.id.clear, View.GONE);
        big.setViewVisibility(R.id.clear, View.GONE);
        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_PKG, c.pkg);
        ex.putString(EX_ITEM, it.key);
        ArrayList<Bundle> data = new ArrayList<>();
        data.add(c.toBundle());
        ex.putParcelableArrayList(EX_DATA, data);
        Icon logo = appIcon(ctx, c.pkg);
        if (logo != null) ex.putParcelable("oplus_small_icon", logo);
        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(sourceSmallIcon(ctx, c))
                .setContentTitle(c.title != null ? c.title : label(ctx, c.pkg))
                .setContentText(it.msg == null ? "" : it.msg.text)
                .setCustomContentView(small)
                .setCustomBigContentView(big)
                .setCustomHeadsUpContentView(small)
                .setWhen(it.time())
                .setShowWhen(true)
                .setOnlyAlertOnce(!buzz)
                .setGroup(group)
                .setSortKey(sortKey(it.time()))
                // Only a brand-new message buzzes; redraws are silent.
                .setGroupAlertBehavior(buzz ? Notification.GROUP_ALERT_CHILDREN : Notification.GROUP_ALERT_SUMMARY)
                .addExtras(ex);
        if (c.color != 0) b.setColor(c.color);
        if (c.messaging) b.setCategory(Notification.CATEGORY_MESSAGE);
        if (c.actions != null) {
            int k = 0;
            for (int i = 0; i < c.actions.length && k < 3; i++) {
                Notification.Action a = c.actions[i];
                if (a == null || a.actionIntent == null) continue;
                b.addAction(wrap(ctx, c, a, i));
                k++;
            }
        }
        return b.build();
    }

    private static Notification groupSummary(Context ctx, String cardKey, List<Item> all, String channel, String group) {
        Item head = all.get(0);
        Store.Conv c = head.conv;
        Notification.InboxStyle inbox = new Notification.InboxStyle();
        for (int i = 0; i < all.size() && i < 5; i++) {
            Item it = all.get(i);
            SpannableStringBuilder sb = new SpannableStringBuilder(it.conv.title != null ? it.conv.title : "");
            sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (it.msg != null) sb.append("  ").append(it.msg.text);
            inbox.addLine(sb);
        }
        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_PKG, c.pkg);
        ex.putBoolean(EX_GROUP_SUMMARY, true);
        Icon logo = appIcon(ctx, c.pkg);
        if (logo != null) ex.putParcelable("oplus_small_icon", logo);
        return new Notification.Builder(ctx, channel)
                .setSmallIcon(sourceSmallIcon(ctx, c))
                .setContentTitle(c.title != null ? c.title : label(ctx, c.pkg))
                .setContentText(head.msg == null ? "" : head.msg.text)
                .setStyle(inbox)
                .setWhen(head.time())   // the newest message's time, shown on the closed group
                .setShowWhen(true)
                .setNumber(0)
                .setGroup(group)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setOnlyAlertOnce(true)
                .addExtras(ex)
                .build();
    }

    /** Removes everything a group posted (summary + messages). */
    private static void cancelGroup(Context ctx, String cardKey, String proxy) {
        java.util.LinkedHashMap<String, Integer> ids = groupIds.remove(cardKey);
        groupLooks.remove(cardKey);
        if (ids != null) for (int id : ids.values()) cancelOne(ctx, proxy, id);
        cancelOne(ctx, proxy, groupSummaryId(cardKey));
    }

    static final String EX_HEADER = "app.latestfirst.HEADER";

    static int headerId(String cardKey) {
        return ("head|" + cardKey).hashCode();
    }

    private static Notification headerNotification(Context ctx, String cardKey, Store.Conv c, String channel, long when) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.lf_head);
        v.setTextViewText(R.id.one_app, label(ctx, c.pkg));
        v.setOnClickPendingIntent(R.id.one_less, stateTap(ctx, cardKey, "stack"));
        boolean ask = askClear.contains(cardKey);
        v.setTextViewText(R.id.one_clear_all, ask ? "Clear" : "✕");
        v.setOnClickPendingIntent(R.id.one_clear_all, stateTap(ctx, cardKey, ask ? "clearall" : "clearask"));
        // Tapping the header itself also folds the group, like iPhone.
        v.setOnClickPendingIntent(R.id.head_root, stateTap(ctx, cardKey, "stack"));
        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_PKG, c.pkg);
        ex.putBoolean(EX_HEADER, true);
        Icon logo = appIcon(ctx, c.pkg);
        if (logo != null) ex.putParcelable("oplus_small_icon", logo);
        return new Notification.Builder(ctx, channel)
                .setSmallIcon(sourceSmallIcon(ctx, c))
                .setContentTitle(label(ctx, c.pkg))
                .setCustomContentView(v)
                .setWhen(when)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setGroup("lf|" + cardKey + "|head")
                // Its own one-member group *with* a summary (itself): Android 16's force grouping
                // otherwise merges summary-less groups into one phone-drawn group. Silent.
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .addExtras(ex)
                .build();
    }

    /** Removes the separate boxes of an opened group, except {@code keep}. */
    private static void cancelItems(Context ctx, String cardKey, String proxy, java.util.Set<Integer> keep) {
        java.util.LinkedHashSet<Integer> prev = openIds.get(cardKey);
        if (prev == null) return;
        for (int id : prev) if (!keep.contains(id)) cancelBox(ctx, proxy, id);
        if (keep.isEmpty()) openIds.remove(cardKey);
    }

    private static void cancelOne(Context ctx, String proxy, int id) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        try {
            if (proxy != null) nm.cancelAsPackage(proxy, null, id);
            else nm.cancel(id);
        } catch (RuntimeException ignored) {
        }
    }

    /** True when a message is longer than the two lines a closed box shows. */
    private static boolean hasMore(Item it) {
        if (it.msg == null || it.msg.text == null) return false;
        String t = it.msg.text.toString();
        int len = t.length() + (it.conv.groupChat ? 25 : 0);
        return len > 70 || t.indexOf('\n') >= 0;
    }

    private static Notification itemNotification(Context ctx, String cardKey, Item it, String channel,
                                                 boolean top, int rest, long when, boolean buzz) {
        Store.Conv c = it.conv;
        // (The box with the "older" button shows one message line, so shorter texts are cut there.)
        boolean more = hasMore(it)
                || (rest != 0 && it.msg != null && it.msg.text != null && it.msg.text.length() > 32);
        // Closed box = 2 lines. If there's more, a tap opens this box in place to show all of it;
        // the next tap (or the first, if it all fits already) opens the app.
        RemoteViews small = oneView(ctx, cardKey, it, top, false, rest, !more, false);
        RemoteViews big = oneView(ctx, cardKey, it, top, more, rest, true, true);
        // Opened boxes: just the time in the top-right corner, no "x" (swipe clears one).
        small.setViewVisibility(R.id.clear, View.GONE);
        big.setViewVisibility(R.id.clear, View.GONE);
        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_PKG, c.pkg);
        ex.putString(EX_ITEM, it.key);
        Icon logo = appIcon(ctx, c.pkg);
        if (logo != null) ex.putParcelable("oplus_small_icon", logo);
        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(sourceSmallIcon(ctx, c))
                .setContentTitle(c.title != null ? c.title : label(ctx, c.pkg))
                .setContentText(it.msg == null ? "" : it.msg.text)
                .setCustomContentView(small)
                .setCustomBigContentView(big)
                .setWhen(when)
                .setShowWhen(false)
                .setOnlyAlertOnce(!buzz)
                // Own group per box, and the box is that group's summary: Android 16's force
                // grouping merges summary-less groups into one phone-drawn group (one-line rows).
                // Silent: this isn't new.
                .setGroup("lf|" + cardKey + "|" + it.key)
                .setGroupSummary(true)
                .setGroupAlertBehavior(buzz ? Notification.GROUP_ALERT_SUMMARY : Notification.GROUP_ALERT_CHILDREN)
                .addExtras(ex);
        if (c.color != 0) b.setColor(c.color);
        if (c.messaging) b.setCategory(Notification.CATEGORY_MESSAGE);
        if (c.actions != null) {
            int n = 0;
            for (int i = 0; i < c.actions.length && n < 3; i++) {
                Notification.Action a = c.actions[i];
                if (a == null || a.actionIntent == null) continue;
                b.addAction(wrap(ctx, c, a, i));
                n++;
            }
        }
        return b.build();
    }

    /** One message in its own box (also used for the pop-up banner). */
    private static RemoteViews oneView(Context ctx, String cardKey, Item it, boolean header, boolean full,
                                       int rest, boolean tapOpens, boolean expanded) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.lf_one);
        // Opened in full: only as many lines as fit under the title (the phone caps an expanded
        // notification's height; anything taller got pushed up and the title disappeared).
        if (!expanded) v.setViewVisibility(R.id.spam_button, View.GONE);
        int chrome = 24 + (rest != 0 ? 30 : 0) + (header ? 40 : 0)
                + (expanded && spamButton(ctx, v, cardKey, it) ? SPAM_DP : 0);
        // With the button under it, the closed box has room for one message line (the phone cuts a
        // closed box off at about 106 dp); a group chat still gets the person's line above it.
        boolean button = rest > 0 || rest == -1;
        fill(ctx, v, BASE, it, appIcon(ctx, it.conv.pkg), full ? fullLines(ctx, it, chrome) : button ? 1 : 2, full);
        float dp = ctx.getResources().getDisplayMetrics().density;
        v.setViewPadding(R.id.one_root, Math.round(16 * dp), Math.round((button ? 8 : 12) * dp),
                Math.round(14 * dp), Math.round((button ? 4 : 12) * dp));
        v.setViewVisibility(R.id.one_header, header ? View.VISIBLE : View.GONE);
        if (header) {
            v.setTextViewText(R.id.one_app, label(ctx, it.conv.pkg));
            v.setOnClickPendingIntent(R.id.one_less, stateTap(ctx, cardKey, "stack"));
            boolean ask = askClear.contains(cardKey);
            v.setTextViewText(R.id.one_clear_all, ask ? "Clear" : "✕");
            v.setOnClickPendingIntent(R.id.one_clear_all, stateTap(ctx, cardKey, ask ? "clearall" : "clearask"));
        }
        v.setOnClickPendingIntent(R.id.clear, stateTap(ctx, cardKey, "clear:" + it.key));
        v.setContentDescription(R.id.one_root, itemMarker(it.key));
        v.setOnClickPendingIntent(R.id.one_root, tapOpens || !ShadeHelper.available(ctx)
                ? openTap(ctx, cardKey, it.conv) : stateTap(ctx, cardKey, "full:" + it.key));
        if (button) {
            v.setTextViewText(R.id.one_more, rest == -1 ? "⌃ Back to newest"
                    : "Show " + rest + (rest == 1 ? " older notification ⌄" : " older notifications ⌄"));
            v.setViewVisibility(R.id.one_more, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.one_more, stateTap(ctx, cardKey, "boxpage"));
        } else {
            v.setViewVisibility(R.id.one_more, View.GONE);
        }
        return v;
    }

    private static final int[][] CHAT_ROWS = {
            {R.id.c1_row, R.id.c1_icon, R.id.c1_title, R.id.c1_time, R.id.c1_body, R.id.c1_clear, R.id.c1_who},
            {R.id.c2_row, R.id.c2_icon, R.id.c2_title, R.id.c2_time, R.id.c2_body, R.id.c2_clear, R.id.c2_who},
            {R.id.c3_row, R.id.c3_icon, R.id.c3_title, R.id.c3_time, R.id.c3_body, R.id.c3_clear, R.id.c3_who},
            {R.id.c4_row, R.id.c4_icon, R.id.c4_title, R.id.c4_time, R.id.c4_body, R.id.c4_clear, R.id.c4_who},
            {R.id.c5_row, R.id.c5_icon, R.id.c5_title, R.id.c5_time, R.id.c5_body, R.id.c5_clear, R.id.c5_who},
    };

    /**
     * Opened chat card: five messages at once (the most one card can hold), each with the chat's
     * name on top and the message below (group chats: "Person: message"). "N more" in the header
     * shows the next five in place. Tapping a message shows it in full; the next tap opens it.
     */
    private static RemoteViews chatList(Context ctx, String cardKey, List<Item> all, Icon appLogo) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.lf_chats);
        Item head = all.get(0);
        v.setTextViewText(R.id.list_app, label(ctx, head.conv.pkg));
        v.setContentDescription(R.id.show_less, marker(cardKey));
        v.setOnClickPendingIntent(R.id.show_less, stateTap(ctx, cardKey, "stack"));
        boolean ask = askClear.contains(cardKey);
        v.setTextViewText(R.id.clear_all, ask ? "Clear" : "✕");
        v.setOnClickPendingIntent(R.id.clear_all, stateTap(ctx, cardKey, ask ? "clearall" : "clearask"));
        // THE RULE: name on its own line, message underneath; group chats = group name / person /
        // message on three separate lines. Never merge them. Fit as many as the card can hold.
        Integer start = chatOffsets.get(cardKey);
        int offset = start == null || start >= all.size() ? 0 : start;
        final int budgetDp = 232;          // what one opened card holds below its header
        int used = 0, shown = 0;
        for (int r = 0; r < CHAT_ROWS.length; r++) {
            int[] id = CHAT_ROWS[r];
            int i = offset + r;
            Item it = i < all.size() ? all.get(i) : null;
            boolean three = it != null && it.msg != null && (it.conv.groupChat || it.msg.mine);
            int cost = three ? 66 : 47;
            if (it == null || (shown > 0 && used + cost > budgetDp)) {
                v.setViewVisibility(id[0], View.GONE);
                continue;
            }
            used += cost;
            shown++;
            Store.Conv c = it.conv;
            v.setViewVisibility(id[0], View.VISIBLE);
            boolean photo = c.largeIcon != null;
            Icon icon = photo ? shrink(ctx, c.largeIcon) : appLogo;
            if (icon != null) v.setImageViewIcon(id[1], icon);
            v.setViewOutlinePreferredRadius(id[1], photo ? 16 : 8, TypedValue.COMPLEX_UNIT_DIP);
            v.setTextViewText(id[2], c.title != null ? c.title : label(ctx, c.pkg));
            v.setLong(id[3], "setTime", it.time());
            if (three) {
                CharSequence who = it.msg.mine ? "You" : it.msg.sender;
                v.setTextViewText(id[6], who == null ? "" : who);
                v.setViewVisibility(id[6], View.VISIBLE);
            } else {
                v.setViewVisibility(id[6], View.GONE);
            }
            v.setTextViewText(id[4], it.msg != null && it.msg.text != null ? it.msg.text : "");
            v.setOnClickPendingIntent(id[0], stateTap(ctx, cardKey, "item:" + it.key));
            v.setOnClickPendingIntent(id[5], stateTap(ctx, cardKey, "clear:" + it.key));
        }
        int next = offset + shown;
        int rest = all.size() - next;
        if (rest > 0) {
            v.setTextViewText(R.id.more_pill, rest + " more \u2304");
            v.setViewVisibility(R.id.more_pill, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.more_pill, stateTap(ctx, cardKey, "page:at:" + next));
        } else if (offset > 0) {
            v.setTextViewText(R.id.more_pill, "\u2303 Newest");
            v.setViewVisibility(R.id.more_pill, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.more_pill, stateTap(ctx, cardKey, "page:0"));
        } else {
            v.setViewVisibility(R.id.more_pill, View.GONE);
        }
        return v;
    }

    /** Where an opened chat card's current page starts (index of its first message). */
    private static final HashMap<String, Integer> chatOffsets = new HashMap<>();

    /** Which page of messages an opened card shows (0 = newest three). */
    private static final HashMap<String, Integer> pages = new HashMap<>();

    /** Cards whose top "x" was tapped once and now reads "Clear". */
    private static final HashSet<String> askClear = new HashSet<>();

    private static final long[] TOGGLE_DELAYS = {60, 200, 400, 700};

    /** Opens / folds one box in place through the shade helper (retries briefly while it redraws). */
    private static void toggleSoon(String marker, boolean expand, int attempt) {
        if (attempt >= TOGGLE_DELAYS.length) return;
        main.postDelayed(() -> {
            if (!ShadeHelper.setExpanded(marker, expand)) toggleSoon(marker, expand, attempt + 1);
        }, TOGGLE_DELAYS[attempt]);
    }

    private static long lastOpenAt;

    /** The shade closed: every opened stack folds back into its card. */
    /** ms until foldAll may fold (a stack opened less than 2 s ago is left alone). */
    static long foldWait() {
        return Math.max(0, lastOpenAt + 2000 - android.os.SystemClock.uptimeMillis());
    }

    static void foldAll(Context ctx) {
        if (android.os.SystemClock.uptimeMillis() - lastOpenAt < 2000) return; // just opened (banner tap)
        Context app = ctx.getApplicationContext();
        Store s = Store.get(app);
        ArrayList<String> open = new ArrayList<>();
        for (java.util.Map.Entry<String, String> e : s.viewState.entrySet())
            if ("open".equals(e.getValue())) open.add(e.getKey());
        for (String k : open) {
            s.viewState.remove(k);
            Runnable r = reverts.remove(k);
            if (r != null) main.removeCallbacks(r);
            Dbg.d("LatestFirst", "shade closed, folding " + k);
            postCard(app, k, false);
        }
    }

    /**
     * The phone woke up on the lock screen. OxygenOS's lock screen leaves out notifications that
     * were already posted while you were using the phone, so every card is posted again as a
     * new, silent notification (same look, same order by time). Opened stacks fold first.
     */
    static void refreshForLock(Context ctx) {
        Context app = ctx.getApplicationContext();
        Store s = Store.get(app);
        lastOpenAt = 0;
        foldAll(app);
        int n = 0;
        // Updated in place (same notification, same spot, silent): the lock screen counts an
        // update as new, so it shows the card again, without removing and re-adding anything.
        for (String k : new ArrayList<>(cardTimes(s).keySet())) {
            if (convsOfCard(s, k).isEmpty()) continue;
            postCard(app, k, false, false);
            n++;
        }
        Dbg.d("LatestFirst", "lock screen woke: updated " + n + " cards in place");
    }

    /** Cards cleaned of older layouts' leftovers since the app started. */
    private static final java.util.HashSet<String> cleaned = new java.util.HashSet<>();

    /**
     * True if Android 16 could merge any of our cards: that only happens when one package holds
     * two or more of them. With one card per app on its own helper this is normally false, and
     * then no checks of the whole shade are needed at all.
     */
    static boolean mayMerge(Context ctx) {
        Store s = Store.get(ctx);
        java.util.HashSet<String> used = new java.util.HashSet<>();
        for (String k : cardTimes(s).keySet()) {
            String px = Proxies.forSource(ctx, sourceOfCard(k));
            if (!used.add(px == null ? "" : px)) return true;
        }
        return !openIds.isEmpty();
    }

    /**
     * What a card carries so it can be rebuilt after a restart: the chats, without the big
     * photos (they went to the phone and every other listener on every update). The newest
     * few keep a small copy of their photo.
     */
    private static ArrayList<Bundle> slimData(Context ctx, List<Store.Conv> list) {
        ArrayList<Bundle> data = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Store.Conv c = list.get(i);
            Bundle b = c.toBundle();
            if (i < 3 && c.largeIcon != null) b.putParcelable("icon", shrink(ctx, c.largeIcon));
            else b.remove("icon");
            data.add(b);
        }
        return data;
    }

    private static long lastRepair;

    /**
     * Android 16 sometimes pulls our cards into one of its own merged groups (drawn as one-line
     * rows). Whenever that's found, the merged cards are taken out and posted afresh. Only while
     * the screen is on: posting while it's off wakes the screen.
     */
    static void repairMerged(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!mayMerge(app)) return;
        android.os.PowerManager pm = app.getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastRepair < 10_000) return;
        Store s = Store.get(app);
        java.util.HashSet<String> fix = new java.util.HashSet<>();
        for (String pkg : MirrorService.aggregatedPackages()) {
            boolean own = pkg.equals(app.getPackageName());
            if (!own && !Proxies.isProxy(pkg)) continue;
            for (int id : MirrorService.aggregated(pkg)) cancelOne(app, own ? null : pkg, id);
            for (String k : cardTimes(s).keySet()) {
                String px = Proxies.forSource(app, sourceOfCard(k));
                if (own ? px == null : pkg.equals(px)) fix.add(k);
            }
        }
        if (fix.isEmpty()) return;
        lastRepair = now;
        Dbg.d("LatestFirst", "repairing cards Android merged: " + fix);
        for (String k : fix) {
            s.viewState.remove(k);
            idOverride.remove(k);
            openIds.remove(k);
            boxIds.remove(k);
        }
        main.postDelayed(() -> {
            for (String k : fix) if (!convsOfCard(Store.get(app), k).isEmpty()) postCard(app, k, false, true);
        }, 400);
    }

    /** Called when you tap something on a card. */
    static void setState(Context ctx, String cardKey, String state) {
        Store s = Store.get(ctx);
        Context app0 = ctx.getApplicationContext();
        if ("clearask".equals(state)) {
            // iPhone: the "x" at the top of an open group turns into "Clear"; a second tap clears.
            askClear.add(cardKey);
            postCard(app0, cardKey, false);
            main.postDelayed(() -> {
                if (askClear.remove(cardKey) && !convsOfCard(Store.get(app0), cardKey).isEmpty())
                    postCard(app0, cardKey, false);
            }, 5000);
            return;
        }
        if ("clearall".equals(state)) {
            askClear.remove(cardKey);
            s.viewState.remove(cardKey);
            // Remember every message as cleared, like a swipe does: the app's next re-send must not bring them back.
            s.clearConvs(convsOfCard(s, cardKey));
            cancelCard(app0, cardKey);
            return;
        }
        if (state.startsWith("clear:")) {
            // The "x" on one box: only that notification goes; the others stay exactly where they are.
            clearOne(app0, cardKey, state.substring(6));
            return;
        }
        if (state.startsWith("full:")) {
            // Tap on a box with more text: it opens up in place (its full text is already drawn).
            toggleSoon(itemMarker(state.substring(5)), true, 0);
            return;
        }
        if (state.startsWith("spam:")) {
            for (Item it : items(convsOfCard(s, cardKey))) {
                if (it.msg == null || !it.key.equals(state.substring(5))) continue;
                String line = Spam.mark(app0, it.conv.pkg, it.conv.title == null ? "" : it.conv.title.toString(),
                        it.msg.text.toString(), it.msg.time, it.conv.messaging, it.msg.id);
                android.widget.Toast.makeText(app0, line, android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            return;
        }
        askClear.remove(cardKey);
        Runnable old = reverts.remove(cardKey);
        if (old != null) main.removeCallbacks(old);
        if ("stack".equals(state)) {
            // "Show less": the card folds back in place.
            s.viewState.remove(cardKey);
            pages.remove(cardKey);
            chatOffsets.remove(cardKey);
            postCard(app0, cardKey, false);
            toggleSoon(marker(cardKey), false, 0);
            return;
        }
        if (state.startsWith("page:at:")) {
            // Chat card "N more": continue from the first message not yet shown, in place.
            try {
                chatOffsets.put(cardKey, Integer.parseInt(state.substring(8)));
            } catch (NumberFormatException ignored) {
            }
            if (String.valueOf(s.viewState.get(cardKey)).startsWith("item:")) s.viewState.remove(cardKey);
            postCard(app0, cardKey, false);
            return;
        }
        if ("boxpage".equals(state)) {
            // "N more" on the last box: the next messages, each in its own box; at the end, back to newest.
            int total = items(convsOfCard(s, cardKey)).size();
            Integer off = boxOffset.get(cardKey);
            Integer per = boxPageSize.get(cardKey);
            int next = (off == null ? 0 : off) + (per == null ? 1 : per);
            if (next >= total) boxOffset.remove(cardKey);
            else boxOffset.put(cardKey, next);
            pagedNow.add(cardKey); // the same boxes get the next messages, in place
            postCard(app0, cardKey, false);
            armRevert(app0, cardKey); // the tap above cancelled the timer: start it again
            return;
        }
        if (state.startsWith("page:")) {
            // "N more" / "Back to newest": the next messages, in place; the card stays open.
            if ("page:0".equals(state)) chatOffsets.remove(cardKey);
            Integer pg = pages.get(cardKey);
            pages.put(cardKey, "page:0".equals(state) ? 0 : (pg == null ? 1 : pg + 1));
            if (String.valueOf(s.viewState.get(cardKey)).startsWith("item:")) s.viewState.remove(cardKey);
            postCard(app0, cardKey, false);
            return;
        }
        if (state.startsWith("item:")) {
            // Tap on one message in the opened card: it shows in full, in place; the next tap opens it.
            s.viewState.put(cardKey, state);
            postCard(app0, cardKey, false);
            return;
        }
        long t0 = android.os.SystemClock.uptimeMillis();
        if ("expand".equals(state) || "bigtap".equals(state)) {
            List<Item> all = items(convsOfCard(s, cardKey));
            if (all.isEmpty()) return;
            Item head = all.get(0);
            boolean banner = !ShadeHelper.shadeOpen();
            boolean single = all.size() == 1;
            if (banner && !single && openAsBoxes(app0, cardKey) && !nativeGroups(app0) && ShadeHelper.openShade()) {
                lastOpenAt = android.os.SystemClock.uptimeMillis();
                // Pop-up banner of a stack: pull the shade down with the whole stack opened, one box
                // per message; tapping a box then opens that chat / article.
                s.viewState.put(cardKey, "open");
                final String ck = cardKey;
                main.postDelayed(() -> {
                    if ("open".equals(Store.get(app0).viewState.get(ck))) postCard(app0, ck, false);
                }, 250);
                armRevert(app0, cardKey);
                return;
            }
            if ("bigtap".equals(state)) {
                // Tap on the expanded card: in the shade a stack splits; otherwise open the message.
                if (single || banner) {
                    openConv(app0, cardKey, head.conv);
                    return;
                }
                state = "expand";
            } else if (single || banner) {
                // One notification, or a pop-up banner: a long message opens up in place first so you
                // can read it; the next tap opens the app. Short ones open straight away.
                if (hasMore(head) && ShadeHelper.available(app0)) toggleSoon(marker(cardKey), true, 0);
                else openConv(app0, cardKey, head.conv);
                return;
            }
        }
        if ("expand".equals(state) && !nativeGroups(app0) && !openAsBoxes(app0, cardKey)) {
            // Tap on the closed card: the phone opens it in place (it already holds every message).
            toggleSoon(marker(cardKey), true, 0);
            return;
        }
        if ("expand".equals(state)) {
            // Tap on the closed stack: it splits into separate boxes, one per message.
            lastOpenAt = android.os.SystemClock.uptimeMillis();
            s.viewState.put(cardKey, "open");
            postCard(app0, cardKey, false);
            keepOrder(app0, cardKey);
            Dbg.d("LatestFirst", "split took " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
            armRevert(app0, cardKey);
        }
    }

    /** An opened stack folds by itself two minutes after the tap that last opened or paged it. */
    private static void armRevert(Context app, String cardKey) {
        Runnable r = () -> {
            reverts.remove(cardKey);
            if (Store.get(app).viewState.remove(cardKey) != null) postCard(app, cardKey, false);
        };
        reverts.put(cardKey, r);
        main.postDelayed(r, REVERT_AFTER_MS);
    }

    /** Newest message time of each card, from what's stored. */
    private static HashMap<String, Long> cardTimes(Store s) {
        HashMap<String, Long> cards = new HashMap<>();
        for (Store.Conv c : s.convs.values()) {
            String k = cardKey(c);
            Long t = cards.get(k);
            if (t == null || c.lastTime() > t) cards.put(k, c.lastTime());
        }
        return cards;
    }

    /**
     * OxygenOS puts every freshly posted notification on top. When a group is opened or folded,
     * its boxes are fresh posts, so the stacks that are newer than it are posted again right after
     * (oldest first): they land back above it and the shade stays in time order.
     */
    static void keepOrder(Context ctx, String cardKey) {
        // Off from late Nov to 24 Dec, on the idea that the shade sorts by "when". But the phone has
        // also been seen putting new posts on top (the 30 Nov split stack), and since the split-stack
        // fix a stack opened lower down goes up as new boxes, above newer cards, and stays
        // there after folding. He chose strict time order, accepting a short rearrange.
        // Pref "keep_order" = false rolls back.
        if (!ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).getBoolean("keep_order", true)) return;
        if (ordering) return; // a re-post below folding another group: the outer pass covers it
        ordering = true;
        try {
            keepOrderNow(ctx, cardKey);
        } finally {
            ordering = false;
        }
    }

    private static boolean ordering;

    /** These cards just went up as new ones, in this order: puts back above them any card that is newer. */
    static void settle(Context ctx, java.util.Collection<String> landed) {
        HashMap<String, Long> times = cardTimes(Store.get(ctx));
        List<Long> stayed = new ArrayList<>(), up = new ArrayList<>();
        String oldest = null;
        for (String k : landed) {
            Long t = times.remove(k);
            if (t == null) continue;
            if (up.isEmpty() || t < java.util.Collections.min(up)) oldest = k;
            up.add(t);
        }
        stayed.addAll(times.values());
        if (oldest != null && !Fresh.inOrder(stayed, up)) orderAfterFold(ctx, oldest);
    }

    /** Folded with the screen off: the stacks wait for the screen (a post now would wake it). */
    private static final java.util.LinkedHashSet<String> orderPending = new java.util.LinkedHashSet<>();

    private static void orderAfterFold(Context ctx, String cardKey) {
        android.os.PowerManager pm = ctx.getSystemService(android.os.PowerManager.class);
        if (pm == null || pm.isInteractive()) keepOrder(ctx, cardKey);
        else orderPending.add(cardKey);
    }

    /** Screen on: newer stacks go back above any stack that folded while it was off. */
    static void screenOn(Context ctx) {
        if (orderPending.isEmpty()) return;
        HashMap<String, Long> times = cardTimes(Store.get(ctx));
        String oldest = null;
        for (String k : orderPending) {
            Long t = times.get(k);
            if (t != null && (oldest == null || t < times.get(oldest))) oldest = k;
        }
        orderPending.clear();
        if (oldest != null) keepOrder(ctx, oldest); // re-posts every newer stack, the other folded ones too
    }

    private static void keepOrderNow(Context ctx, String cardKey) {
        Store s = Store.get(ctx);
        HashMap<String, Long> times = cardTimes(s);
        Long mine = times.get(cardKey);
        if (mine == null) return;
        ArrayList<String> newer = new ArrayList<>();
        for (java.util.Map.Entry<String, Long> e : times.entrySet()) {
            if (!e.getKey().equals(cardKey) && e.getValue() > mine) newer.add(e.getKey());
        }
        newer.sort((a, b) -> Long.compare(times.get(a), times.get(b)));
        for (String k : newer) {
            // Another opened group gets folded first (only one group open at a time).
            s.viewState.remove(k);
            repostFresh(ctx, k);
        }
    }

    /** Clears one message (its "x", or you swiped its box away). The rest stay where they are. */
    static void clearOne(Context ctx, String cardKey, String itemKey) {
        Store s = Store.get(ctx);
        if (clearItem(s, cardKey, itemKey)) {
            s.viewState.remove(cardKey);
            cancelCard(ctx, cardKey);
        } else {
            postCard(ctx, cardKey, false);
        }
    }

    /** Takes this one message off its card, if it is on one; either way it must not come back. */
    static void clearMessage(Context ctx, String pkg, String msgId) {
        Store s = Store.get(ctx);
        s.markCleared(msgId);
        for (Store.Conv c : s.convsFor(pkg)) {
            for (Store.Msg m : c.msgs) {
                if (!msgId.equals(m.id)) continue;
                clearOne(ctx, cardKey(c), c.key + "#" + msgId);
                return;
            }
        }
    }

    /** "now", "5m", "2h", "Yesterday"... like iPhone. */
    private static CharSequence ago(long t) {
        long d = System.currentTimeMillis() - t;
        if (d < 60_000) return "now";
        if (d < 3_600_000) return (d / 60_000) + "m ago";
        if (d < 86_400_000) return (d / 3_600_000) + "h ago";
        return android.text.format.DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(),
                android.text.format.DateUtils.DAY_IN_MILLIS);
    }

    /** One notification as iPhone shows it: one message (a chat can have several, each its own card). */
    static final class Item {
        final Store.Conv conv;
        final Store.Msg msg;
        final String key;

        Item(Store.Conv conv, Store.Msg msg) {
            this.conv = conv;
            this.msg = msg;
            this.key = conv.key + "#" + (msg == null ? "" : msg.id);
        }

        long time() {
            return msg == null ? conv.lastTime() : msg.time;
        }
    }

    /**
     * Every card of a stack, strictly newest first by each message's own time. Each chat message is
     * its own card (iPhone): the latest message on top, the one before it below, and so on.
     * Your own replies are not cards.
     */
    static List<Item> items(List<Store.Conv> convs) {
        ArrayList<Item> out = new ArrayList<>();
        for (Store.Conv c : convs) {
            if (!c.messaging) {
                out.add(new Item(c, c.last()));
                continue;
            }
            int before = out.size();
            for (Store.Msg m : c.msgs) if (!m.mine) out.add(new Item(c, m));
            if (out.size() == before && c.last() != null) out.add(new Item(c, c.last()));
        }
        out.sort((a, b) -> Long.compare(b.time(), a.time()));
        return out;
    }

    /** Clears one card; returns true if the stack is now empty. */
    static boolean clearItem(Store s, String cardKey, String itemKey) {
        for (Item it : items(convsOfCard(s, cardKey))) {
            if (!it.key.equals(itemKey)) continue;
            if (it.msg != null) s.markCleared(it.msg);
            if (it.conv.messaging && it.msg != null) {
                it.conv.msgs.remove(it.msg);
                boolean left = false;
                for (Store.Msg m : it.conv.msgs) if (!m.mine) left = true;
                if (!left) s.convs.remove(it.conv.key);
            } else {
                s.convs.remove(it.conv.key);
            }
            break;
        }
        return convsOfCard(s, cardKey).isEmpty();
    }

    private static RemoteViews stateView(Context ctx, String cardKey, List<Store.Conv> list, String state, Icon avatar) {
        List<Item> all = items(list);
        Item head = all.get(0);
        Icon appLogo = appIcon(ctx, head.conv.pkg);
        if ("stack".equals(state) || "full".equals(state)) {
            // Closed stack: the newest message only, with the older cards peeking out underneath.
            // "full" = the same, expanded: the newest message in full.
            boolean full = "full".equals(state);
            boolean single = all.size() == 1;
            RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.ios_stack);
            // No count bubble (iPhone doesn't have one); the cards peeking out below show it's a stack.
            // Expanded: as many lines as fit the phone's height cap (title must stay visible).
            boolean spam = full && spamButton(ctx, v, cardKey, head);
            if (!full) v.setViewVisibility(R.id.spam_button, View.GONE);
            fill(ctx, v, BASE, head, appLogo, full ? fullLines(ctx, head, (all.size() > 1 ? 50 : 30) + (spam ? SPAM_DP : 0)) : 2,
                    full && single);
            v.setViewLayoutMargin(R.id.card, RemoteViews.MARGIN_BOTTOM, 0, TypedValue.COMPLEX_UNIT_DIP);
            int more = all.size() - 1;
            // A stack: the newest card is drawn edge to edge, the older ones peek out below it.
            // A single notification: just the phone's own box, like the boxes of an opened group.
            float dp = ctx.getResources().getDisplayMetrics().density;
            int style = stackStyle(ctx, cardKey);
            // 1 = cards peeking out with a shadow under the front one, 2 = raised lighter front card,
            // 3 = no peeking cards, a "5 ⌄" count pill like the phone's own groups.
            v.setInt(R.id.card, "setBackgroundResource", style == 2 && more >= 1 ? R.drawable.card_stack_front : 0);
            v.setViewPadding(R.id.card, Math.round(16 * dp), Math.round(12 * dp), Math.round(14 * dp),
                    Math.round((style == 1 && more >= 1 ? 8 : 12) * dp));
            boolean peeks = more >= 1 && style != 3;
            v.setViewVisibility(R.id.edge1, peeks ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.edge2, peeks && more >= 2 ? View.VISIBLE : View.GONE);
            if (style == 1) {
                v.setInt(R.id.edge1, "setBackgroundResource", R.drawable.peek_depth1);
                v.setInt(R.id.edge2, "setBackgroundResource", R.drawable.peek_depth2);
                v.setViewLayoutMargin(R.id.edge1, RemoteViews.MARGIN_START, 10, TypedValue.COMPLEX_UNIT_DIP);
                v.setViewLayoutMargin(R.id.edge1, RemoteViews.MARGIN_END, 10, TypedValue.COMPLEX_UNIT_DIP);
                v.setViewLayoutMargin(R.id.edge2, RemoteViews.MARGIN_START, 24, TypedValue.COMPLEX_UNIT_DIP);
                v.setViewLayoutMargin(R.id.edge2, RemoteViews.MARGIN_END, 24, TypedValue.COMPLEX_UNIT_DIP);
                v.setViewLayoutHeight(R.id.edge1, 10, TypedValue.COMPLEX_UNIT_DIP);
                v.setViewLayoutHeight(R.id.edge2, 8, TypedValue.COMPLEX_UNIT_DIP);
            } else {
                v.setInt(R.id.edge1, "setBackgroundResource", R.drawable.card_behind1);
                v.setInt(R.id.edge2, "setBackgroundResource", R.drawable.card_behind2);
            }
            if (style == 3 && more >= 1) {
                v.setTextViewText(R.id.time, (more + 1) + "  ⌄");
                v.setInt(R.id.time, "setBackgroundResource", R.drawable.pill);
                v.setViewPadding(R.id.time, Math.round(10 * dp), Math.round(2 * dp), Math.round(10 * dp), Math.round(2 * dp));
            } else {
                v.setInt(R.id.time, "setBackgroundResource", 0);
                v.setViewPadding(R.id.time, 0, 0, 0, 0);
            }
            // One tap opens it in place: a stack spreads into separate cards, a single notification
            // shows the whole message. The first tap never opens the app.
            v.setContentDescription(R.id.stack_root, marker(cardKey));
            PendingIntent tap;
            if (!full) tap = stateTap(ctx, cardKey, "expand");           // closed: expand or split
            else if (single) tap = openTap(ctx, cardKey, head.conv);      // read it all: next tap opens
            else tap = stateTap(ctx, cardKey, "bigtap");                  // split (shade) or open (banner)
            v.setOnClickPendingIntent(R.id.stack_root, tap);
            return v;
        }
        String open = state.startsWith("item:") ? state.substring(5) : null;
        if (open == null && head.conv.messaging) return chatList(ctx, cardKey, all, appLogo);
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.lf_list);
        v.setTextViewText(R.id.list_app, label(ctx, head.conv.pkg));
        v.setContentDescription(R.id.show_less, marker(cardKey));
        v.setOnClickPendingIntent(R.id.show_less, stateTap(ctx, cardKey, "stack"));
        boolean ask = askClear.contains(cardKey);
        v.setTextViewText(R.id.clear_all, ask ? "Clear" : "✕");
        v.setOnClickPendingIntent(R.id.clear_all, stateTap(ctx, cardKey, ask ? "clearall" : "clearask"));
        // Newest cards (four fit; three when one is opened in full). The one you opened shows its
        // full text; the others stay visible, shrunk, so the group doesn't look closed.
        int room = 3; // an opened card is height-limited by the phone: 3 rows + "N more"
        // Paging (iPhone shows a whole stack; one Android card can't be that tall): "N more" shows the
        // next 3 in place, the last page offers "Back to newest".
        Integer pg = pages.get(cardKey);
        int offset = pg == null ? 0 : pg * room;
        if (offset >= all.size()) offset = 0;
        ArrayList<Item> cards = new ArrayList<>();
        for (int i = offset; i < all.size() && cards.size() < room; i++) cards.add(all.get(i));
        if (open != null) {
            boolean shown = false;
            for (Item it : cards) if (it.key.equals(open)) shown = true;
            if (!shown) for (Item it : all) if (it.key.equals(open)) cards.set(cards.size() - 1, it);
        }
        for (int[] slot : SLOTS) v.setViewVisibility(slot[0], View.GONE);
        for (int i = 0; i < cards.size(); i++) {
            Item it = cards.get(i);
            boolean isOpen = it.key.equals(open);
            int[] ids = SLOTS[i];
            fill(ctx, v, ids, it, appLogo, isOpen ? 8 : (open != null ? 1 : 2), isOpen);
            // Tap a card: it opens up in full. Tap it again: the app opens at that chat / article.
            v.setOnClickPendingIntent(ids[0], isOpen ? openTap(ctx, cardKey, it.conv) : stateTap(ctx, cardKey, "item:" + it.key));
            // The small "x": clears just this one notification, the rest stay where they are.
            v.setOnClickPendingIntent(ids[8], stateTap(ctx, cardKey, "clear:" + it.key));
        }
        int rest = all.size() - (offset + cards.size());
        if (rest > 0) {
            v.setTextViewText(R.id.more_footer, rest + (rest == 1 ? " more notification  ⌄" : " more notifications  ⌄"));
            v.setViewVisibility(R.id.more_footer, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.more_footer, stateTap(ctx, cardKey, "page:next"));
        } else if (offset > 0) {
            v.setTextViewText(R.id.more_footer, "⌃  Back to newest");
            v.setViewVisibility(R.id.more_footer, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.more_footer, stateTap(ctx, cardKey, "page:0"));
        } else {
            v.setViewVisibility(R.id.more_footer, View.GONE);
        }
        return v;
    }

    /** Height the "Spam" button adds to a card. */
    private static final int SPAM_DP = 36;

    /** Shows or hides the "Spam" button of an expanded card; true if it is there. */
    private static boolean spamButton(Context ctx, RemoteViews v, String cardKey, Item it) {
        boolean replied = false;
        for (Store.Msg m : it.conv.msgs) if (m.mine) replied = true;
        boolean on = it.msg != null && Spam.cardButton(ctx, it.conv.pkg, it.conv.messaging, it.conv.groupChat, replied);
        v.setViewVisibility(R.id.spam_button, on ? View.VISIBLE : View.GONE);
        if (on) v.setOnClickPendingIntent(R.id.spam_button, stateTap(ctx, cardKey, "spam:" + it.key));
        return on;
    }

    /** View ids of each card slot: card, icon, badge, count, title, time, body, thumb (, clear). */
    private static final int[] BASE = {R.id.card, R.id.icon, R.id.icon_badge, R.id.count, R.id.title, R.id.time, R.id.body, R.id.thumb};
    private static final int[][] SLOTS = {
            {R.id.s1_card, R.id.s1_icon, R.id.s1_badge, R.id.s1_count, R.id.s1_title, R.id.s1_time, R.id.s1_body, R.id.s1_thumb, R.id.s1_clear},
            {R.id.s2_card, R.id.s2_icon, R.id.s2_badge, R.id.s2_count, R.id.s2_title, R.id.s2_time, R.id.s2_body, R.id.s2_thumb, R.id.s2_clear},
            {R.id.s3_card, R.id.s3_icon, R.id.s3_badge, R.id.s3_count, R.id.s3_title, R.id.s3_time, R.id.s3_body, R.id.s3_thumb, R.id.s3_clear},
            {R.id.s4_card, R.id.s4_icon, R.id.s4_badge, R.id.s4_count, R.id.s4_title, R.id.s4_time, R.id.s4_body, R.id.s4_thumb, R.id.s4_clear},
    };

    /**
     * Fills one card: icon or photo, bold title + time, then the message. Group chats, like
     * iPhone: group name, then the person's name on its own line, then their message.
     * lines = lines of message text (the person's name line doesn't use them up).
     */
    private static void fill(Context ctx, RemoteViews v, int[] id, Item it, Icon appLogo, int lines, boolean open) {
        Store.Conv c = it.conv;
        Store.Msg m = it.msg;
        // Android reuses views between redraws, so set every optional piece explicitly.
        v.setViewVisibility(id[0], View.VISIBLE);
        v.setViewVisibility(id[2], View.GONE);
        v.setViewVisibility(id[3], View.GONE);
        v.setViewVisibility(id[5], View.VISIBLE);
        v.setViewVisibility(id[7], View.GONE);
        // Chats show the person's photo with a small app badge; everything else shows the app icon.
        boolean photo = c.messaging && c.largeIcon != null;
        Icon main = photo ? shrink(ctx, c.largeIcon) : appLogo;
        if (main != null) v.setImageViewIcon(id[1], main);
        v.setViewOutlinePreferredRadius(id[1], photo ? 20 : 10, TypedValue.COMPLEX_UNIT_DIP);
        if (photo && appLogo != null) {
            v.setImageViewIcon(id[2], appLogo);
            v.setViewOutlinePreferredRadius(id[2], 5, TypedValue.COMPLEX_UNIT_DIP);
            v.setViewVisibility(id[2], View.VISIBLE);
        }
        v.setTextViewText(id[4], c.title != null ? c.title : label(ctx, c.pkg));
        v.setInt(id[4], "setMaxLines", open ? 2 : 1);
        // Self-updating time (the phone keeps "now", "5m", "1h" current).
        v.setLong(id[5], "setTime", it.time());
        if (id == BASE) v.setViewVisibility(R.id.time_hint, open ? View.VISIBLE : View.GONE);
        CharSequence text = m == null ? "" : m.text;
        SpannableStringBuilder body = new SpannableStringBuilder();
        int bodyLines = lines;
        if (c.messaging && m != null && (c.groupChat || m.mine)) {
            CharSequence who = m.mine ? "You" : m.sender;
            if (who != null && who.length() > 0) {
                body.append(who);
                body.setSpan(new StyleSpan(Typeface.BOLD), 0, body.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                body.append('\n');
                bodyLines = lines + 1;
            }
        }
        body.append(text);
        v.setTextViewText(id[6], body);
        v.setInt(id[6], "setMaxLines", bodyLines);
        // A picture on the right only when it's real content (article image, etc.), never a
        // second copy of the app's logo.
        if (!c.messaging && c.largeIcon != null && !sameAsLogo(ctx, c.largeIcon, c.pkg)) {
            v.setImageViewIcon(id[7], shrink(ctx, c.largeIcon));
            v.setViewOutlinePreferredRadius(id[7], 8, TypedValue.COMPLEX_UNIT_DIP);
            v.setViewVisibility(id[7], View.VISIBLE);
        }
    }

    /** The phone's height cap for an expanded notification (OxygenOS ~256 dp), with a margin. */
    private static final float EXPANDED_MAX_DP = 236;

    /**
     * Message lines that fit in an expanded card under a (up to 2-line) title and, for group chats,
     * the person's name line. chromeDp = paddings, peeking edges, footer.
     */
    static int fullLines(Context ctx, Item it, int chromeDp) {
        float fs = ctx.getResources().getConfiguration().fontScale;
        if (fs <= 0) fs = 1f;
        float line = 20f * fs, titleLine = 23f * fs;
        float room = EXPANDED_MAX_DP - chromeDp - 2 * titleLine;
        Store.Conv c = it.conv;
        if (c.messaging && it.msg != null && (c.groupChat || it.msg.mine)) room -= line;
        int n = (int) Math.floor(room / line);
        return Math.max(2, Math.min(12, n));
    }

    private static final HashMap<Object, Boolean> logoCompare = new HashMap<>();

    /**
     * What to remember an icon by. The text of a resource icon names its package and id, so it is
     * exact. A picture's text holds only its size ("Icon(typ=BITMAP size=256x256)"), so two different
     * pictures of one app would share one answer: those are remembered by the icon object itself.
     */
    private static Object iconKey(String pkg, Icon icon) {
        return icon.getType() == Icon.TYPE_RESOURCE ? pkg + "|" + icon : icon;
    }

    /** True when a notification's picture is just the app's own logo (compares tiny renders). */
    private static boolean sameAsLogo(Context ctx, Icon pic, String pkg) {
        Object k = iconKey(pkg, pic);
        Boolean cached = logoCompare.get(k);
        if (cached != null) return cached;
        boolean same = false;
        try {
            Drawable a = pic.loadDrawable(ctx);
            Drawable b = ctx.getPackageManager().getApplicationIcon(pkg);
            if (a != null && b != null) {
                Bitmap x = tiny(a), y = tiny(b);
                long diff = 0;
                for (int i = 0; i < 16; i++) {
                    for (int j = 0; j < 16; j++) {
                        int p = x.getPixel(i, j), q = y.getPixel(i, j);
                        diff += Math.abs(((p >> 16) & 255) - ((q >> 16) & 255))
                                + Math.abs(((p >> 8) & 255) - ((q >> 8) & 255))
                                + Math.abs((p & 255) - (q & 255));
                    }
                }
                same = diff / (16 * 16 * 3) < 45;
            }
        } catch (Exception ignored) {
        }
        if (logoCompare.size() > 100) logoCompare.clear();
        logoCompare.put(k, same);
        return same;
    }

    private static Bitmap tiny(Drawable d) {
        Bitmap b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, 16, 16);
        d.draw(c);
        return b;
    }

    private static final int MAX_ROWS = 4;

    /**
     * The opened stack: one box per notification, newest first, each showing the name on the
     * first line and the message underneath. Tapping a box opens exactly that chat / article.
     */
    private static RemoteViews stackRows(Context ctx, List<Store.Conv> list) {
        RemoteViews big = new RemoteViews(ctx.getPackageName(), R.layout.lf_stack_big);
        int shown = Math.min(list.size(), MAX_ROWS);
        for (int i = 0; i < shown; i++) {
            Store.Conv c = list.get(i);
            RemoteViews row = new RemoteViews(ctx.getPackageName(), R.layout.lf_row);
            row.setTextViewText(R.id.row_title, c.title != null ? c.title : label(ctx, c.pkg));
            row.setTextViewText(R.id.row_time, android.text.format.DateUtils.getRelativeTimeSpanString(
                    c.lastTime(), System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                    android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE));
            row.setTextViewText(R.id.row_body, c.messaging ? chatText(c, 160) : c.last().text);
            // The newest box gets a little more room.
            row.setInt(R.id.row_body, "setMaxLines", i == 0 ? 3 : 2);
            PendingIntent pi = c.contentIntent != null ? c.contentIntent : launch(ctx, c.pkg);
            if (pi != null) row.setOnClickPendingIntent(R.id.row, pi);
            big.addView(R.id.rows, row);
        }
        if (list.size() > shown) {
            RemoteViews row = new RemoteViews(ctx.getPackageName(), R.layout.lf_row);
            row.setTextViewText(R.id.row_title, "+" + (list.size() - shown) + " more");
            row.setViewVisibility(R.id.row_body, View.GONE);
            PendingIntent pi = launch(ctx, list.get(0).pkg);
            if (pi != null) row.setOnClickPendingIntent(R.id.row, pi);
            big.addView(R.id.rows, row);
        }
        return big;
    }

    /** Removes cards/headers posted by earlier versions (one card per chat, Android groups). */
    private static void cleanupOldLayouts(Context ctx, String proxy, String pkg, List<Store.Conv> list) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        java.util.ArrayList<Integer> ids = new java.util.ArrayList<>();
        ids.add(appSummaryId(pkg));
        for (Store.Conv c : list) {
            ids.add(c.key.hashCode());
            ids.add(("sum|" + c.key).hashCode());
        }
        for (int id : ids) {
            nm.cancel(id);
            if (proxy != null) {
                try {
                    nm.cancelAsPackage(proxy, null, id);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private static String appGroup(String pkg) {
        return "lf|" + pkg;
    }

    static int appSummaryId(String pkg) {
        return ("app-sum|" + pkg).hashCode();
    }

    /** Inside a stack, Android orders by this string; newest sorts first. */
    private static String sortKey(long time) {
        return String.format(java.util.Locale.US, "%019d", Long.MAX_VALUE - Math.max(0, time));
    }

    /** The stack header for one app. Android hides it while the app has just one card. */
    private static void postAppSummary(Context ctx, String proxy, String pkg) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        List<Store.Conv> all = Store.get(ctx).convsFor(pkg);
        if (all.isEmpty()) {
            nm.cancel(appSummaryId(pkg));
            if (proxy != null) {
                try {
                    nm.cancelAsPackage(proxy, null, appSummaryId(pkg));
                } catch (RuntimeException ignored) {
                }
            }
            return;
        }
        Notification.InboxStyle inbox = new Notification.InboxStyle();
        for (int i = 0; i < all.size() && i < 6; i++) {
            Store.Conv c = all.get(i);
            Store.Msg m = c.last();
            SpannableStringBuilder sb = new SpannableStringBuilder(c.title != null ? c.title : "");
            sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (m != null) sb.append("  ").append(m.text);
            inbox.addLine(sb);
        }
        Bundle ex = new Bundle();
        ex.putString(EX_PKG, pkg);
        ex.putBoolean(EX_SUMMARY, true);
        Notification.Builder b = new Notification.Builder(ctx, proxy != null ? Proxies.QUIET : CHANNEL_QUIET)
                .setSmallIcon(R.drawable.ic_notif)
                .setSubText(proxy != null ? null : label(ctx, pkg))
                .setContentTitle(label(ctx, pkg))
                .setContentText(all.size() + (all.size() == 1 ? " notification" : " notifications"))
                .setStyle(inbox)
                .setWhen(all.get(0).lastTime())
                .setShowWhen(true)
                .setGroup(appGroup(pkg))
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setOnlyAlertOnce(true)
                .setContentIntent(launch(ctx, pkg))
                .addExtras(ex);
        notify(ctx, proxy, appSummaryId(pkg), b.build());
    }

    /** Removes a card and posts it again, silently: redraws it from scratch and re-sets its place. */
    static void repostFresh(Context ctx, String cardKey) {
        postCard(ctx, cardKey, false, true);
    }

    /** The real app a card belongs to, from its key ("app|pkg" or "pkg|..."). */
    static String sourceOfCard(String cardKey) {
        String k = cardKey.startsWith("app|") ? cardKey.substring(4) : cardKey;
        int i = k.indexOf('|');
        return i < 0 ? k : k.substring(0, i);
    }

    private static Bundle minimalExtras(String cardKey, String pkg) {
        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_PKG, pkg);
        return ex;
    }

    private static final HashMap<Icon, Icon> shrunk = new HashMap<>();

    /** Contact photos can be large; cards only need 40dp, which keeps every card small and fast. */
    private static Icon shrink(Context ctx, Icon icon) {
        Icon cached = shrunk.get(icon);
        if (cached != null) return cached;
        Icon out = icon;
        try {
            Drawable d = icon.loadDrawable(ctx);
            if (d != null) {
                int px = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 40,
                        ctx.getResources().getDisplayMetrics()));
                Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, px, px);
                d.draw(c);
                out = Icon.createWithBitmap(bmp);
            }
        } catch (Exception ignored) {
        }
        if (shrunk.size() > 100) shrunk.clear();
        shrunk.put(icon, out);
        return out;
    }

    private static void postSummary(Context ctx, String proxy, String channel, String cardKey, CharSequence title,
                                    CharSequence body, long when, String pkg) {
        Bundle ex = new Bundle();
        ex.putString(EX_CARD, cardKey);
        ex.putString(EX_PKG, pkg);
        ex.putBoolean(EX_SUMMARY, true);
        Notification.Builder b = new Notification.Builder(ctx, channel)
                .setSmallIcon(R.drawable.ic_notif)
                .setSubText(proxy != null ? null : label(ctx, pkg))
                .setContentTitle(title)
                .setContentText(body)
                .setWhen(when)
                .setShowWhen(true)
                .setGroup("lf|" + cardKey)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setOnlyAlertOnce(true)
                .addExtras(ex);
        notify(ctx, proxy, summaryId(cardKey), b.build());
    }

    static void cancelCard(Context ctx, String cardKey) {
        if (cardKey.equals(topCard)) topCard = null;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        nm.cancel(cardId(cardKey));
        nm.cancel(summaryId(cardKey));
        String proxy = Proxies.forSource(ctx, sourceOfCard(cardKey));
        if (proxy != null) {
            try {
                nm.cancelAsPackage(proxy, null, cardId(cardKey));
                nm.cancelAsPackage(proxy, null, summaryId(cardKey));
            } catch (RuntimeException ignored) {
            }
        }
        cancelItems(ctx, cardKey, proxy, java.util.Collections.emptySet());
        cancelGroup(ctx, cardKey, proxy);
        boxIds.remove(cardKey);
        idOverride.remove(cardKey);
        Store.get(ctx).peeked.remove(cardKey);
        Store.get(ctx).saveCardsSoon();
        // Update (or remove, if this was the last card) the app's stack header.
        cleanupOldLayouts(ctx, proxy, sourceOfCard(cardKey), java.util.Collections.emptyList());
    }

    private static RemoteViews views(Context ctx, int layout, CharSequence title, CharSequence body, Icon avatar, int lines) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layout);
        rv.setTextViewText(R.id.title, title);
        rv.setTextViewText(R.id.body, body);
        rv.setInt(R.id.body, "setMaxLines", lines);
        if (avatar != null) {
            rv.setImageViewIcon(R.id.avatar, avatar);
            rv.setViewVisibility(R.id.avatar, View.VISIBLE);
            rv.setViewOutlinePreferredRadius(R.id.avatar, 20, TypedValue.COMPLEX_UNIT_DIP);
        } else {
            rv.setViewVisibility(R.id.avatar, View.GONE);
        }
        return rv;
    }

    /**
     * The latest messages of a chat, oldest first, one per line. Built backwards from the newest
     * message so the newest one is always shown in full and older ones fill the remaining space.
     */
    private static CharSequence chatText(Store.Conv c, int budget) {
        ArrayList<CharSequence> lines = new ArrayList<>();
        int used = 0;
        for (int i = c.msgs.size() - 1; i >= 0; i--) {
            Store.Msg m = c.msgs.get(i);
            SpannableStringBuilder line = new SpannableStringBuilder();
            CharSequence who = m.mine ? "You" : (c.groupChat ? m.sender : null);
            if (who != null) {
                line.append(who).append(": ");
                line.setSpan(new StyleSpan(Typeface.BOLD), 0, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            line.append(m.text);
            if (!lines.isEmpty() && used + line.length() > budget) break;
            lines.add(0, line);
            used += line.length() + 1;
        }
        SpannableStringBuilder out = new SpannableStringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) out.append('\n');
            out.append(lines.get(i));
        }
        return out;
    }

    /** For an app card: newest item in full, then older items with their titles in bold. */
    private static CharSequence appText(List<Store.Conv> list) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        out.append(cut(list.get(0).last().text, 600));
        for (int i = 1; i < list.size() && i < 6; i++) {
            Store.Conv c = list.get(i);
            out.append("\n\n");
            int start = out.length();
            out.append(c.title != null ? c.title : "");
            out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.append('\n').append(cut(c.last().text, 160));
        }
        return out;
    }

    private static CharSequence cut(CharSequence s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return new SpannableStringBuilder(s, 0, Cut.end(s, max)).append('…');
    }

    /** First tap opens the quick preview (PeekActivity); "Open" in there opens the real app. */
    private static PendingIntent previewIntent(Context ctx, String cardKey) {
        Intent i = new Intent(ctx, PeekActivity.class)
                .putExtra(PeekActivity.EX_CARD, cardKey)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return PendingIntent.getActivity(ctx, cardId(cardKey), i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Everything worth reading, for the preview. */
    static CharSequence fullText(Store.Conv head, List<Store.Conv> list) {
        return head.messaging ? chatText(head, 4000) : appText(list);
    }

    private static final HashMap<Object, Icon> smallIcons = new HashMap<>();

    /**
     * The original app's own status-bar icon (WhatsApp's phone bubble, Gmail's envelope ...),
     * so the status bar and the card show the real app, not Latest First.
     */
    private static Icon sourceSmallIcon(Context ctx, Store.Conv head) {
        Icon fallback = Icon.createWithResource(ctx, R.drawable.ic_notif);
        if (head.smallIcon == null) return fallback;
        Object k = iconKey(head.pkg, head.smallIcon);
        Icon cached = smallIcons.get(k);
        if (cached != null) return cached;
        Icon out = fallback;
        try {
            Drawable d = head.smallIcon.loadDrawable(ctx);
            if (d != null) {
                int px = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 24,
                        ctx.getResources().getDisplayMetrics()));
                Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
                d.setBounds(0, 0, px, px);
                d.draw(new Canvas(bmp));
                out = Icon.createWithBitmap(bmp);
            }
        } catch (Exception ignored) {
        }
        if (smallIcons.size() > 200) smallIcons.clear();
        smallIcons.put(k, out);
        return out;
    }

    /**
     * Reply / Mark as read go through our receiver first, so we can pass the action on to the
     * original app and then update or remove our card. Buttons that open an app pass straight through.
     */
    private static Notification.Action wrap(Context ctx, Store.Conv c, Notification.Action a, int idx) {
        if (a.actionIntent.isActivity()) return a;
        Intent i = new Intent(ctx, ActionReceiver.class)
                .setAction(ActionReceiver.ACTION_FORWARD)
                .putExtra(ActionReceiver.EX_KEY, c.key)
                .putExtra(ActionReceiver.EX_ORIGINAL, a);
        RemoteInput[] inputs = a.getRemoteInputs();
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (inputs != null && inputs.length > 0 ? PendingIntent.FLAG_MUTABLE : PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, c.key.hashCode() * 31 + idx, i, flags);
        Notification.Action.Builder ab = new Notification.Action.Builder(a.getIcon(), a.title, pi)
                .setAllowGeneratedReplies(a.getAllowGeneratedReplies())
                .setSemanticAction(a.getSemanticAction());
        if (inputs != null) for (RemoteInput r : inputs) ab.addRemoteInput(r);
        return ab.build();
    }

    /** Removes conversations and redraws (or removes) the cards they were on. */
    static void removeConvs(Context ctx, List<Store.Conv> gone) {
        Store s = Store.get(ctx);
        HashSet<String> cards = new HashSet<>();
        for (Store.Conv c : gone) {
            s.convs.remove(c.key);
            cards.add(cardKey(c));
        }
        for (String k : cards) {
            if (convsOfCard(s, k).isEmpty()) cancelCard(ctx, k);
            else postCard(ctx, k, false);
        }
    }

    /** Drops the oldest cards if we are close to Android's per-app notification limit. */
    private static void trim(Context ctx) {
        Store s = Store.get(ctx);
        HashMap<String, Long> cards = new HashMap<>();
        for (Store.Conv c : s.convs.values()) {
            String k = cardKey(c);
            Long t = cards.get(k);
            if (t == null || c.lastTime() > t) cards.put(k, c.lastTime());
        }
        if (cards.size() <= MAX_CARDS) return;
        List<String> keys = new ArrayList<>(cards.keySet());
        keys.sort((a, b) -> Long.compare(cards.get(a), cards.get(b)));
        for (int i = 0; i < keys.size() - MAX_CARDS; i++) {
            String k = keys.get(i);
            for (Store.Conv c : convsOfCard(s, k)) s.convs.remove(c.key);
            cancelCard(ctx, k);
        }
    }

    private static boolean notify(Context ctx, String proxy, int id, Notification n) {
        // RULE: a notification is only ever posted under ITS OWN app's helper (or under
        // Latest First when that app has no helper). Posting one app's content under another app's
        // helper showed the wrong icon and name (and Android merged it with that app's card).
        String src = n.extras == null ? null : n.extras.getString(EX_PKG);
        if (src != null && !java.util.Objects.equals(proxy, Proxies.forSource(ctx, src))
                && !(proxy != null && Proxies.family(ctx, src).contains(proxy))) {
            Dbg.w("LatestFirst", "refused: " + src + " posted as " + proxy);
            return false;
        }
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (proxy != null) {
                nm.notifyAsPackage(proxy, null, id, n);
                return true;
            }
            if (!nm.areNotificationsEnabled()) return false;
            nm.notify(id, n);
            return true;
        } catch (RuntimeException e) {
            Dbg.w("LatestFirst", "notify failed", e);
            return false;
        }
    }
}
