package app.latestfirst;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;

/**
 * Looks every half hour whether Latest First still receives notifications. Android can drop it without
 * a word (memory, a system update). It first asks to be reconnected; only if that fails it tells you,
 * once until it works again.
 */
public class Watch extends JobService {
    private static final int JOB_ID = 2601, DOWN_ID = 2602;
    private static final long EVERY_MS = 30 * 60_000L, WAIT_MS = 20_000;
    private static final String WARNED = "warned_down";
    private final Handler handler = new Handler(Looper.getMainLooper());

    static void schedule(Context ctx) {
        JobScheduler js = ctx.getSystemService(JobScheduler.class);
        if (js == null || js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, Watch.class))
                .setPeriodic(EVERY_MS).setPersisted(true).build());
    }

    /** Notifications come in (again): the warning has done its job. */
    static void working(Context ctx) {
        ctx.getSystemService(NotificationManager.class).cancel(DOWN_ID);
        ctx.getSharedPreferences("lf_style", MODE_PRIVATE).edit().remove(WARNED).apply();
    }

    @Override
    public boolean onStartJob(JobParameters job) {
        if (!Store.get(this).enabled() || MirrorService.healthy()) return false;
        Dbg.w("LatestFirst", "watch: not receiving notifications, asking to be reconnected");
        try {
            NotificationListenerService.requestRebind(new ComponentName(this, MirrorService.class));
        } catch (RuntimeException ignored) {
        }
        handler.postDelayed(() -> {
            if (!MirrorService.healthy()) warn();
            jobFinished(job, false);
        }, WAIT_MS);
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters job) {
        handler.removeCallbacksAndMessages(null);
        return false; // the next round comes by itself
    }

    private void warn() {
        android.content.SharedPreferences p = getSharedPreferences("lf_style", MODE_PRIVATE);
        if (p.getBoolean(WARNED, false)) return;
        p.edit().putBoolean(WARNED, true).apply();
        Dbg.w("LatestFirst", "watch: still down, telling you");
        Poster.ensureChannel(this);
        PendingIntent tap = PendingIntent.getActivity(this, DOWN_ID,
                new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String text = "Notifications show the phone's normal way until it is back. Tap here, then switch Latest First off and on.";
        getSystemService(NotificationManager.class).notify(DOWN_ID, new Notification.Builder(this, Poster.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Latest First has stopped")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build());
    }
}
