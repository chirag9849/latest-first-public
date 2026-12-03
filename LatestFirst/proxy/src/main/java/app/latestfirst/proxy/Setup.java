package app.latestfirst.proxy;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.provider.Settings;

/**
 * Runs once: creates the notification channel, asks for notification permission if needed,
 * and lets Latest First post on this helper's behalf. Then closes.
 */
public class Setup extends Activity {
    private static final String CHANNEL = "alerts";
    private static final String QUIET = "quiet";
    private static final String SHOWN = "shown";
    private static final String MAIN_APP = "app.latestfirst";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Notifications", NotificationManager.IMPORTANCE_HIGH);
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 450, 150, 450});
            ch.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            nm.createNotificationChannel(ch);
        }
        // Same cards after their pop-up is over: normal priority, so they sort purely by time
        // alongside every other app's notifications. Never makes a sound.
        if (nm.getNotificationChannel(QUIET) == null) {
            NotificationChannel q = new NotificationChannel(QUIET, "Shown", NotificationManager.IMPORTANCE_DEFAULT);
            q.setSound(null, null);
            q.enableVibration(false);
            nm.createNotificationChannel(q);
        }
        // Opened-stack boxes and redraws: top priority like "alerts" (so they keep their place by
        // time) but silent. Android ranks anything that can buzz/beep above everything else for
        // ~10 s after posting, which made freshly opened boxes jump to the top.
        if (nm.getNotificationChannel(SHOWN) == null) {
            NotificationChannel sh = new NotificationChannel(SHOWN, "Shown (top)", NotificationManager.IMPORTANCE_HIGH);
            sh.setSound(null, null);
            sh.enableVibration(false);
            nm.createNotificationChannel(sh);
        }
        nm.setNotificationDelegate(MAIN_APP);
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            finish();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        finish();
    }
}
