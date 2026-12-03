package app.latestfirst;

import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;

import java.util.HashMap;

/**
 * Helper apps ("proxies"): one tiny app per real app, carrying that app's name and logo.
 * Each one lets Latest First post on its behalf, so OxygenOS shows the real app's logo and name
 * on the card instead of Latest First's. If there's no helper for an app, we post as ourselves.
 */
final class Proxies {
    static final String PREFIX = "app.latestfirst.p.";
    /** Channel the helper apps create for us (see the proxy module). */
    static final String CHANNEL = "alerts";
    static final String QUIET = "quiet";
    /** v4+ helpers: top priority but silent (see Poster.shownChannel). */
    static final String SHOWN = "shown";
    private static final HashMap<String, Boolean> shownCache = new HashMap<>();

    static boolean hasShown(Context ctx, String helper) {
        Boolean b = shownCache.get(helper);
        if (b != null) return b;
        boolean ok;
        try {
            ok = ctx.getPackageManager().getPackageInfo(helper, 0).getLongVersionCode() >= 4;
        } catch (PackageManager.NameNotFoundException e) {
            ok = false;
        }
        shownCache.put(helper, ok);
        return ok;
    }

    private static final HashMap<String, String> cache = new HashMap<>();
    private static long cacheTime;

    private Proxies() {
    }

    static boolean isProxy(String pkg) {
        return pkg != null && pkg.startsWith(PREFIX);
    }

    static String nameFor(String sourcePkg) {
        return PREFIX + sourcePkg.replaceAll("[^A-Za-z0-9]", "_");
    }

    /** The helper package to post as, or null if there isn't a working one. */
    static String forSource(Context ctx, String sourcePkg) {
        long now = SystemClock.elapsedRealtime();
        if (now - cacheTime > 600_000) {
            cache.clear();
            families.clear();
            cacheTime = now;
        }
        if (cache.containsKey(sourcePkg)) return cache.get(sourcePkg);
        String proxy = nameFor(sourcePkg);
        String result = null;
        try {
            // Version 3+ helpers have both channels and allow full-width cards; older ones are skipped.
            if (ctx.getPackageManager().getPackageInfo(proxy, 0).getLongVersionCode() < 3) throw new PackageManager.NameNotFoundException();
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm.canNotifyAsPackage(proxy)) result = proxy;
        } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
        }
        cache.put(sourcePkg, result);
        return result;
    }

    private static final HashMap<String, java.util.List<String>> families = new HashMap<>();

    /**
     * Every working helper that carries this app's own name and logo: its main helper first,
     * then the extra ones ("..._x2", "..._x3"...). Each holds at most one notification, so
     * Android never merges them, and an opened stack can show one box per message.
     */
    static java.util.List<String> family(Context ctx, String sourcePkg) {
        String main = forSource(ctx, sourcePkg); // also refreshes the cache every 10 min
        if (main == null) return java.util.Collections.emptyList();
        java.util.List<String> f = families.get(sourcePkg);
        if (f != null) return f;
        f = new java.util.ArrayList<>();
        f.add(main);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        for (int i = 2; i <= 12; i++) {
            String p = nameFor(sourcePkg) + "_x" + i;
            try {
                if (ctx.getPackageManager().getPackageInfo(p, 0).getLongVersionCode() >= 4 && nm.canNotifyAsPackage(p)) f.add(p);
            } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
            }
        }
        families.put(sourcePkg, f);
        return f;
    }

    static void invalidate() {
        families.clear();
        cache.clear();
        shownCache.clear();
    }
}
