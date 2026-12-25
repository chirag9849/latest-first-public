package app.latestfirst;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Opened by the "Update ready" notification: hands the downloaded build to Android's installer. Android then
 * shows its own "Update this app?" screen (one tap), unless it lets an app update itself silently. The app is
 * restarted on the new version with its settings kept, as with an adb install -r.
 */
public class UpdateActivity extends Activity {
    private static final String STATUS = "app.latestfirst.INSTALL_STATUS";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (STATUS.equals(getIntent().getAction())) {
            onStatus(getIntent());
            return;
        }
        File f = Updater.pending(this);
        if (f == null) {
            Toast.makeText(this, "No update waiting.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            // One-time Android switch: "Install unknown apps" for Latest First.
            Toast.makeText(this, "Allow Latest First to install updates, then tap the update notification again.", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException ignored) {
            }
            finish();
            return;
        }
        new Thread(() -> {
            String err = install(f);
            if (err != null) runOnUiThread(() -> {
                Toast.makeText(this, "Update failed: " + err, Toast.LENGTH_LONG).show();
                finish();
            });
        }, "lf-install").start();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (STATUS.equals(i.getAction())) onStatus(i);
    }

    private String install(File f) {
        try {
            PackageInstaller pi = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(getPackageName());
            p.setSize(f.length());
            p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            int id = pi.createSession(p);
            try (PackageInstaller.Session s = pi.openSession(id)) {
                try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("lf.apk", 0, f.length())) {
                    byte[] buf = new byte[64 * 1024];
                    for (int r; (r = in.read(buf)) > 0; ) out.write(buf, 0, r);
                    s.fsync(out);
                }
                Intent cb = new Intent(this, UpdateActivity.class).setAction(STATUS)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                PendingIntent back = PendingIntent.getActivity(this, id, cb,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                s.commit(back.getIntentSender());
            }
            Dbg.d("LatestFirst", "update: install session " + id + " committed for " + f.getName());
            return null;
        } catch (Exception e) {
            Dbg.d("LatestFirst", "update: install failed " + e);
            return e.getClass().getSimpleName();
        }
    }

    private void onStatus(Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                try {
                    startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    Toast.makeText(this, "Could not open the installer.", Toast.LENGTH_LONG).show();
                }
            }
        } else if (st != PackageInstaller.STATUS_SUCCESS) {
            String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Dbg.d("LatestFirst", "update: install status " + st + " " + msg);
            Toast.makeText(this, st == PackageInstaller.STATUS_FAILURE_BLOCKED
                    ? "The phone blocked this update. Allow apps from unverified developers in its settings, then try again."
                    : "Update not installed" + (msg == null ? "." : ": " + msg), Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
