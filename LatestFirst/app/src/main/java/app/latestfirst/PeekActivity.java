package app.latestfirst;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The "first tap": a quick preview over whatever you're doing, like iPhone's notification preview.
 * Shows the whole message / recent chat, lets you reply, and "Open" (the second tap) opens the app.
 * Tapping outside closes it and leaves the card where it was.
 */
public class PeekActivity extends Activity {
    static final String EX_CARD = "app.latestfirst.PEEK_CARD";

    private String cardKey;
    private Store.Conv head;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cardKey = getIntent().getStringExtra(EX_CARD);
        Store s = Store.get(this);
        List<Store.Conv> list = cardKey == null ? new ArrayList<>() : Poster.convsOfCard(s, cardKey);
        if (list.isEmpty()) {
            finish();
            return;
        }
        head = list.get(0);

        setContentView(build(list));
    }

    private View build(List<Store.Conv> list) {
        int pad = dp(18);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(26));
        bg.setColor(themeColor(android.R.attr.colorBackground));
        card.setBackground(bg);

        LinearLayout.LayoutParams outer = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        outer.setMargins(dp(10), dp(36), dp(10), dp(10));
        // Full-screen see-through layer: tapping anywhere outside the card closes the preview.
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setOnClickListener(v -> finish());
        card.setClickable(true);
        root.addView(card, outer);

        // App name · time
        TextView meta = new TextView(this);
        meta.setText(Poster.label(this, head.pkg) + "  ·  "
                + DateUtils.getRelativeTimeSpanString(head.lastTime(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS));
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        meta.setAlpha(0.7f);
        card.addView(meta);

        // Name, once
        TextView title = new TextView(this);
        title.setText(head.title != null ? head.title : Poster.label(this, head.pkg));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(4), 0, dp(8));
        card.addView(title);

        // One row per message (chats) or per item (other apps). Tapping a row opens it directly.
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        if (head.messaging) {
            int from = Math.max(0, head.msgs.size() - 20);
            for (int i = from; i < head.msgs.size(); i++) {
                Store.Msg m = head.msgs.get(i);
                CharSequence who = m.mine ? "You" : (head.groupChat ? m.sender : null);
                rows.addView(row(who, m.text, v -> open(head, true)));
            }
        } else {
            for (Store.Conv c : list) {
                Store.Msg m = c.last();
                rows.addView(row(c.title, m != null ? m.text : "", v -> open(c, false)));
            }
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(rows);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.45f);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.post(() -> {
            if (sv.getHeight() > maxH) {
                sv.getLayoutParams().height = maxH;
                sv.requestLayout();
            }
            sv.fullScroll(View.FOCUS_DOWN); // newest message in view
        });

        // Quick reply, if the app supports it (WhatsApp, Telegram, ...)
        Notification.Action reply = replyAction(head);
        if (reply != null) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(12), 0, 0);
            EditText input = new EditText(this);
            input.setHint("Reply…");
            input.setSingleLine(false);
            input.setMaxLines(4);
            input.setImeOptions(EditorInfo.IME_ACTION_SEND);
            row.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageButton send = new ImageButton(this);
            send.setImageResource(android.R.drawable.ic_menu_send);
            send.setBackground(null);
            send.setContentDescription("Send");
            send.setOnClickListener(v -> sendReply(reply, input.getText()));
            row.addView(send, new LinearLayout.LayoutParams(dp(48), dp(48)));
            card.addView(row);
        }

        // Buttons: the original app's other buttons (e.g. Mark as read), then Open.
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, dp(6), 0, 0);
        if (head.actions != null) {
            int n = 0;
            for (Notification.Action a : head.actions) {
                if (a == null || a.actionIntent == null || isReply(a) || TextUtils.isEmpty(a.title) || n == 2) continue;
                Button b = flatButton(a.title.toString());
                b.setOnClickListener(v -> runAction(a));
                buttons.addView(b);
                n++;
            }
        }
        Button open = flatButton("Open " + Poster.label(this, head.pkg));
        open.setTypeface(Typeface.DEFAULT_BOLD);
        open.setOnClickListener(v -> open(head, true));
        buttons.addView(open);
        card.addView(buttons);
        return root;
    }

    /** A tappable row: optional bold label, then the text. */
    private View row(CharSequence label, CharSequence text, View.OnClickListener onTap) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        if (!TextUtils.isEmpty(label)) {
            sb.append(label);
            sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, sb.length(),
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(head.messaging ? ": " : "\n");
        }
        sb.append(text);
        TextView t = new TextView(this);
        t.setText(sb);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setLineSpacing(dp(2), 1f);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        t.setBackgroundResource(ripple.resourceId);
        t.setOnClickListener(onTap);
        return t;
    }

    // ---------------------------------------------------------------- actions

    /** Opens exactly what the original notification would have opened (the chat, the article...). */
    private void open(Store.Conv target, boolean wholeCard) {
        PendingIntent pi = target.contentIntent;
        boolean ok = false;
        if (pi != null) {
            try {
                Bundle opts = null;
                if (Build.VERSION.SDK_INT >= 34) {
                    opts = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
                }
                pi.send(this, 0, null, null, null, null, opts);
                ok = true;
            } catch (PendingIntent.CanceledException ignored) {
            }
        }
        if (!ok) {
            Intent li = getPackageManager().getLaunchIntentForPackage(target.pkg);
            if (li != null) startActivity(li);
        }
        // You've now seen it: clear it, like tapping a normal notification does.
        if (wholeCard) Poster.removeConvs(this, Poster.convsOfCard(Store.get(this), cardKey));
        else Poster.removeConvs(this, java.util.Collections.singletonList(target));
        finish();
    }

    private void sendReply(Notification.Action reply, CharSequence text) {
        if (TextUtils.isEmpty(text)) return;
        RemoteInput[] inputs = reply.getRemoteInputs();
        Intent fill = new Intent();
        Bundle results = new Bundle();
        results.putCharSequence(inputs[0].getResultKey(), text);
        RemoteInput.addResultsToIntent(inputs, fill, results);
        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
        try {
            reply.actionIntent.send(this, 0, fill);
            long now = System.currentTimeMillis();
            head.add(new Store.Msg(null, text.toString(), now, true, "r|" + head.key + "|" + now));
            Poster.postCard(this, cardKey, false);
            Toast.makeText(this, "Sent", Toast.LENGTH_SHORT).show();
        } catch (PendingIntent.CanceledException e) {
            Toast.makeText(this, "Couldn't send. Open the app to reply.", Toast.LENGTH_LONG).show();
        }
        finish();
    }

    private void runAction(Notification.Action a) {
        try {
            a.actionIntent.send();
            Poster.removeConvs(this, Poster.convsOfCard(Store.get(this), cardKey));
        } catch (PendingIntent.CanceledException e) {
            Toast.makeText(this, "That didn't go through.", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private static boolean isReply(Notification.Action a) {
        RemoteInput[] r = a.getRemoteInputs();
        return r != null && r.length > 0;
    }

    private static Notification.Action replyAction(Store.Conv c) {
        if (c.actions == null) return null;
        for (Notification.Action a : c.actions) if (a != null && a.actionIntent != null && isReply(a)) return a;
        return null;
    }

    // ---------------------------------------------------------------- view helpers

    private Button flatButton(String text) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        return b;
    }

    private int themeColor(int attr) {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(attr, tv, true);
        return tv.data;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
