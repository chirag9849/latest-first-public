package app.latestfirst;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * Optional helper that does exactly one thing: when you tap a stack, it opens (expands) that
 * notification in the shade, the same as swiping down on it would. Android has no other way for
 * an app to do this. It only looks at the notification shade (System UI), and only when asked.
 */
public class ShadeHelper extends AccessibilityService {
    private static ShadeHelper instance;

    @Override
    protected void onServiceConnected() {
        instance = this;
        Dbg.d("LatestFirst", "shade helper connected");
        lastUsed = android.os.SystemClock.uptimeMillis();
        main.post(ShadeHelper::flushPending);
        // It goes off again by itself shortly after the tap that needed it.
        scheduleOff();
        try {
            getSystemService(android.app.NotificationManager.class).cancel(0x5ade); // the "turn me on" reminder
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        Dbg.d("LatestFirst", "a11y event " + AccessibilityEvent.eventTypeToString(event.getEventType()));
        // The shade's windows changed: once it has closed, fold any opened stack (like iPhone,
        // which starts the list fresh each time), so its boxes don't linger.
        foldHandler.removeCallbacksAndMessages(null);
        // The shade may still be sliding up at the first check: look again a little later.
        for (long d : new long[]{150, 700, 1600}) foldHandler.postDelayed(this::foldCheck, d);
    }

    private final android.os.Handler foldHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    private void foldCheck() {
        boolean open = shadeOpen();
        Dbg.d("LatestFirst", "fold check: shade " + (open ? "open" : "closed"));
        if (open) return;
        long wait = Poster.foldWait();
        if (wait > 0 && Poster.anyOpen()) {
            // Closed right after opening a stack: fold it as soon as that's allowed, then switch off.
            foldHandler.postDelayed(this::foldCheck, wait + 100);
            return;
        }
        Poster.foldAll(this);
        // Shade closed: switch the helper off again right away. Payment apps (GPay) refuse to
        // start while a sideloaded accessibility service is on; it comes back by itself at the next tap.
        if (canSwitch(this) && android.os.SystemClock.uptimeMillis() - lastUsed > 800) switchOff("shade closed");
    }

    /** How long the helper stays on after the last tap that needed it. */
    private static final long OFF_AFTER_MS = 2000;
    private static final Runnable OFF = ShadeHelper::offCheck;

    static void scheduleOff() {
        main.removeCallbacks(OFF);
        main.postDelayed(OFF, OFF_AFTER_MS);
    }

    /** ~2 s after the last tap: off, even if the shade is still open (a new tap turns it on again in ~20 ms). */
    private static void offCheck() {
        ShadeHelper s = instance;
        if (s == null || !canSwitch(s)) return;
        long idle = android.os.SystemClock.uptimeMillis() - lastUsed;
        if (idle < OFF_AFTER_MS - 100) {
            main.postDelayed(OFF, OFF_AFTER_MS - idle);
            return;
        }
        boolean open = shadeOpen();
        // A stack opened into boxes: stay on while the shade is open (max 1 min) so it can fold
        // the boxes the moment the shade closes.
        if (open && Poster.anyOpen() && idle < 60_000) {
            main.postDelayed(OFF, 1000);
            return;
        }
        if (!open) Poster.foldAll(s);
        s.switchOff("idle");
    }

    private void switchOff(String why) {
        main.removeCallbacks(OFF);
        Dbg.d("LatestFirst", "helper off (" + why + ")");
        setEnabled(this, false);
        try {
            disableSelf();
        } catch (RuntimeException ignored) {
        }
    }

    /** Unlock / screen off: make sure the helper is never left on (unless a tap is using it right now). */
    static void forceOff(Context ctx, String why) {
        if (!canSwitch(ctx)) return;
        if (android.os.SystemClock.uptimeMillis() - lastUsed < 1000) return;
        ShadeHelper s = instance;
        if (s != null) s.switchOff(why);
        else if (isOn(ctx)) {
            Dbg.d("LatestFirst", "helper off (" + why + ", not connected)");
            setEnabled(ctx, false);
        }
    }

    // ---------------------------------------------------------------- on only when needed

    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final java.util.ArrayList<Runnable> pending = new java.util.ArrayList<>();
    private static long lastUsed;

    /** True when Latest First may switch this helper on and off itself (permission granted via adb). */
    static boolean canSwitch(Context ctx) {
        return ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** The helper is running, or can be switched on when a tap needs it. */
    static boolean available(Context ctx) {
        return instance != null || canSwitch(ctx);
    }

    /** Runs {@code r} with the helper running: switches it on first if needed (max 1.5 s wait). */
    static void whenOn(Context ctx, Runnable r) {
        lastUsed = android.os.SystemClock.uptimeMillis();
        if (instance != null || !canSwitch(ctx)) {
            r.run();
            if (canSwitch(ctx)) scheduleOff();
            return;
        }
        pending.add(r);
        if (pending.size() == 1) {
            Dbg.d("LatestFirst", "tap: helper on");
            setEnabled(ctx.getApplicationContext(), true);
            main.postDelayed(ShadeHelper::flushPending, 1500);
        }
    }

    private static void flushPending() {
        java.util.ArrayList<Runnable> run = new java.util.ArrayList<>(pending);
        pending.clear();
        lastUsed = android.os.SystemClock.uptimeMillis();
        for (Runnable r : run) r.run();
        scheduleOff();
    }

    /** Adds or removes this helper in the system's list of enabled accessibility services. */
    static void setEnabled(Context ctx, boolean on) {
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            String me = new android.content.ComponentName(ctx, ShadeHelper.class).flattenToString();
            String cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder out = new StringBuilder();
            if (cur != null) for (String part : cur.split(":")) {
                if (part.isEmpty() || part.startsWith(ctx.getPackageName() + "/")) continue;
                if (out.length() > 0) out.append(':');
                out.append(part);
            }
            if (on) {
                if (out.length() > 0) out.append(':');
                out.append(me);
            }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, out.toString());
            if (on) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (RuntimeException e) {
            Dbg.w("LatestFirst", "couldn't switch helper", e);
        }
    }

    @Override
    public void onInterrupt() {
    }

    static boolean isOn(Context ctx) {
        if (instance != null) return true;
        String on = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && on.contains(ctx.getPackageName() + "/");
    }

    static boolean running() {
        return instance != null;
    }

    private static void find(AccessibilityNodeInfo n, String marker, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 40 || !out.isEmpty()) return;
        CharSequence d = n.getContentDescription();
        if (d != null && marker.contentEquals(d)) {
            out.add(n);
            return;
        }
        for (int i = 0; i < n.getChildCount(); i++) find(n.getChild(i), marker, out, depth + 1);
    }

