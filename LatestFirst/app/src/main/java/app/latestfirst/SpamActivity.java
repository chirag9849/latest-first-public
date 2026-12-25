package app.latestfirst;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** What the spam filter hid (last 7 days): check each one, open it, or bring it back with "Not spam". */
public class SpamActivity extends Activity {
    private LinearLayout root;
    private boolean trial;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setFitsSystemWindows(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, p, p, dp(40));
        sv.addView(root);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        build();
    }

    private void build() {
        root.removeAllViews();
        if (trial) {
            buildTrial();
            return;
        }
        text("Spam (skipped)", 22, true);
        text("Promos, subscription pushes and scam messages that Latest First didn't show you. Codes, payments, "
                + "deliveries, bookings, interviews, group chats and chats you've replied to are never hidden. "
                + "You can also mark spam yourself with the Spam button on a card or in the search list; "
                + "\"Not spam\" undoes it.", 14, false);
        Switch s = new Switch(this);
        s.setText("Hide spam");
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        s.setChecked(Spam.on(this));
        s.setPadding(0, dp(12), 0, dp(12));
        s.setOnCheckedChangeListener((v, on) -> Spam.setOn(this, on));
        root.addView(s);
        root.addView(button("Trial list: would hide " + Trial.log(this).size(), () -> {
            trial = true;
            build();
        }));

        List<Spam.Entry> list = Spam.log(this);
        if (list.isEmpty()) {
            space(12);
            text("Nothing hidden in the last 7 days.", 15, false);
            return;
        }
        for (Spam.Entry e : list) {
            space(14);
            View line = new View(this);
            line.setBackgroundColor(0x33888888);
            root.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
            space(8);
            text(Poster.label(this, e.pkg) + "  ·  " + DateUtils.getRelativeTimeSpanString(e.time), 13, false).setAlpha(0.7f);
            text(e.title, 16, true);
            if (!e.text.isEmpty()) text(e.text, 15, false);
            text("Why: " + e.reason, 12, false).setAlpha(0.6f);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(button("Not spam", () -> {
                Spam.notSpam(this, e);
                Toast.makeText(this, Store.get(this).isMirrored(this, e.pkg)
                        ? "Back in your notifications. Won't be hidden again."
                        : "Won't be hidden again. Tap Open to see it.", Toast.LENGTH_SHORT).show();
                build();
            }));
            row.addView(button("Open", () -> {
                PendingIntent pi = Spam.intentOf(e.id);
                try {
                    if (pi != null) pi.send();
                    else {
                        Intent li = getPackageManager().getLaunchIntentForPackage(e.pkg);
                        if (li != null) startActivity(li);
                    }
                } catch (Exception ex) {
                    Intent li = getPackageManager().getLaunchIntentForPackage(e.pkg);
                    if (li != null) startActivity(li);
                }
            }));
            row.addView(button("Remove", () -> {
                Spam.remove(this, e.id);
                build();
            }));
            root.addView(row);
        }
    }

    /** What the trial would hide. Everything here was shown to you as usual. */
    private void buildTrial() {
        root.addView(button("Back to hidden spam", () -> {
            trial = false;
            build();
        }));
        text("Trial: would hide", 22, true);
        text("Nothing here was hidden. These are company texts in which no real fact was found (no code, "
                + "money moved, account or reference number, order, booking, due date or change to your service), "
                + "and Moneycontrol or ET messages with no news that arrived three times. Kept 14 days, on this phone.", 14, false);
        text("Company texts judged so far: " + Trial.number(this, "judged") + ". Not judged, by sender shown: "
                + Trial.number(this, "name") + " by name, " + Trial.number(this, "phone") + " by phone number, "
                + Trial.number(this, "othercode") + " other codes.", 14, false);
        List<Trial.Item> list = Trial.log(this);
        if (list.isEmpty()) {
            space(12);
            text("Nothing so far.", 15, false);
            return;
        }
        for (Trial.Item e : list) {
            space(14);
            View line = new View(this);
            line.setBackgroundColor(0x33888888);
            root.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
            space(8);
            text(Poster.label(this, e.pkg) + "  ·  " + DateUtils.getRelativeTimeSpanString(e.time), 13, false).setAlpha(0.7f);
            text(e.title, 16, true);
            text(e.text, 15, false);
            text("Why: " + e.why, 12, false).setAlpha(0.6f);
        }
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(2), 0, dp(2));
        root.addView(t);
        return t;
    }

    private Button button(String label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    private void space(int h) {
        root.addView(new View(this), new LinearLayout.LayoutParams(1, dp(h)));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
