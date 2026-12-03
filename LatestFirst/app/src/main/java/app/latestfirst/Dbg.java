package app.latestfirst;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Log lines go to logcat AND to a small file on the phone (files/lf.log, two files of 256 KB
 * each). This phone drops app debug lines from logcat, so the file is what tells us later what
 * really happened. Writing happens on a background thread.
 */
final class Dbg {
    private static final long MAX = 256 * 1024;
    private static volatile File file;
    private static Handler io;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    private Dbg() {
    }

    static synchronized void init(Context c) {
        if (file != null) return;
        HandlerThread t = new HandlerThread("lf-log");
        t.start();
        io = new Handler(t.getLooper());
        file = new File(c.getApplicationContext().getFilesDir(), "lf.log");
    }

    /**
     * A notification title (a contact, chat or sender name) as it may appear in a log line. Debug
     * builds, which is what this app is built as for daily use, log it as it is. A release build
     * logs only that a name was there, so names never land in logcat or files/lf.log.
     */
    static String name(CharSequence title) {
        return name(title, BuildConfig.DEBUG);
    }

    static String name(CharSequence title, boolean debug) {
        if (debug || title == null) return String.valueOf(title);
        return "(name hidden)";
    }

    static int d(String tag, String msg) {
        android.util.Log.d(tag, msg);
        write("D", msg);
        return 0;
    }

    static int w(String tag, String msg) {
        android.util.Log.w(tag, msg);
        write("W", msg);
        return 0;
    }

    static int w(String tag, String msg, Throwable e) {
        android.util.Log.w(tag, msg, e);
        write("W", msg + " " + e);
        return 0;
    }

    static int e(String tag, String msg, Throwable e) {
        android.util.Log.e(tag, msg, e);
        write("E", msg + " " + android.util.Log.getStackTraceString(e));
        return 0;
    }

    private static void write(String level, String msg) {
        final File f = file;
        if (f == null) return;
        final String line;
        synchronized (FMT) {
            line = FMT.format(new Date()) + " " + level + " " + msg + "\n";
        }
        io.post(() -> {
            try {
                if (f.length() > MAX) {
                    File old = new File(f.getParentFile(), "lf.log.1");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    f.renameTo(old);
                }
                try (FileWriter w = new FileWriter(f, true)) {
                    w.write(line);
                }
            } catch (Exception ignored) {
            }
        });
    }
}