    /** Closes the notification shade (after a tap opened an app). */
    static void closeShade() {
        ShadeHelper s = instance;
        if (s == null) return;
        try {
            s.performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
        } catch (RuntimeException ignored) {
        }
    }

    /** Pulls the notification shade down (a pop-up banner was tapped: show its whole stack). */
    static boolean openShade() {
        ShadeHelper s = instance;
        if (s == null) return false;
        try {
            return s.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * True when the notification shade (or lock screen) is pulled down; false when only a pop-up
     * banner is showing over another screen. Unknown (helper off) counts as pulled down.
     */
    static boolean shadeOpen() {
        ShadeHelper s = instance;
        if (s == null) return true;
        try {
            int screenH = s.getResources().getDisplayMetrics().heightPixels;
            android.graphics.Rect r = new android.graphics.Rect();
            for (AccessibilityWindowInfo w : s.getWindows()) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null || root.getPackageName() == null
                        || !"com.android.systemui".contentEquals(root.getPackageName())) continue;
                w.getBoundsInScreen(r);
                if (r.height() > screenH * 0.6f) return true;
            }
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Finds the notification carrying {@code marker} and expands or collapses it. */
    static boolean setExpanded(String marker, boolean expand) {
        ShadeHelper s = instance;
        Dbg.d("LatestFirst", "setExpanded " + expand + " running=" + (s != null) + " marker=" + marker);
        if (s == null) return false;
        int action = expand ? AccessibilityNodeInfo.ACTION_EXPAND : AccessibilityNodeInfo.ACTION_COLLAPSE;
        try {
            List<AccessibilityWindowInfo> windows = s.getWindows();
            for (AccessibilityWindowInfo w : windows) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null || root.getPackageName() == null
                        || !"com.android.systemui".contentEquals(root.getPackageName())) continue;
                List<AccessibilityNodeInfo> hits = root.findAccessibilityNodeInfosByText(marker);
                if (hits.isEmpty()) {
                    // Some phones don't index content descriptions; walk the shade ourselves.
                    hits = new java.util.ArrayList<>();
                    find(root, marker, hits, 0);
                }
                Dbg.d("LatestFirst", "systemui window " + w.getType() + " hits=" + hits.size());
                for (AccessibilityNodeInfo n : hits) {
                    AccessibilityNodeInfo p = n;
                    // The card's row is the first or second parent; never look higher.
                    for (int depth = 0; p != null && depth < 3; depth++) {
                        // The first ancestor that can expand OR collapse is this card's row. Act on
                        // it only; never climb past it (that would touch a different notification).
                        boolean canExpand = false, canCollapse = false;
                        for (AccessibilityNodeInfo.AccessibilityAction a : p.getActionList()) {
                            if (a.getId() == AccessibilityNodeInfo.ACTION_EXPAND) canExpand = true;
                            if (a.getId() == AccessibilityNodeInfo.ACTION_COLLAPSE) canCollapse = true;
                        }
                        if (canExpand || canCollapse) {
                            if ((expand && !canExpand) || (!expand && !canCollapse)) {
                                Dbg.d("LatestFirst", "already " + (expand ? "open" : "closed"));
                                return true;
                            }
                            boolean ok = p.performAction(action);
                            Dbg.d("LatestFirst", "performed at depth " + depth + " ok=" + ok);
                            return ok;
                        }
                        Dbg.d("LatestFirst", "depth " + depth + " " + p.getClassName() + " actions=" + p.getActionList());
                        p = p.getParent();
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }
}
