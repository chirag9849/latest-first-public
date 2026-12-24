package app.latestfirst;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** One screen: setup checklist, two switches, and a per-app on/off list. */
public class MainActivity extends Activity {
    private LinearLayout root;
    private Store store;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = Store.get(this);
        Poster.ensureChannel(this);
        ScrollView sv = new ScrollView(this);
        sv.setFitsSystemWindows(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, p, p, dp(40));
        sv.addView(root);
        setContentView(sv);
        String export = getIntent().getStringExtra("lf_export_icons");
        if (export != null && BuildConfig.DEBUG) Experiments.exportIcons(this, export);
        if (getIntent().getBooleanExtra("lf_demo", false) && BuildConfig.DEBUG) Experiments.demoChats(this);
        if (getIntent().hasExtra("lf_style_demo") && BuildConfig.DEBUG) {
            // Three designs side by side: WhatsApp = 1, ET = 2, Moneycontrol = 3.
            Poster.styleOverride.put("app|com.whatsapp", 1);
            Poster.styleOverride.put("app|com.et.reader.activities", 2);
            Poster.styleOverride.put("app|com.divum.MoneyControl", 3);
            for (String k : Poster.styleOverride.keySet()) Poster.postCard(this, k, false);
        }
        if (getIntent().getBooleanExtra("lf_native_group", false) && BuildConfig.DEBUG) Experiments.nativeGroup(this);
        if (getIntent().getBooleanExtra("lf_native_group_clear", false) && BuildConfig.DEBUG) Experiments.nativeGroupClear(this);
        if (getIntent().hasExtra("lf_keep_order") && BuildConfig.DEBUG) {
            getSharedPreferences("lf_style", MODE_PRIVATE).edit().putBoolean("keep_order", getIntent().getBooleanExtra("lf_keep_order", false)).apply();
        }
        if (getIntent().hasExtra("lf_style") && BuildConfig.DEBUG) {
            getSharedPreferences("lf_style", MODE_PRIVATE).edit().putInt("style", getIntent().getIntExtra("lf_style", 1)).apply();
            java.util.ArrayList<String> ks = new java.util.ArrayList<>(Poster.styleOverride.keySet());
            Poster.styleOverride.clear();
            for (String k : ks) Poster.postCard(this, k, false);
        }
        if (getIntent().getBooleanExtra("lf_demo_clear", false) && BuildConfig.DEBUG) {
            // Remove only the "(demo)" test chats; real notifications stay.
            Experiments.cancelDemo();
            java.util.ArrayList<Store.Conv> demo = new java.util.ArrayList<>();
            for (Store.Conv c : store.convs.values()) if (c.key.contains("|demo|")) demo.add(c);
            Poster.removeConvs(this, demo);
        }
        if (getIntent().getBooleanExtra("lf_taptest", false) && BuildConfig.DEBUG) Experiments.tapTests(this);
        if (getIntent().getBooleanExtra("lf_debug", false)) for (String dp : new String[]{"com.google.android.apps.messaging", "com.divum.MoneyControl", "com.whatsapp"})
            Dbg.d("LatestFirst", "debug " + dp + " mirrored=" + store.isMirrored(this, dp) + " proxy=" + Proxies.forSource(this, dp));
    }

    @Override
    protected void onResume() {
        super.onResume();
        build();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        build();
    }

    private void build() {
        root.removeAllViews();
        NotificationManager nm = getSystemService(NotificationManager.class);
        ComponentName svc = new ComponentName(this, MirrorService.class);

        text("Newest notifications on top. A message only buzzes the first time, never again when an app re-posts it.", 15, false);

        space(16);
        text("Setup", 19, true);

        boolean listener = nm.isNotificationListenerAccessGranted(svc);
        step("1. Notification access", listener,
                "Lets Latest First read your notifications and re-post them in the right order.",
                "Open settings", () -> open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        if (!listener) {
            text("Switch greyed out or says \"Restricted setting\"? Open App info, tap the ⋮ menu (top right), "
                    + "choose \"Allow restricted settings\", then try step 1 again.", 14, false);
            button("Open App info", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()))));
        }

        boolean post = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        step("2. Allow notifications", post,
                "Needed so it can show the re-sorted notifications.",
                "Allow", () -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1));

        PowerManager pm = getSystemService(PowerManager.class);
        boolean battery = pm.isIgnoringBatteryOptimizations(getPackageName());
        step("3. Don't let the battery saver close it", battery,
                "OxygenOS closes background apps. If this gets closed, notifications go back to normal until you open it again.",
                "Allow", () -> open(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()))));

        boolean usage = MirrorService.hasUsageAccess(this);
        step("4. Usage access (recommended)", usage,
                "Clears an app's notifications here once you open that app, like normal notifications do.",
                "Open settings", () -> open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));

        boolean helper = ShadeHelper.isOn(this) || ShadeHelper.canSwitch(this);
        step("5. Tap to open stacks (recommended)", helper,
                "Lets one tap spread a stack into separate cards, like iPhone. Turn on \"Latest First: tap to open stacks\". It only looks at the notification shade.",
                "Open settings", () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        space(20);
        text("Try it", 19, true);
        text("Adds sample WhatsApp chats (one is a group) and ET news, all marked \"(demo)\". "
                + "15 seconds later a new message pops up as a banner: go to your home screen to try tapping it.", 14, false);
        button("Send sample notifications", () -> {
            Experiments.demoChats(this);
            android.widget.Toast.makeText(this, "Samples added. Banner in 15 seconds.", android.widget.Toast.LENGTH_SHORT).show();
        });
        button("Remove samples", () -> {
            Experiments.cancelDemo();
            ArrayList<Store.Conv> demo = new ArrayList<>();
            for (Store.Conv c : store.convs.values()) if (c.key.contains("|demo|")) demo.add(c);
            Poster.removeConvs(this, demo);
        });

        space(20);
        text("Options", 19, true);
        toggle("Re-sort my notifications", "Turn off to go back to the phone's normal behaviour.",
                store.enabled(), store::setEnabled);
        toggle("Clear when I open the app", "Needs step 4.", store.clearOnOpen(), store::setClearOnOpen);
        toggle("Tap opens a preview first", "Off: tapping a card opens the chat or article directly (recommended).", store.tapToPeek(), store::setTapToPeek);
        button("Sound & vibration for these notifications", () -> open(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, Poster.CHANNEL_ID)));

        space(20);
        text("Spam", 19, true);
        toggle("Hide spam", "Promos, subscription pushes and scam messages are not shown. They are kept for 7 days under "
                + "\"See hidden spam\". Codes, payments, deliveries, bookings, interviews and group chats are never hidden. A message from an unsaved number can be hidden by mistake, so look there now and then.",
                Spam.on(this), on -> Spam.setOn(this, on));
        button("See hidden spam (" + Spam.log(this).size() + ")", () -> startActivity(new Intent(this, SpamActivity.class)));

        if (Updater.available()) updates();

        space(20);
        text("Apps", 19, true);
        text("Apps appear here after they send a notification. Calls, alarms, music, maps, downloads and OTP codes "
                + "always stay with the phone. Keep banking apps off if you prefer.", 14, false);
        List<String> apps = new ArrayList<>(store.apps());
        apps.remove(getPackageName());
        apps.removeIf(Proxies::isProxy);
        apps.sort((a, b) -> Poster.label(this, a).toString().compareToIgnoreCase(Poster.label(this, b).toString()));
        if (apps.isEmpty()) text("Nothing yet. Finish setup and wait for a notification.", 14, false);
        for (String pkg : apps) {
            toggle(Poster.label(this, pkg).toString(), null, store.isMirrored(this, pkg), on -> store.setMirrored(pkg, on));
        }

        if (listener) {
            try {
                NotificationListenerService.requestRebind(svc);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Updates from the phone itself: key, one-time install switch, status, check now. */
    private void updates() {
        space(20);
        text("Updates", 19, true);
        text("Installed: lf" + BuildConfig.VERSION_CODE + ". New versions come from your private GitHub releases, "
                + "checked once a day; you get a notification when one is ready.", 14, false);
        boolean key = Updater.hasKey(this);
        step("Update key", key,
                "A read-only GitHub key for the latest-first repo. It stays on this phone only.",
                "Paste key", this::askKey);
        if (key) {
            boolean canInstall = getPackageManager().canRequestPackageInstalls();
            step("Allow installing updates", canInstall,
                    "One-time Android switch so Latest First can install its own updates (you still confirm each one).",
                    "Open settings", () -> open(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName()))));
            text(Updater.status(this), 14, false);
            if (Updater.pending(this) != null) button("Install the update now", () -> startActivity(new Intent(this, UpdateActivity.class)));
            button("Check for updates now", () -> {
                android.widget.Toast.makeText(this, "Checking...", android.widget.Toast.LENGTH_SHORT).show();
                Updater.check(this, true, msg -> runOnUiThread(() -> {
                    android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
                    if (!isFinishing()) build();
                }));
            });
            button("Change key", this::askKey);
        }
    }

    private void askKey() {
        android.widget.EditText e = new android.widget.EditText(this);
        e.setHint("github_pat_...");
        e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Update key")
                .setMessage("Paste the GitHub key (fine-grained, only the latest-first repo, Contents: read-only).")
                .setView(e)
                .setPositiveButton("Save", (d, w) -> {
                    Updater.setKey(this, e.getText().toString());
                    build();
                    if (Updater.hasKey(this)) Updater.check(this, true, msg -> runOnUiThread(() -> {
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
                        if (!isFinishing()) build();
                    }));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---------------------------------------------------------------- tiny view helpers

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        root.addView(t);
        return t;
    }

    private void space(int h) {
        View v = new View(this);
        root.addView(v, new LinearLayout.LayoutParams(1, dp(h)));
    }

    private void button(String label, Runnable onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        root.addView(b, lp);
    }

    private void step(String title, boolean done, String why, String action, Runnable onClick) {
        space(8);
        TextView t = text((done ? "✅  " : "⬜  ") + title, 16, true);
        t.setGravity(Gravity.START);
        text(why, 14, false);
        if (!done) button(action, onClick);
    }

    private void toggle(String title, String sub, boolean on, Consumer<Boolean> changed) {
        Switch s = new Switch(this);
        s.setText(sub == null ? title : title + "\n" + sub);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        s.setChecked(on);
        s.setPadding(0, dp(10), 0, dp(10));
        s.setOnCheckedChangeListener((v, checked) -> changed.accept(checked));
        root.addView(s, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
