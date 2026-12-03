package app.latestfirst;

import android.content.Context;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

import java.util.HashMap;

/**
 * A proper buzz for a new message. The phone plays its own short, soft notification vibration
 * (OxygenOS swaps every notification's pattern for a ~0.47 s preset); on this phone's motor that
 * barely registers. When one of our cards really alerts, Latest First plays a longer, stronger
 * pattern itself, right after the phone's (it takes over from it, so it's one buzz).
 *
 * Same rules as the phone's: never in silent mode or during a call, never for anything Do Not
 * Disturb holds back or the app made silent (those cards don't alert in the first place).
 */
final class Buzz {
    private Buzz() {
    }

    /** Two long pulses: the motor has no strength control, so length is what makes it strong. */
    private static final long[] STRONG = {0, 500, 160, 500};
    private static final long MIN_GAP_MS = 1500;
    private static long last;
    /** Our alerting posts waiting for the phone to show them ("pkg|id" -> when posted). */
    private static final HashMap<String, Long> expected = new HashMap<>();

    static String mode(Context ctx) {
        return ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).getString("buzz", "strong");
    }

    static void setMode(Context ctx, String mode) {
        ctx.getSharedPreferences("lf_style", Context.MODE_PRIVATE).edit().putString("buzz", mode).apply();
    }

    /** A card was just posted to alert. The buzz comes once the phone has it up (and has started its own). */
    static void expect(String pkg, int id) {
        if (expected.size() > 50) expected.clear();
        expected.put(pkg + "|" + id, SystemClock.uptimeMillis());
    }

    /** One of our notifications appeared. */
    static void posted(Context ctx, String pkg, int id) {
        Long at = expected.remove(pkg + "|" + id);
        if (at == null || SystemClock.uptimeMillis() - at > 3000) return;
        // OxygenOS starts its own (soft) notification buzz ~0.5 s after a post. Start ours a bit
        // later so it takes over from the phone's: one continuous, strong buzz. (Started earlier,
        // the phone's soft one cut ours off.)
        final Context app = ctx.getApplicationContext();
        main.postDelayed(() -> strong(app, false), AFTER_PHONE_MS);
    }

    private static final long AFTER_PHONE_MS = 700;
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    static void strong(Context ctx, boolean test) {
        if (!test && !"strong".equals(mode(ctx))) return;
        long now = SystemClock.uptimeMillis();
        if (!test && now - last < MIN_GAP_MS) return;
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am != null && !test) {
            if (am.getRingerMode() == AudioManager.RINGER_MODE_SILENT) return;
            int m = am.getMode();
            if (m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION
                    || m == AudioManager.MODE_RINGTONE) return;
        }
        Vibrator v;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = ctx.getSystemService(VibratorManager.class);
            v = vm == null ? null : vm.getDefaultVibrator();
        } else {
            v = ctx.getSystemService(Vibrator.class);
        }
        if (v == null || !v.hasVibrator()) return;
        last = now;
        VibrationEffect e = VibrationEffect.createWaveform(STRONG, -1);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                // Same kind as the phone's own notification buzz, so it can take over from it (a
                // lower kind, e.g. "communication request", is ignored while the phone's plays).
                v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION));
            } else {
                v.vibrate(e);
            }
            Dbg.d("LatestFirst", test ? "buzz (test)" : "buzz");
        } catch (RuntimeException ex) {
            Dbg.w("LatestFirst", "buzz failed: " + ex);
        }
    }
}
