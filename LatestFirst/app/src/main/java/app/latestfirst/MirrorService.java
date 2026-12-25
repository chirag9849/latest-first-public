package app.latestfirst;

import android.app.AppOpsManager;
import android.app.Notification;
import android.app.Person;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.PowerManager;
import android.os.Process;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads every notification, hides the original, and re-posts it through {@link Poster} so that:
 *  - all of them share one channel and are ordered purely by when they last got something new;
 *  - a message that already alerted once never alerts again, however often the app re-posts it.
 */
public class MirrorService extends NotificationListenerService {
    private static final String TAG = "LatestFirst";
    private static final long BATCH_MS = 40;
    private static final long MIN_GAP_MS = 230;
    private final Map<String, Long> lastHandled = new HashMap<>();
    private static final long POLL_MS = 15_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Runnable> pendingPkgs = new HashMap<>();
    private Store store;
    private boolean connected;
    private boolean receiverOn;
    private long lastUsageCheck;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            checkOpenedApps();
            schedulePoll();
        }
    };

    private final Runnable lockRefresh = () -> Poster.refreshForLock(this);
    private final Runnable mergeCheck = () -> Poster.repairMerged(this);
    private long lastLockRefresh;
    /** Phone unlocked since the cards were last refreshed for the lock screen. */
    private boolean unlockedSinceRefresh = true;

    /** When the lock screen list is refreshed: "on" = screen turns on while locked, "off" = after the screen goes off. */
    private String lockRefreshAt() {
        return getSharedPreferences("lf_style", MODE_PRIVATE).getString("lock_refresh_at", "on");
    }

    /** Test hooks (debug builds only): adb shell am broadcast -a app.latestfirst.DEBUG --es what refresh */
    private final BroadcastReceiver debug = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String what = intent.getStringExtra("what");
            Dbg.d(TAG, "debug " + what);
            if ("refresh".equals(what)) Poster.refreshForLock(MirrorService.this);
            else if ("lockmode".equals(what))
                getSharedPreferences("lf_style", MODE_PRIVATE).edit().putString("lock_refresh_at", intent.getStringExtra("v")).apply();
            else if ("unlive".equals(what) && store != null) store.clearLiveChannels();
            else if ("badreset".equals(what)) Poster.resetBadHelpers(MirrorService.this);
            else if ("buzz".equals(what)) Buzz.strong(MirrorService.this, true);
            else if ("buzzmode".equals(what)) Buzz.setMode(MirrorService.this, intent.getStringExtra("v"));
            else if ("spamscan".equals(what)) spamScan();
            else if ("spamclean".equals(what)) spamClean();
            else if ("spamforget".equals(what)) {
                Spam.forgetPkg(MirrorService.this, intent.getStringExtra("v"));
                Trial.forgetPkg(MirrorService.this, intent.getStringExtra("v"));
            } else if ("trialreport".equals(what)) Dbg.d(TAG, Trial.report(MirrorService.this));
        }
    };
    private boolean debugOn;

    /** Apps and helpers installed or removed: helpers are picked up at once; a removed app's card goes. */
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String pkg = intent.getData() == null ? null : intent.getData().getSchemeSpecificPart();
            if (pkg == null || store == null) return;
            if (Proxies.isProxy(pkg)) {
                Proxies.invalidate();
                return;
            }
            if (!Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    || intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            List<Store.Conv> gone = store.convsFor(pkg);
            if (gone.isEmpty()) return;
            Dbg.d(TAG, pkg + " was uninstalled: removing its card");
            Poster.removeConvs(MirrorService.this, new ArrayList<>(gone));
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                unlockedSinceRefresh = true;
                ShadeHelper.forceOff(ctx, "unlocked");
            }
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                handler.removeCallbacks(poll);
                ShadeHelper.forceOff(ctx, "screen off");
                // Lock screen list, prepared while the screen is off (mode "off"): cards updated in
                // place count as new for the lock screen. Only once per unlock, so it can never loop.
                if ("off".equals(lockRefreshAt()) && unlockedSinceRefresh) {
                    unlockedSinceRefresh = false;
                    handler.removeCallbacks(lockRefresh);
                    handler.postDelayed(lockRefresh, 1500);
                }
                // OxygenOS hides, on the lock screen, notifications that were already there while
                // the phone was unlocked. Post every card afresh so the lock screen shows the list.
                // (Re-posting cards here woke the screen on every post: disabled.)
            } else {
                checkOpenedApps();
                schedulePoll();
                // Anything Android merged while the screen was off gets repaired now.
                handler.removeCallbacks(mergeCheck);
                if (Poster.mayMerge(MirrorService.this)) handler.postDelayed(mergeCheck, 1500);
                // Woken up on the lock screen: OxygenOS leaves out notifications that were already
                // there while the phone was unlocked, so post the cards afresh now. Only here (the
                // screen is already on); doing it at screen-off woke the screen again and again.
                android.app.KeyguardManager km = getSystemService(android.app.KeyguardManager.class);
                long now = android.os.SystemClock.uptimeMillis();
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) && Poster.anyOpen()) Poster.foldAll(ctx);
                // A stack that folded while the screen was off: newer stacks go back above it.
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) Poster.screenOn(ctx);
                // Updates from the phone: at most one check a day, and only with the key set.
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) Updater.maybeCheck(ctx);
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) && !pendingRedraw.isEmpty()) {
                    handler.removeCallbacks(redrawNow);
                    handler.postDelayed(redrawNow, 400);
                }
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) && km != null && km.isKeyguardLocked()
                        && "on".equals(lockRefreshAt()) && unlockedSinceRefresh && now - lastLockRefresh > 20_000) {
                    lastLockRefresh = now;
                    unlockedSinceRefresh = false;
                    handler.removeCallbacks(lockRefresh);
                    handler.postDelayed(lockRefresh, 100);
                }
            }
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onListenerConnected() {
        connected = true;
        live = this;
        store = Store.get(this);
        Poster.ensureChannel(this);
        lastUsageCheck = System.currentTimeMillis();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screen, f);
        receiverOn = true;
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(packages, pf, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(packages, pf);
        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 33) {
            // Only senders holding DUMP may use the test hooks: adb's shell has it, ordinary apps can't get it.
            registerReceiver(debug, new IntentFilter("app.latestfirst.DEBUG"), android.Manifest.permission.DUMP, null,
                    Context.RECEIVER_EXPORTED);
            debugOn = true;
        }

        Watch.working(this);
        Watch.schedule(this);
        restoreOwn();
        Spam.dropShadeCard(this);
        // Take over whatever is already in the shade, without buzzing for any of it. Oldest app
        // first, so the newest ends up on top.
        Map<String, Long> pkgs = new HashMap<>();
        shownNative.clear();
        for (StatusBarNotification sbn : active()) {
            if (sbn.getId() == HELPER_DOWN_ID && getPackageName().equals(sbn.getPackageName())) warned.add(sbn.getTag());
            if (store.enabled() && hideAlwaysOn(sbn)) continue;
            pkgs.merge(sbn.getPackageName(), sbn.getPostTime(), Math::max);
            if (!isOurs(sbn.getPackageName())) shownNative.add(sbn.getKey());
        }
        List<String> order = new ArrayList<>(pkgs.keySet());
        order.sort((a, b) -> Long.compare(pkgs.get(a), pkgs.get(b)));
        landed.clear();
        for (String p : order) handlePackage(p, false);
        Poster.settle(this, new ArrayList<>(landed));
        schedulePoll();
        // Tap-to-open needs the shade helper. Android can switch it off (e.g. after an update);
        // if so, say so once instead of silently opening apps on the first tap.
        handler.postDelayed(this::remindHelper, 20_000);
    }

    private static final long HIDE_MS = 30L * 24 * 60 * 60_000L;

    /**
     * Home IR's always-on "Connected" notice, never to be seen. An always-on
     * notice cannot be dismissed, only snoozed; the app and its link keep running. When the
     * snooze ends or the app posts it afresh, it comes here again.
     */
    private boolean hideAlwaysOn(StatusBarNotification sbn) {
        if (!"com.homevoice.homeir".equals(sbn.getPackageName())
                || !"link".equals(sbn.getNotification().getChannelId())) return false;
        snoozeNotification(sbn.getKey(), HIDE_MS);
        Dbg.d(TAG, "hidden (always-on) " + sbn.getPackageName());
        return true;
    }

    private static final int HELPER_REMINDER_ID = 0x5ade;

    private void remindHelper() {
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        if (ShadeHelper.running() || ShadeHelper.canSwitch(this)) {
            nm.cancel(HELPER_REMINDER_ID);
            return;
        }
        Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, HELPER_REMINDER_ID, i,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.Notification n = new android.app.Notification.Builder(this, Poster.CHANNEL_QUIET)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Turn Latest First back on in Accessibility")
                .setContentText("Needed so one tap opens a stack. Tap here → Latest First → On.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(HELPER_REMINDER_ID, n);
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        if (live == this) live = null;
        handler.removeCallbacksAndMessages(null);
        pendingPkgs.clear();
        if (receiverOn) {
            try {
                unregisterReceiver(screen);
                unregisterReceiver(packages);
            } catch (IllegalArgumentException ignored) {
            }
            receiverOn = false;
        }
        if (debugOn) {
            try {
                unregisterReceiver(debug);
            } catch (IllegalArgumentException ignored) {
            }
            debugOn = false;
        }
        if (store != null) store.saveSeen();
        // If the system drops us (low memory, OS update), ask to be reconnected right away.
        try {
            requestRebind(new android.content.ComponentName(this, MirrorService.class));
        } catch (RuntimeException ignored) {
        }
    }

    // ---------------------------------------------------------------- events

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (!connected || sbn == null) return;
        String pkg = sbn.getPackageName();
        if (pkg.equals(getPackageName()) || Proxies.isProxy(pkg)) {
            Poster.boxShown(pkg, sbn.getId());
            Buzz.posted(this, pkg, sbn.getId());
            workingHelpers.add(pkg);
            // Our card for that app is showing: now the originals can go.
            String src = sbn.getNotification().extras.getString(Poster.EX_PKG);
            List<String> orig = src == null ? null : waiting.remove(src);
            if (orig != null) cancelOriginals(orig);
            if (src != null && warned.remove(src))
                getSystemService(android.app.NotificationManager.class).cancel(src, HELPER_DOWN_ID);
            // Android may merge our cards a moment after they're posted (only possible when one
            // package holds two of them): check, then repair.
            if (Poster.mayMerge(this)) {
                handler.removeCallbacks(mergeCheck);
                handler.postDelayed(mergeCheck, 3000);
            }
            return;
        }
        if (!store.enabled()) return;
        if (hideAlwaysOn(sbn)) return;
        // Moneycontrol / ET pushes whose text Android hid (ET's "Profit Booked..."): spam.
        if (!isSummary(sbn) && "otp".equals(whyNot(sbn))) {
            Spam.Entry hid = null;
            try {
                hid = Spam.hiddenByAndroid(this, sbn);
            } catch (RuntimeException e) {
                Dbg.e(TAG, "spam check failed", e);
            }
            if (hid != null) {
                skipSpam(sbn, hid);
                return;
            }
        }
        // A notice that stays with the phone, posted new (not an update: updates don't move rows),
        // is now above our newest card.
        boolean isNew = shownNative.add(sbn.getKey());
        if (shownNative.size() > 500) shownNative.clear();
        if (!store.isMirrored(this, pkg)) {
            // Apps left as normal notifications still get the spam filter (not the phone's own apps).
            if (!Store.isSystemApp(pkg) && !isSummary(sbn) && mirrorable(sbn)) {
                Spam.Entry spam = null;
                try {
                    spam = Spam.check(this, store, sbn, isChatLike(sbn), convKey(sbn));
                } catch (RuntimeException e) {
                    Dbg.e(TAG, "spam check failed", e);
                }
                if (spam != null) {
                    skipSpam(sbn, spam);
                    return;
                }
            }
            if (isNew) Poster.somethingPosted();
            store.noteApp(pkg);
            bumpIfUpdated(sbn);
            return;
        }
        if (isNew && !mirrorable(sbn) && !isSummary(sbn)) Poster.somethingPosted(); // stays with the phone
        // Spam (promos, subscription pushes, scams): removed at once, never a card; it goes to the
        // quiet "Spam" notification at the bottom of the shade instead.
        if (!isSummary(sbn) && mirrorable(sbn)) {
            Spam.Entry spam = null;
            try {
                spam = Spam.check(this, store, sbn, isChatLike(sbn), convKey(sbn));
            } catch (RuntimeException e) {
                Dbg.e(TAG, "spam check failed", e);   // when in doubt, show it
            }
            if (spam != null) {
                skipSpam(sbn, spam);
                return;
            }
            skippedKeys.remove(sbn.getKey());
        }
        // Apps often post a chat and its group header a few ms apart; handle them together.
        Runnable r = pendingPkgs.remove(pkg);
        if (r != null) handler.removeCallbacks(r);
        r = () -> {
            pendingPkgs.remove(pkg);
            lastHandled.put(pkg, android.os.SystemClock.uptimeMillis());
            handlePackage(pkg, true);
        };
        pendingPkgs.put(pkg, r);
        // At most ~4 card posts a second per app: Android silently drops faster updates.
        long wait = BATCH_MS;
        Long last = lastHandled.get(pkg);
        if (last != null) wait = Math.max(wait, last + MIN_GAP_MS - android.os.SystemClock.uptimeMillis());
        handler.postDelayed(r, wait);
    }

    /** Notifications we removed as spam (so the batch round doesn't pick them up again). */
    private final HashSet<String> skippedKeys = new HashSet<>();

    private void skipSpam(StatusBarNotification sbn, Spam.Entry e) {
        String key = sbn.getKey();
        skippedKeys.add(key);
        if (skippedKeys.size() > 300) skippedKeys.clear();
        // The same notification was on a card before (an app rewrote it into a promo): take it off.
        // Not for chats and texts: the earlier messages on that card are real and stay.
        Store.Conv old = e.chat ? null : store.convs.get(convKey(sbn));
        if (old != null) Poster.removeConvs(this, new ArrayList<>(java.util.Collections.singletonList(old)));
        try {
            cancelNotifications(new String[]{key});
        } catch (RuntimeException ignored) {
        }
        Spam.record(this, e);
        // A group header left with nothing under it goes too.
        final String pkg = sbn.getPackageName();
        final String group = sbn.getGroupKey();
        if (!isSummary(sbn) && sbn.getNotification().getGroup() != null) store.noteGroup(group);
        handler.postDelayed(() -> {
            StatusBarNotification[] now = active();
            List<String> lone = new ArrayList<>();
            for (StatusBarNotification s : now) {
                if (!pkg.equals(s.getPackageName()) || !isSummary(s) || !String.valueOf(group).equals(s.getGroupKey())) continue;
                boolean kids = false;
                for (StatusBarNotification o : now)
                    if (o != s && pkg.equals(o.getPackageName()) && !isSummary(o) && String.valueOf(group).equals(o.getGroupKey())) kids = true;
                if (!kids) lone.add(s.getKey());
            }
            if (!lone.isEmpty()) cancelOriginals(lone);
        }, 600);
    }

    /**
     * Moves promos that were already on cards (from before the filter existed) into Spam: same
     * rules as new ones, plain notifications only (chats are left alone). Screen must be on: the
     * cards are redrawn in place.
     */
    private void spamClean() {
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            Dbg.d(TAG, "spamclean: screen off, not now");
            return;
        }
        List<Store.Conv> gone = new ArrayList<>();
        for (Store.Conv c : new ArrayList<>(store.convs.values())) {
            if (c.messaging || c.msgs.isEmpty()) continue;
            Store.Msg m = c.last();
            Spam.Entry e = Spam.judgeExisting(this, c.pkg, String.valueOf(c.title),
                    m.text == null ? "" : m.text.toString(), m.time);
            if (e == null) continue;
            Spam.record(this, e);
            gone.add(c);
        }
        Dbg.d(TAG, "spamclean: moved " + gone.size() + " to Spam");
        if (!gone.isEmpty()) {
            // So an app re-sending one of them can't bring it back as a card.
            for (Store.Conv c : gone) for (Store.Msg m : c.msgs) if (m.id != null) store.markCleared(m);
            Poster.removeConvs(this, gone);
        }
    }

    /** Test hook: what the spam filter would say about everything up now and on the cards (log only). */
    private void spamScan() {
        for (StatusBarNotification sbn : active()) {
            if (isOurs(sbn.getPackageName()) || isSummary(sbn)) continue;
            Bundle ex = sbn.getNotification().extras;
            SpamRules.Verdict v = SpamRules.judge(SpamRules.appKind(sbn.getPackageName()), String.valueOf(ex.getCharSequence(Notification.EXTRA_TITLE)),
                    String.valueOf(ex.getCharSequence(Notification.EXTRA_TEXT)), false, false);
            Dbg.d(TAG, "scan up  " + sbn.getPackageName() + " score " + v.score + (v.reason != null ? " SKIP " + v.reason : "") + " | "
                    + Dbg.name(ex.getCharSequence(Notification.EXTRA_TITLE)));
        }
        for (Store.Conv c : store.convs.values()) {
            for (Store.Msg m : c.msgs) {
                SpamRules.Verdict v = SpamRules.judge(c.messaging ? SpamRules.Kind.CHAT : SpamRules.appKind(c.pkg),
                        String.valueOf(c.title), String.valueOf(m.text), c.groupChat, false);
                Dbg.d(TAG, "scan card " + c.pkg + " score " + v.score + (v.reason != null ? " SKIP " + v.reason : "") + " | " + Dbg.name(c.title));
            }
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
        if (!connected || sbn == null) return;
        if (!isOurs(sbn.getPackageName())) {
            skippedKeys.remove(sbn.getKey());
            shownNative.remove(sbn.getKey());
            if (reason != REASON_SNOOZED) nativeSeen.remove(sbn.getKey());
            if (reason == REASON_APP_CANCEL || reason == REASON_APP_CANCEL_ALL) withdrawn(sbn);
            return;
        }
        // Only react to things *you* did. Our own cancels are already in the store, and removals by
        // the system (e.g. while Latest First is being updated) must not erase the saved cards.
        // (Not REASON_GROUP_SUMMARY_CANCELED: that also happens when *we* remove a group's header, and
        // must never be read as you clearing everything under it.)
        boolean byYou = reason == REASON_CLICK || reason == REASON_CANCEL || reason == REASON_CANCEL_ALL;
        if (reason == REASON_TIMEOUT) {
            // The phone expired an old card (OxygenOS: after 3 days): its messages go with it, so
            // they can't come back after a restart.
            Bundle tx = sbn.getNotification().extras;
            String tc = tx.getString(Poster.EX_CARD);
            if (tc != null && !tx.containsKey(Poster.EX_ITEM) && !tx.getBoolean(Poster.EX_HEADER)
                    && sbn.getId() == Poster.cardId(tc)) {
                for (Store.Conv c : Poster.convsOfCard(store, tc)) store.convs.remove(c.key);
                store.saveCardsSoon();
            }
            return;
        }
        if (!byYou) return;
        Bundle ex = sbn.getNotification().extras;
        String pkg = ex.getString(Poster.EX_PKG);
        if (pkg == null) return;
        String card = ex.getString(Poster.EX_CARD);
        if (card == null) return;
        if (ex.getBoolean(Poster.EX_HEADER) && reason != REASON_CANCEL_ALL) {
            // You swiped the group's header away: fold the group back into one stack.
            store.viewState.remove(card);
            Poster.postCard(this, card, false);
            return;
        }
        String item = ex.getString(Poster.EX_ITEM);
        if (ex.getBoolean(Poster.EX_HEADER) || item != null) {
            if (item == null) item = "";
            if (reason == REASON_CANCEL_ALL) {
                // "Clear all" in the shade, or you swiped the whole group away: all of it goes.
                store.viewState.remove(card);
                store.clearConvs(Poster.convsOfCard(store, card));
                Poster.cancelCard(this, card);
            } else {
                // You swiped one message's box away: only that message goes.
                Poster.clearOne(this, card, item);
            }
            return;
        }
        String head = ex.getString(Poster.EX_HEAD);
        if (reason == REASON_CLICK && head != null) {
            // You tapped the stack and opened its newest notification: only that one is done.
            // The rest of the stack comes straight back, quietly, like on iPhone.
            Store.Conv hc = store.convs.get(head);
            if (hc != null) store.clearConvs(java.util.Collections.singletonList(hc));
            if (Poster.convsOfCard(store, card).isEmpty()) Poster.cancelCard(this, card);
            else Poster.postCard(this, card, false);
            return;
        }
        // You swiped the stack away: clear all of it (and an app re-sending it can't bring it back).
        store.clearConvs(Poster.convsOfCard(store, card));
        Poster.cancelCard(this, card);
    }

    // ---------------------------------------------------------------- normal notifications

    /** Last content we saw for each normal (not taken over) notification. */
    private final HashMap<String, Integer> nativeSeen = new HashMap<>();
    /** Other apps' notifications currently up (to tell a new post from an update). */
    private final HashSet<String> shownNative = new HashSet<>();
    /** Notifications we just snoozed, so we can recognise their return. */
    private final HashSet<String> bumping = new HashSet<>();

    /**
     * Normal notifications keep their own look. But when one quietly updates with new content,
     * Android leaves it where it was. Snoozing it for a moment makes Android put it back on top.
     */
    private void bumpIfUpdated(StatusBarNotification sbn) {
        if (!mirrorable(sbn) || isSummary(sbn)) return;
        String key = sbn.getKey();
        int h = contentHash(sbn);
        Integer prev = nativeSeen.put(key, h);
        if (nativeSeen.size() > 300) nativeSeen.clear();
        if (bumping.remove(key)) return;           // this is it coming back from our snooze
        if (prev == null || prev == h) return;     // brand new (already on top) or nothing changed
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) return; // a re-post now would wake the screen
        bumping.add(key);
        try {
            snoozeNotification(key, 120);
            Dbg.d(TAG, "bumped " + key.trim());
        } catch (RuntimeException e) {
            bumping.remove(key);
        }
    }

    private static int contentHash(StatusBarNotification sbn) {
        Bundle ex = sbn.getNotification().extras;
        StringBuilder sb = new StringBuilder();
        sb.append(ex.getCharSequence(Notification.EXTRA_TITLE)).append('\n')
                .append(ex.getCharSequence(Notification.EXTRA_TEXT)).append('\n')
                .append(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
        Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0 && msgs[msgs.length - 1] instanceof Bundle) {
            Bundle last = (Bundle) msgs[msgs.length - 1];
            sb.append('\n').append(msgs.length).append(last.getCharSequence("text")).append(last.getLong("time"));
        }
        return sb.toString().hashCode();
    }

    // ---------------------------------------------------------------- core

    private void handlePackage(String pkg, boolean allowAlert) {
        if (isOurs(pkg)) return;
        try {
            handlePackageUnsafe(pkg, allowAlert);
        } catch (RuntimeException e) {
            // One odd notification must never take the whole service down; the original stays put.
            Dbg.e(TAG, "failed on " + pkg, e);
        }
    }

    private void handlePackageUnsafe(String pkg, boolean allowAlert) {
        store.noteApp(pkg);
        if (!store.enabled() || !store.isMirrored(this, pkg)) {
            Dbg.d(TAG, pkg + ": not mirrored");
            return;
        }

        List<StatusBarNotification> mine = new ArrayList<>();
        Set<String> unsafeGroups = new HashSet<>();
        for (StatusBarNotification sbn : active()) {
            if (!pkg.equals(sbn.getPackageName())) continue;
            if (skippedKeys.contains(sbn.getKey())) continue;   // spam, already removed
            learnLive(sbn);
            mine.add(sbn);
            if (!mirrorable(sbn)) unsafeGroups.add(sbn.getGroupKey());
        }

        List<StatusBarNotification> summaries = new ArrayList<>();
        Map<String, Integer> sigBefore = new HashMap<>();       // our card -> content before this round
        List<String> dismissedAgain = new ArrayList<>();         // re-sent things you had dismissed
        Map<String, String> cardOf = new HashMap<>();          // original key -> our card
        LinkedHashMap<String, Boolean> touched = new LinkedHashMap<>(); // our card -> should it alert?
        // Cards with something new on them, alerting or not: those belong on top.
        Set<String> fresh = new HashSet<>();                   // never seen before
        Set<String> risen = new HashSet<>();                   // seen before, but the card's time moved up
        List<StatusBarNotification> newChats = new ArrayList<>(); // for the muted-chat check below
        for (StatusBarNotification sbn : mine) {
            if (!mirrorable(sbn)) {
                Dbg.d(TAG, pkg + ": leaving (" + whyNot(sbn) + ") " + sbn.getKey().trim());
                continue;
            }
            if (isSummary(sbn)) {
                summaries.add(sbn);
                continue;
            }
            Store.Conv c = store.conv(convKey(sbn), pkg);
            String card = Poster.cardKey(c);
            if (!sigBefore.containsKey(card)) sigBefore.put(card, cardSig(card));
            if (sbn.getNotification().getGroup() != null) store.noteGroup(sbn.getGroupKey());
            long before = newestIn(c);
            boolean alert = absorb(c, sbn, true);
            if (absorbedOnlyCleared) {
                // Everything in it is something you already dismissed (an app re-sending old
                // messages): it goes as well, quietly, instead of coming back.
                if (c.msgs.isEmpty()) store.convs.remove(c.key);
                dismissedAgain.add(sbn.getKey());
                continue;
            }
            if (alert) fresh.add(card);
            else if (before > 0 && newestIn(c) > before) risen.add(card);
            boolean chat = isChatLike(sbn) || store.isChatApp(pkg);
            if (alert && allowAlert && isChatLike(sbn)) newChats.add(sbn);
            // The app (or you) made this one silent, or Do Not Disturb holds it: our copy is silent too.
            if (alert && !wouldAlert(sbn)) alert = false;
            // "Alert only once": a changed text of the same notification is an update, not news. Not for
            // chats: some set this on every message.
            if (before > 0 && !chat && (sbn.getNotification().flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0) alert = false;
            Boolean prev = touched.get(card);
            touched.put(card, (prev != null && prev) || alert);
            cardOf.put(sbn.getKey(), card);
        }

        Set<String> loneGroups = loneHeaders(pkg, mine, summaries);

        for (StatusBarNotification sbn : newChats) logChatSignals(sbn, summaries);

        // Post our cards first, and only remove an original once its card is definitely up.
        Set<String> posted = new HashSet<>();
        String helper0 = Proxies.forSource(this, pkg);
        boolean helperWorks = helper0 != null && workingHelpers.contains(helper0);
        int untouched = 0;
        for (Map.Entry<String, Boolean> e : touched.entrySet()) {
            String card = e.getKey();
            boolean alert = allowAlert && e.getValue();
            // The app only re-sent what our card already shows (WhatsApp does this a lot): leave the
            // card alone. Updating it would wake the screen and redraw it for nothing.
            Integer before = sigBefore.get(card);
            boolean news = fresh.contains(card) || risen.contains(card);
            if (!news && helperWorks && before != null && before == cardSig(card)
                    && Boolean.TRUE.equals(isShowing(helper0, Poster.cardId(card)))) {
                posted.add(card);
                untouched++;
                continue;
            }
            if (news ? Poster.postNews(this, card, alert) : Poster.postCard(this, card, false)) {
                posted.add(card);
                Dbg.d(TAG, pkg + ": card up alert=" + alert + " fresh=" + news);
                if (news) landed.add(card);
                // Not a new message, only a later time: a card newer than that goes back above it.
                if (news && !fresh.contains(card)) Poster.settle(this, java.util.Collections.singletonList(card));
            } else Dbg.w(TAG, pkg + ": could not post card " + card);
        }
        for (StatusBarNotification s : summaries) summaryKeys.add(s.getKey());
        List<String> toCancel = new ArrayList<>();
        Set<String> groupsWithLeftovers = new HashSet<>(unsafeGroups);
        groupsWithLeftovers.addAll(loneGroups);
        for (StatusBarNotification sbn : mine) {
            String card = cardOf.get(sbn.getKey());
            if (card == null) continue;
            if (posted.contains(card)) toCancel.add(sbn.getKey());
            else groupsWithLeftovers.add(sbn.getGroupKey());
        }
        // Cancelling a group header also cancels its children, so only do it when every
        // notification in that group made it onto a card.
        for (StatusBarNotification s : summaries) {
            if (!groupsWithLeftovers.contains(s.getGroupKey())) toCancel.add(s.getKey());
        }
        if (!dismissedAgain.isEmpty()) {
            Dbg.d(TAG, pkg + ": " + dismissedAgain.size() + " re-sent that you had dismissed: removed");
            if (posted.isEmpty()) {
                // No card of ours to wait for: these (and a header left with nothing) go now.
                List<String> now = new ArrayList<>(dismissedAgain);
                for (StatusBarNotification s : summaries)
                    if (!groupsWithLeftovers.contains(s.getGroupKey())) now.add(s.getKey());
                cancelOriginals(now);
                toCancel.removeAll(now);
            } else {
                toCancel.addAll(dismissedAgain);
            }
        }
        Dbg.d(TAG, pkg + ": " + mine.size() + " seen, " + posted.size() + " cards, " + toCancel.size() + " replaced"
                + (untouched > 0 ? ", nothing new" : ""));
        if (!toCancel.isEmpty()) {
            // The phone can still reject a card after accepting it. So wait a moment, check that a
            // card from us is really showing, and only then remove the originals. If not, the
            // original notifications simply stay where they are.
            final List<String> keys = new ArrayList<>(toCancel);
            final String srcPkg = pkg;
            String helper = Proxies.forSource(this, srcPkg);
            if (helper != null && workingHelpers.contains(helper)) {
                // This app's helper is known to show our cards: remove the originals right away
                // (they'd otherwise flash for ~0.1-0.2 s), then check once that our card is up.
                cancelOriginals(keys);
                boolean alerted = allowAlert && touched.containsValue(true);
                checkCardUp(srcPkg, helper, newestOf(srcPkg), alerted, false);
            } else {
                replaceWhenShowing(srcPkg, keys);
            }
        }
        store.saveSeen();
        store.saveCardsSoon();
    }

    /** Helper apps whose cards have been seen showing (their posts work). */
    private static final Set<String> workingHelpers = new HashSet<>();

    /** Cards that went up with something new since the listener connected (used right after connecting). */
    private final java.util.LinkedHashSet<String> landed = new java.util.LinkedHashSet<>();

    /** Time of the newest message somebody sent you in this conversation; 0 if it has none. */
    private static long newestIn(Store.Conv c) {
        long t = 0;
        for (Store.Msg m : c.msgs) if (!m.mine) t = Math.max(t, m.time);
        return t;
    }

    private long newestOf(String srcPkg) {
        List<Store.Conv> list = store.convsFor(srcPkg);
        return list.isEmpty() ? 0 : list.get(0).lastTime();
    }

    /** Lone headers already looked at: key -> content. */
    private final HashMap<String, Integer> loneSeen = new HashMap<>();

    /**
     * Some apps put their text in the group's header and post nothing under it. A header is never on
     * a card, so removing it like the others would lose that text: it stays with the phone. (A header
     * whose group did send something is a leftover, and goes as before.) Returns those groups.
     */
    private Set<String> loneHeaders(String pkg, List<StatusBarNotification> mine, List<StatusBarNotification> summaries) {
        Set<String> with = new HashSet<>(), out = new HashSet<>();
        for (StatusBarNotification s : mine) if (!isSummary(s)) with.add(s.getGroupKey());
        for (StatusBarNotification s : summaries) {
            Bundle ex = s.getNotification().extras;
            if (with.contains(s.getGroupKey()) || store.groupSeen(s.getGroupKey())
                    || (s.getNotification().flags & 0x400 /* FLAG_AUTOGROUP_SUMMARY */) != 0
                    || (TextUtils.isEmpty(ex.getCharSequence(Notification.EXTRA_TITLE))
                    && TextUtils.isEmpty(ex.getCharSequence(Notification.EXTRA_TEXT)))) continue;
            out.add(s.getGroupKey());
            if (loneSeen.size() > 300) loneSeen.clear();
            int h = contentHash(s);
            Integer prev = loneSeen.put(s.getKey(), h);
            if (prev != null && prev == h) continue;
            Spam.Entry spam = null;
            try {
                spam = Spam.check(this, store, s, isChatLike(s), convKey(s));
            } catch (RuntimeException e) {
                Dbg.e(TAG, "spam check failed", e);
            }
            if (spam != null) {
                loneSeen.remove(s.getKey()); // sent again, it has to be judged again
                skipSpam(s, spam);
                continue;
            }
            Dbg.d(TAG, pkg + ": lone group header, leaving it with the phone");
            Poster.somethingPosted();
        }
        return out;
    }

    private static final int HELPER_DOWN_ID = 2603;
    /** Apps we have told you about: their helper can't show cards. */
    private final Set<String> warned = new HashSet<>();

    /**
     * The originals went at once, trusting this helper. Is the card really up? If not, post it once
     * more (Android drops posts that come too fast); if that fails too, the helper is blocked: tell
     * you, with the newest text, and keep the originals of what comes next.
     */
    private void checkCardUp(String srcPkg, String helper, long since, boolean alert, boolean again) {
        handler.postDelayed(() -> {
            List<Store.Conv> list = store.convsFor(srcPkg);
            if (list.isEmpty()) return; // you cleared it meanwhile
            long want = Math.min(since, list.get(0).lastTime());
            for (StatusBarNotification s : active()) {
                if (isOurs(s.getPackageName()) && srcPkg.equals(s.getNotification().extras.getString(Poster.EX_PKG))
                        && s.getNotification().when >= want) return;
            }
            Dbg.w(TAG, srcPkg + ": card not showing after replacing" + (again ? ", helper blocked" : ", posting it again"));
            if (!again) {
                Poster.postCard(this, Poster.cardKey(list.get(0)), alert, true);
                checkCardUp(srcPkg, helper, since, alert, true);
                return;
            }
            workingHelpers.remove(helper);
            warnHelperDown(srcPkg, helper, list.get(0));
        }, 1500);
    }

    private void warnHelperDown(String srcPkg, String helper, Store.Conv c) {
        warned.add(srcPkg);
        Intent i = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, helper).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.PendingIntent tap = android.app.PendingIntent.getActivity(this, srcPkg.hashCode(), i,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        String text = c.title + ": " + c.last().text;
        Notification n = new Notification.Builder(this, Poster.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(Poster.label(this, srcPkg) + ": its cards can't show")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text + "\n\nTap here and switch its notifications on."))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build();
        getSystemService(android.app.NotificationManager.class).notify(srcPkg, HELPER_DOWN_ID, n);
    }

    // ---------------------------------------------------------------- notices that end by themselves

    /**
     * The app removed one of its notifications (e.g. "hotspot on" ended, order delivered) while we
     * still had it: the copy on our card goes too.
     */
    private void withdrawn(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (store == null || isSummary(sbn) || !store.isMirrored(this, pkg)) return;
        Store.Conv c = store.convs.get(convKey(sbn));
        if (c == null) return;
        Dbg.d(TAG, pkg + ": app withdrew " + c.key + ", removing it from the card");
        java.util.ArrayList<Store.Conv> gone = new java.util.ArrayList<>();
        gone.add(c);
        Poster.removeConvs(this, gone);
    }

    /** Last title+text of each notification, to spot live-status notices (same one, changing text). */
    private final LinkedHashMap<String, Integer> lastContent = new LinkedHashMap<String, Integer>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> e) {
            return size() > 400;
        }
    };
    /** Per notification: quiet text changes so far and when the first one was. */
    private final LinkedHashMap<String, long[]> contentChanges = new LinkedHashMap<String, long[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, long[]> e) {
            return size() > 400;
        }
    };

    /**
     * A notification the app keeps rewriting (a counter, a status, a progress line) is a live
     * status: once we've replaced it, the app can no longer remove it when it's over. After the
     * same one changes its text twice, that app's channel stays with the phone from then on.
     * Chats, emails and summaries never count.
     */
    private void learnLive(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (isSummary(sbn) || isChatLike(sbn) || store.isChatApp(sbn.getPackageName())) return;
        String cat = n.category;
        if (Notification.CATEGORY_EMAIL.equals(cat) || Notification.CATEGORY_MESSAGE.equals(cat)
                || Notification.CATEGORY_SOCIAL.equals(cat)) return;
        String lk = liveKey(sbn);
        if (lk == null || store.liveChannels().contains(lk)) return;
        CharSequence t = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence x = n.extras.getCharSequence(Notification.EXTRA_TEXT);
        int h = (String.valueOf(t) + "\n" + x).hashCode();
        Integer prev = lastContent.put(sbn.getKey(), h);
        if (prev == null || prev == h) return;
        // Only quiet rewrites count (a counter or status updated without buzzing). A news app that
        // reuses one slot for each new headline buzzes every time: that's news, not a status.
        boolean quiet = (n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0
                || importanceOf(sbn) < android.app.NotificationManager.IMPORTANCE_DEFAULT;
        if (!quiet) return;
        long nowMs = System.currentTimeMillis();
        long[] ch = contentChanges.get(sbn.getKey());
        if (ch == null || nowMs - ch[1] > 30 * 60_000L) ch = new long[]{0, nowMs};
        ch[0]++;
        contentChanges.put(sbn.getKey(), ch);
        if (ch[0] < 2) return;
        store.addLiveChannel(lk);
        Dbg.d(TAG, sbn.getPackageName() + ": live status notice (" + lk + "), leaving it with the phone from now on");
        Store.Conv c = store.convs.get(convKey(sbn));
        if (c != null) {
            java.util.ArrayList<Store.Conv> gone = new java.util.ArrayList<>();
            gone.add(c);
            Poster.removeConvs(this, gone);
        }
    }

    /** A conversation (chat message, shortcut or conversation title): never a status. */
    private static boolean isChatLike(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        return n.extras.getParcelableArray(Notification.EXTRA_MESSAGES) != null
                || !TextUtils.isEmpty(n.getShortcutId())
                || n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) != null
                || Notification.CATEGORY_MESSAGE.equals(n.category);
    }

    private static String liveKey(StatusBarNotification sbn) {
        String ch = sbn.getNotification().getChannelId();
        return ch == null ? null : sbn.getPackageName() + "|" + ch;
    }

    /** Originals waiting for our card to appear, per app. */
    private final Map<String, List<String>> waiting = new HashMap<>();

    /**
     * Removes the originals once a card from us for that app is definitely showing. The phone
     * tells us itself (our card's own "posted" event); one look at the shade is the backstop.
     */
    private void replaceWhenShowing(String srcPkg, List<String> keys) {
        List<String> w = waiting.get(srcPkg);
        if (w == null) waiting.put(srcPkg, w = new ArrayList<>());
        w.addAll(keys);
        handler.postDelayed(() -> {
            List<String> left = waiting.remove(srcPkg);
            if (left == null) return; // already done
            for (StatusBarNotification s : active()) {
                if (!isOurs(s.getPackageName())) continue;
                if (srcPkg.equals(s.getNotification().extras.getString(Poster.EX_PKG))) {
                    cancelOriginals(left);
                    return;
                }
            }
            Dbg.w(TAG, srcPkg + ": card not showing, keeping the originals");
        }, 700);
    }

    /** Group headers we've seen (their removal takes the whole group with it). */
    private final Set<String> summaryKeys = new HashSet<>();

    private void cancelOriginals(List<String> keys) {
        List<String> out = keys;
        boolean anySummary = false;
        for (String k : keys) if (summaryKeys.contains(k)) anySummary = true;
        if (anySummary) {
            // Removing a group's header removes every notification in that group. One that arrived
            // a moment ago isn't on a card yet: keep the header until the next round, or it's lost.
            Set<String> set = new HashSet<>(keys);
            StatusBarNotification[] now = active();
            out = new ArrayList<>();
            for (String k : keys) {
                StatusBarNotification s = null;
                for (StatusBarNotification o : now) if (o.getKey().equals(k)) { s = o; break; }
                if (s == null) { summaryKeys.remove(k); continue; }
                if (isSummary(s)) {
                    boolean safe = true;
                    for (StatusBarNotification o : now) {
                        if (o == s || isSummary(o) || !o.getPackageName().equals(s.getPackageName())) continue;
                        if (String.valueOf(o.getGroupKey()).equals(s.getGroupKey()) && !set.contains(o.getKey())) {
                            safe = false;
                            break;
                        }
                    }
                    if (!safe) {
                        Dbg.d(TAG, s.getPackageName() + ": keeping group header (new message in it)");
                        continue;
                    }
                    summaryKeys.remove(k);
                }
                out.add(k);
            }
            if (out.isEmpty()) return;
        }
        if (summaryKeys.size() > 200) summaryKeys.clear();
        try {
            cancelNotifications(out.toArray(new String[0]));
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * What the phone says about a new chat message's original, to learn what a chat muted inside
     * its app looks like. Settings only: no names or message text.
     */
    private void logChatSignals(StatusBarNotification sbn, List<StatusBarNotification> summaries) {
        try {
            Notification n = sbn.getNotification();
            StringBuilder s = new StringBuilder(sbn.getPackageName()).append(": chat signals ").append(signals(n))
                    .append(" chat=").append(shortId(n.getShortcutId())).append(" extras=").append(n.extras.keySet());
            RankingMap m = getCurrentRanking();
            Ranking r = new Ranking();
            if (m != null && m.getRanking(sbn.getKey(), r)) {
                s.append(" imp=").append(r.getImportance()).append(" ambient=").append(r.isAmbient())
                        .append(" dndOk=").append(r.matchesInterruptionFilter());
                android.app.NotificationChannel ch = r.getChannel();
                if (ch != null) s.append(" chSound=").append(ch.getSound() != null).append(" chBuzz=").append(ch.shouldVibrate());
            }
            for (StatusBarNotification o : summaries)
                if (String.valueOf(o.getGroupKey()).equals(sbn.getGroupKey()))
                    s.append(" | header ").append(signals(o.getNotification()));
            Dbg.d(TAG, s.toString());
        } catch (RuntimeException e) {
            Dbg.e(TAG, "chat signals failed", e);
        }
    }

    private static String signals(Notification n) {
        return "channel=" + shortId(n.getChannelId()) + " flags=0x" + Integer.toHexString(n.flags)
                + " groupAlert=" + n.getGroupAlertBehavior();
    }

    /** A chat or channel id without the phone number inside it. */
    private static String shortId(String id) {
        return id == null ? null : id.replaceAll("\\d{5,}(\\d{3})", "..$1");
    }

    /** Would Android let this notification buzz/pop? (Its channel isn't silent, Do Not Disturb allows it.) */
    private boolean wouldAlert(StatusBarNotification sbn) {
        try {
            RankingMap m = getCurrentRanking();
            Ranking r = new Ranking();
            if (m == null || !m.getRanking(sbn.getKey(), r)) return true;
            return r.getImportance() >= android.app.NotificationManager.IMPORTANCE_DEFAULT && r.matchesInterruptionFilter();
        } catch (RuntimeException e) {
            return true;
        }
    }

    private int importanceOf(StatusBarNotification sbn) {
        try {
            RankingMap m = getCurrentRanking();
            Ranking r = new Ranking();
            if (m != null && m.getRanking(sbn.getKey(), r)) return r.getImportance();
        } catch (RuntimeException ignored) {
        }
        return android.app.NotificationManager.IMPORTANCE_DEFAULT;
    }

    /** What a card shows (its chats, titles and messages), to tell a real change from a re-send. */
    private int cardSig(String card) {
        int h = 17;
        for (Store.Conv c : Poster.convsOfCard(store, card)) {
            h = 31 * h + c.key.hashCode();
            h = 31 * h + String.valueOf(c.title).hashCode();
            for (Store.Msg m : c.msgs) h = 31 * h + String.valueOf(m.id).hashCode();
        }
        return h;
    }

    /** Set by absorb: everything in that notification was already dismissed by you. */
    private boolean absorbedOnlyCleared;

    /** Copies one notification into its conversation. Returns true if it brought something new. */
    private boolean absorb(Store.Conv c, StatusBarNotification sbn, boolean track) {
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence convTitle = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);

        if (n.contentIntent != null) c.contentIntent = n.contentIntent;
        if (n.actions != null) c.actions = n.actions;
        Icon large = n.getLargeIcon();
        if (large != null) c.largeIcon = large;
        if (n.getSmallIcon() != null) c.smallIcon = n.getSmallIcon();
        if (n.color != 0) c.color = n.color;

        boolean fresh = false;
        absorbedOnlyCleared = false;
        int total = 0, cleared = 0;
        Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0) {
            c.messaging = true;
            c.groupChat = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, convTitle != null);
            c.title = convTitle != null ? convTitle : title;
            List<Fresh.Line> sent = new ArrayList<>();
            for (Parcelable p : msgs) {
                if (!(p instanceof Bundle) || ((Bundle) p).getCharSequence("text") == null) continue;
                sent.add(new Fresh.Line(((Bundle) p).getLong("time"), senderName((Bundle) p), ((Bundle) p).getCharSequence("text")));
            }
            for (Parcelable p : msgs) {
                if (!(p instanceof Bundle)) continue;
                Bundle b = (Bundle) p;
                CharSequence text = b.getCharSequence("text");
                if (text == null) continue;
                long time = b.getLong("time");
                CharSequence sender = senderName(b);
                boolean isMe = sender == null && senderPerson(b) == null;
                String id = "m|" + c.key + "|" + time + "|" + sender + "|" + text.toString().hashCode();
                total++;
                if (store.isCleared(id)) { cleared++; continue; } // you cleared this message already
                List<Fresh.Line> card = new ArrayList<>();
                for (Store.Msg m : c.msgs) card.add(new Fresh.Line(m.time, m.sender, m.text));
                int edited = Fresh.editOf(new Fresh.Line(time, sender, text), card, sent);
                if (edited >= 0) c.msgs.remove(edited); // the new text takes its place, without a buzz
                Store.Msg m = new Store.Msg(sender, text, time, isMe, id);
                c.add(m);
                if (track && store.markSeen(id, Store.MSG_TTL)) {
                    History.add(this, c.pkg, c.title, m, true, c.groupChat);
                    if (!isMe && edited < 0) fresh = true;
                }
            }
            absorbedOnlyCleared = total > 0 && cleared == total;
        } else {
            c.messaging = false;
            c.title = title != null ? title : Poster.label(this, c.pkg);
            CharSequence text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (TextUtils.isEmpty(text)) text = ex.getCharSequence(Notification.EXTRA_TEXT);
            CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) text = TextUtils.join("\n", lines);
            if (text == null) text = "";
            long time = n.when != 0 && n.when <= sbn.getPostTime() + 60_000 ? n.when : sbn.getPostTime();
            String id = "n|" + c.pkg + "|" + (c.title + "\n" + text).hashCode();
            String event = Store.eventId(id, time);
            if (store.isCleared(event)) { absorbedOnlyCleared = true; return false; } // you cleared this one already
            if (store.isCleared(id)) {
                // The same words again after you cleared them ("Your order is here", for the next order)?
                if (!Fresh.newEvent(n.when, store.clearedAt(id), (n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0)) {
                    absorbedOnlyCleared = true;
                    return false;
                }
                store.forget(id);
                Dbg.d(TAG, c.pkg + ": same text again, a new event");
            }
            // Same content re-posted: keep its original time so it doesn't jump back to the top.
            Store.Msg prev = c.last();
            if (prev != null && prev.id.equals(id)) time = prev.time;
            c.msgs.clear();
            Store.Msg m = new Store.Msg(null, text, time, false, id);
            c.add(m);
            if (track) {
                // Both are remembered: the words for half a day, this very notification for as long as it can stay up.
                boolean words = store.markSeen(id, Store.NOTIF_TTL), one = store.markSeen(event, Store.EVENT_TTL);
                fresh = words && one;
                if (fresh) History.add(this, c.pkg, c.title, m, false, false);
            }
        }
        return fresh;
    }

    /** After a restart, rebuild what we were showing from our own notifications. */
    private void restoreOwn() {
        // Cards still up keep their notification (adopted as they are): nothing is removed and
        // re-added, so nothing flickers or wakes the screen after Latest First restarts.
        Map<String, Integer> up = new HashMap<>();
        for (StatusBarNotification sbn : active()) {
            if (!isOurs(sbn.getPackageName())) continue;
            Bundle ex = sbn.getNotification().extras;
            ArrayList<Bundle> data = dataOf(ex);
            if (data == null) continue;
            for (Bundle b : data) {
                Store.Conv c = Store.Conv.fromBundle(b);
                if (c != null && !store.convs.containsKey(c.key)) store.convs.put(c.key, c);
            }
            String card = ex.getString(Poster.EX_CARD);
            String src = ex.getString(Poster.EX_PKG);
            if (card == null || !card.startsWith("app|") || src == null || ex.containsKey(Poster.EX_ITEM)
                    || ex.getBoolean(Poster.EX_HEADER)) continue;
            String px = Proxies.forSource(this, src);
            if (sbn.getPackageName().equals(px == null ? getPackageName() : px)) up.put(card, sbn.getId());
        }
        for (Map.Entry<String, Integer> e : up.entrySet()) Poster.adoptCard(e.getKey(), e.getValue());
        // Cards wiped by an update (of Latest First or that app's helper): bring them back quietly.
        // Any other card that's gone was cleared (by you or the phone) while we weren't running.
        Set<String> missing = new HashSet<>();
        boolean selfUpdated = recentlyUpdated(getPackageName());
        for (Store.Conv c : store.loadSavedCards()) {
            if (store.convs.containsKey(c.key)) continue;
            if (!selfUpdated && !recentlyUpdated(Proxies.forSource(this, c.pkg))) continue;
            if (System.currentTimeMillis() - c.lastTime() > 72 * 60 * 60_000L) continue; // older than the phone keeps any card
            store.convs.put(c.key, c);
            missing.add(Poster.cardKey(c));
        }
        if (!missing.isEmpty()) Dbg.d(TAG, "restored " + missing.size() + " cards from storage");
        Dbg.d(TAG, "connected: " + up.size() + " cards adopted" + (selfUpdated ? " (after an update)" : ""));
        // Apps that are no longer handled (switched off, or their helper removed): drop their old
        // cards rather than showing them under Latest First's own name.
        java.util.ArrayList<Store.Conv> stale = new java.util.ArrayList<>();
        for (Store.Conv c : store.convs.values()) if (!store.isMirrored(this, c.pkg)) stale.add(c);
        for (Store.Conv c : stale) {
            store.convs.remove(c.key);
            Poster.cancelCard(this, Poster.cardKey(c));
        }
        // Also any leftover card from an older version (posted under a different id).
        android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
        for (StatusBarNotification sbn : active()) {
            if (!isOurs(sbn.getPackageName())) continue;
            String src = sbn.getNotification().extras.getString(Poster.EX_PKG);
            String card = sbn.getNotification().extras.getString(Poster.EX_CARD);
            Bundle sx = sbn.getNotification().extras;
            boolean current = card != null && card.startsWith("app|")
                    && (sbn.getId() == Poster.cardId(card) || (Poster.nativeGroups(this)
                    && (sx.containsKey(Poster.EX_ITEM) || sx.getBoolean(Poster.EX_GROUP_SUMMARY))));
            if (src != null && store.isMirrored(this, src) && current) continue;
            if (src == null) continue;
            try {
                if (sbn.getPackageName().equals(getPackageName())) nm.cancel(sbn.getTag(), sbn.getId());
                else nm.cancelAsPackage(sbn.getPackageName(), sbn.getTag(), sbn.getId());
            } catch (RuntimeException ignored) {
            }
        }
        // Missing cards go back up; after an update every card is redrawn in its place with the
        // current design. Oldest first, so the newest ends up on top. Never while the screen is off
        // (any post then wakes it): that waits for the screen to come on.
        java.util.HashMap<String, Long> newest = new java.util.HashMap<>();
        for (Store.Conv c : store.convs.values()) {
            String k = Poster.cardKey(c);
            Long t = newest.get(k);
            if (t == null || c.lastTime() > t) newest.put(k, c.lastTime());
        }
        java.util.ArrayList<String> order = new java.util.ArrayList<>(newest.keySet());
        order.sort((a, b) -> Long.compare(newest.get(a), newest.get(b)));
        pendingRedraw.clear();
        for (String card : order) {
            boolean isUp = up.containsKey(card);
            if (isUp && !selfUpdated) continue;   // unchanged since it was drawn
            pendingRedraw.put(card, !isUp);
        }
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        if (pm == null || pm.isInteractive()) redrawNow.run();
        else if (!pendingRedraw.isEmpty()) Dbg.d(TAG, "screen off: " + pendingRedraw.size() + " cards wait for the screen");
    }

    /** Cards to draw once the screen is on (card -> true if it isn't up at all). */
    private final LinkedHashMap<String, Boolean> pendingRedraw = new LinkedHashMap<>();
    private final Runnable redrawNow = () -> {
        if (pendingRedraw.isEmpty()) return;
        LinkedHashMap<String, Boolean> todo = new LinkedHashMap<>(pendingRedraw);
        pendingRedraw.clear();
        List<String> back = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : todo.entrySet()) {
            if (Poster.convsOfCard(store, e.getKey()).isEmpty()) continue;
            if (Poster.postCard(this, e.getKey(), false, e.getValue()) && e.getValue()) back.add(e.getKey());
        }
        Poster.settle(this, back);
    };

    private boolean recentlyUpdated(String pkg) {
        if (pkg == null) return false;
        try {
            long t = getPackageManager().getPackageInfo(pkg, 0).lastUpdateTime;
            return System.currentTimeMillis() - t < 15 * 60_000L;
        } catch (Exception e) {
            return false;
        }
    }

    private static String convKey(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        String sid = n.getShortcutId();
        if (!TextUtils.isEmpty(sid)) return pkg + "|s|" + sid;
        Parcelable[] msgs = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0) {
            CharSequence t = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            if (t == null) t = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            if (t != null) return pkg + "|t|" + t;
        }
        return pkg + "|n|" + sbn.getTag() + "|" + sbn.getId();
    }

    private static boolean isSummary(StatusBarNotification sbn) {
        return (sbn.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0;
    }

    /** Leaves calls, alarms, music, navigation, downloads, OTPs etc. with the phone. */
    private boolean mirrorable(StatusBarNotification sbn) {
        return whyNot(sbn) == null;
    }

    /** null if we should take this notification over, otherwise the reason we leave it alone. */
    private String whyNot(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (sbn.isOngoing()) return "ongoing";
        if (!sbn.isClearable()) return "not clearable";
        int bad = Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR;
        if ((n.flags & bad) != 0) return "flags " + Integer.toHexString(n.flags);
        if (n.fullScreenIntent != null) return "full-screen";
        String cat = n.category;
        if (cat != null) {
            switch (cat) {
                case Notification.CATEGORY_CALL:
                case Notification.CATEGORY_ALARM:
                case Notification.CATEGORY_NAVIGATION:
                case Notification.CATEGORY_TRANSPORT:
                case Notification.CATEGORY_PROGRESS:
                case Notification.CATEGORY_SERVICE:
                case Notification.CATEGORY_SYSTEM:
                case Notification.CATEGORY_STATUS:
                    return "category " + cat;
                default:
                    break;
            }
        }
        if (n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return "media";
        if (n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
                || n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return "progress";
        if (n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) return "timer";
        String lk = liveKey(sbn);
        // A chat app is never a "live status" (WhatsApp's silent channel once got learned and its
        // messages stayed with the phone next to our card = double notifications).
        if (lk != null && store != null && !isChatLike(sbn) && !store.isChatApp(sbn.getPackageName())
                && store.liveChannels().contains(lk)) return "live status";
        if (isSensitive(sbn)) return "otp";
        if (isSummary(sbn)) return null;
        Bundle ex = n.extras;
        boolean hasContent = !TextUtils.isEmpty(ex.getCharSequence(Notification.EXTRA_TITLE))
                || !TextUtils.isEmpty(ex.getCharSequence(Notification.EXTRA_TEXT))
                || ex.getParcelableArray(Notification.EXTRA_MESSAGES) != null;
        return hasContent ? null : "empty";
    }

    private String redactedText;

    /**
     * Android 15+ hides OTP codes from apps like this one and shows us a placeholder instead.
     * Leave those notifications with the phone so the code is still readable (Moneycontrol and ET
     * ones are spam instead: Spam.hiddenByAndroid).
     */
    private boolean isSensitive(StatusBarNotification sbn) {
        if (Build.VERSION.SDK_INT < 35) return false;
        if (redactedText == null) {
            redactedText = "";
            try {
                android.content.res.Resources sys = android.content.res.Resources.getSystem();
                int id = sys.getIdentifier("redacted_notification_message", "string", "android");
                if (id != 0) redactedText = sys.getString(id);
            } catch (RuntimeException ignored) {
            }
        }
        if (redactedText.isEmpty()) return false;
        Bundle ex = sbn.getNotification().extras;
        CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        return (text != null && redactedText.contentEquals(text))
                || (big != null && redactedText.contentEquals(big));
    }

    private static CharSequence senderName(Bundle b) {
        CharSequence sender = b.getCharSequence("sender");
        Person person = sender == null ? senderPerson(b) : null;
        return person == null ? sender : person.getName();
    }

    @SuppressWarnings("deprecation")
    private static Person senderPerson(Bundle b) {
        if (Build.VERSION.SDK_INT >= 33) return b.getParcelable("sender_person", Person.class);
        Parcelable p = b.getParcelable("sender_person");
        return p instanceof Person ? (Person) p : null;
    }

    /** The running listener, for checks on what the shade is really showing. */
    private static MirrorService live;

    /** Connected, and Android really answers (it can drop a listener without telling it). */
    static boolean healthy() {
        MirrorService m = live;
        if (m == null) return false;
        try {
            return m.getActiveNotifications() != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static StatusBarNotification[] snap;
    private static long snapAt;

    /** What the shade holds right now (one read shared by back-to-back checks). */
    private static StatusBarNotification[] snapshot() {
        MirrorService m = live;
        if (m == null) return null;
        long now = android.os.SystemClock.uptimeMillis();
        if (snap == null || now - snapAt > 400) {
            snap = m.active();
            snapAt = now;
        }
        return snap;
    }

    /** Null when unknown (listener not connected); otherwise whether that notification is up. */
    static Boolean isShowing(String pkg, int id) {
        StatusBarNotification[] a = snapshot();
        if (a == null) return null;
        for (StatusBarNotification s : a) if (s.getId() == id && pkg.equals(s.getPackageName())) return true;
        return false;
    }

    private static boolean merged(StatusBarNotification s) {
        String g = s.getOverrideGroupKey();
        if (g == null && s.getGroupKey() != null && s.getGroupKey().contains("Aggregate_")) g = s.getGroupKey();
        return g != null && (s.getNotification().flags & 0x400 /* FLAG_AUTOGROUP_SUMMARY */) == 0;
    }

    /**
     * Ids of our notifications in {@code pkg} that Android 16 has merged into one of its own
     * "Aggregate" groups (drawn as one-line rows). Empty if none, or if the listener isn't up.
     */
    static java.util.List<Integer> aggregated(String pkg) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        StatusBarNotification[] a = snapshot();
        if (a == null || pkg == null) return out;
        for (StatusBarNotification s : a) if (pkg.equals(s.getPackageName()) && merged(s)) out.add(s.getId());
        return out;
    }

    /** Packages that currently hold such a merged group (a new notification there would join it). */
    static java.util.Set<String> aggregatedPackages() {
        java.util.HashSet<String> out = new java.util.HashSet<>();
        StatusBarNotification[] a = snapshot();
        if (a != null) for (StatusBarNotification s : a) if (merged(s)) out.add(s.getPackageName());
        return out;
    }

    private StatusBarNotification[] active() {
        try {
            StatusBarNotification[] a = getActiveNotifications();
            return a != null ? a : new StatusBarNotification[0];
        } catch (RuntimeException e) {
            return new StatusBarNotification[0];
        }
    }

    @SuppressWarnings("deprecation")
    private static ArrayList<Bundle> dataOf(Bundle ex) {
        try {
            return ex.getParcelableArrayList(Poster.EX_DATA);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- "you opened the app"

    private void schedulePoll() {
        handler.removeCallbacks(poll);
        PowerManager pm = getSystemService(PowerManager.class);
        if (connected && pm != null && pm.isInteractive()) handler.postDelayed(poll, POLL_MS);
    }

    /** When you open an app yourself, clear the copies of its notifications that you have now seen. */
    private void checkOpenedApps() {
        if (!connected || store == null || store.convs.isEmpty()) return;
        if (!store.clearOnOpen() || !hasUsageAccess(this)) return;
        long now = System.currentTimeMillis();
        long from = Math.max(lastUsageCheck - 2000, now - 10 * 60 * 1000);
        lastUsageCheck = now;
        UsageStatsManager usm = getSystemService(UsageStatsManager.class);
        if (usm == null) return;
        UsageEvents events = usm.queryEvents(from, now);
        UsageEvents.Event e = new UsageEvents.Event();
        Map<String, Long> opened = new HashMap<>();
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) {
                // Opened from one of our cards: only that chat / email is cleared (done by the tap).
                // Until you leave that app, its other notifications stay.
                String tp = Poster.tappedPkg;
                if (tp != null && e.getTimeStamp() >= Poster.tappedAt - 2000) {
                    String p = e.getPackageName();
                    if (p.equals(tp)) continue;
                    if (!isOurs(p) && !"com.android.systemui".equals(p)) Poster.tappedPkg = null;
                }
                Long prev = opened.get(e.getPackageName());
                if (prev == null || e.getTimeStamp() > prev) opened.put(e.getPackageName(), e.getTimeStamp());
            }
        }
        List<Store.Conv> gone = new ArrayList<>();
        for (Map.Entry<String, Long> o : opened.entrySet()) {
            for (Store.Conv c : store.convsFor(o.getKey())) {
                if (c.lastTime() <= o.getValue() + 5000) gone.add(c);
            }
        }
        if (!gone.isEmpty()) Poster.removeConvs(this, gone);
    }

    /** Latest First itself or one of its helper apps. */
    private boolean isOurs(String pkg) {
        return pkg.equals(getPackageName()) || Proxies.isProxy(pkg);
    }

    static boolean hasUsageAccess(Context ctx) {
        AppOpsManager ops = ctx.getSystemService(AppOpsManager.class);
        if (ops == null) return false;
        int mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }
}
