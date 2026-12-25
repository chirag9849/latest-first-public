package app.latestfirst;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Search everything that was put on a card in the last 30 days, also after it was cleared. */
public class HistoryActivity extends Activity {
    private static final int PAGE = 100;
    private static final long TYPING_PAUSE_MS = 200;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Runnable load = this::load;
    private final List<History.Row> rows = new ArrayList<>();
    /** Rows sent to spam from this screen: not listed again while it is open. */
    private final Set<String> marked = new HashSet<>();
    /** Only the answer to the newest question is shown. */
    private volatile int asked;
    private String query = "";
    private String shown = "";
    private int limit = PAGE;

    private ListView list;
    private TextView empty;
    private Button older;

    /** The list only builds the rows on screen and reuses them, so thousands of rows don't lag. */
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int i) {
            return rows.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int i, View old, ViewGroup parent) {
            RowView v = old instanceof RowView ? (RowView) old : new RowView();
            v.show(rows.get(i));
            return v;
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // The keyboard comes up when the box is tapped, not over the list on opening.
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        LinearLayout root = column();
        root.setFitsSystemWindows(true);

        EditText search = new EditText(this);
        search.setId(android.R.id.edit); // keeps the words when the phone is turned
        search.setHint("Search");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (query.equals(s.toString())) return;
                query = s.toString();
                limit = PAGE;
                asked++; // an answer still on its way is for the old words
                main.removeCallbacks(load);
                main.postDelayed(load, TYPING_PAUSE_MS);
            }
        });
        LinearLayout.LayoutParams lp = wide();
        lp.setMargins(dp(12), dp(8), dp(12), 0);
        root.addView(search, lp);

        LinearLayout header = column();
        text(header, 13).setText("Kept on this phone only, for 30 days. Codes are not kept. Hidden spam is in its own list.");
        empty = text(header, 15);
        empty.setPadding(0, dp(16), 0, dp(16));
        empty.setVisibility(View.GONE);

        LinearLayout footer = column();
        footer.setPadding(0, dp(12), 0, dp(32));
        older = button("Show older", () -> {
            limit += PAGE;
            load();
        });
        older.setVisibility(View.GONE);
        footer.addView(older, narrow());
        Switch keep = new Switch(this);
        keep.setText("Keep history");
        keep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        keep.setChecked(History.on(this));
        keep.setPadding(0, dp(12), 0, dp(12));
        keep.setOnCheckedChangeListener((v, on) -> History.setOn(this, on));
        footer.addView(keep, wide());
        footer.addView(button("Clear history", this::askClear), narrow());

        list = new ListView(this);
        list.setPadding(dp(16), 0, dp(16), 0);
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        list.setSelector(android.R.color.transparent); // only the buttons react to a tap
        list.addHeaderView(header, null, false);
        list.addFooterView(footer, null, false);
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load(); // newer messages may have arrived
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(load);
        asked++;
        bg.shutdown();
        super.onDestroy();
    }

    private void load() {
        main.removeCallbacks(load);
        int mine = ++asked;
        String q = query;
        int n = limit;
        bg.execute(() -> {
            if (mine != asked) return; // a newer question is waiting behind this one
            // One more than is shown tells whether there is anything older.
            List<History.Row> got = History.search(this, q, Long.MAX_VALUE, n + 1);
            main.post(() -> {
                if (mine == asked) show(q, n, got);
            });
        });
    }

    private void show(String q, int n, List<History.Row> got) {
        boolean more = got.size() > n;
        if (more) got = got.subList(0, n);
        rows.clear();
        for (History.Row r : got) if (!marked.contains(key(r))) rows.add(r);
        older.setVisibility(more ? View.VISIBLE : View.GONE);
        boolean newWords = !q.equals(shown);
        shown = q;
        redraw();
        if (newWords) list.setSelection(0);
    }

    private void redraw() {
        empty.setText(HistoryText.words(shown).isEmpty() ? "Nothing yet." : "Nothing found.");
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void askClear() {
        new AlertDialog.Builder(this)
                .setTitle("Clear history?")
                .setMessage("This deletes everything kept here. It cannot be undone.")
                .setPositiveButton("Clear", (d, w) -> {
                    History.clear(this);
                    load();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** The card conversation, if it is still there: the one holding this message, or for a chat the same chat. */
    private Store.Conv conv(History.Row r) {
        Store.Conv sameChat = null;
        for (Store.Conv c : Store.get(this).convsFor(r.pkg)) {
            for (Store.Msg m : c.msgs) if (m.id.equals(r.id)) return c;
            if (r.chat && r.title.equals(String.valueOf(c.title))) sameChat = c;
        }
        return sameChat;
    }

    private boolean replied(History.Row r) {
        for (Store.Conv c : Store.get(this).convsFor(r.pkg)) {
            if (!r.title.equals(String.valueOf(c.title))) continue;
            for (Store.Msg m : c.msgs) if (m.mine) return true;
        }
        return false;
    }

    private void open(History.Row r) {
        Store.Conv c = conv(r);
        // Like a tap on a card: opening the app from here must not clear its other cards.
        Poster.tappedPkg = r.pkg;
        Poster.tappedAt = System.currentTimeMillis();
        if (c != null && Poster.directOpen(this, c) != null) {
            Poster.sendOpen(this, c);
            return;
        }
        Intent li = getPackageManager().getLaunchIntentForPackage(r.pkg);
        if (li != null) {
            try {
                startActivity(li);
                return;
            } catch (RuntimeException e) {
                Dbg.w("LatestFirst", "history: open " + r.pkg, e);
            }
        }
        Toast.makeText(this, "Can't open this app.", Toast.LENGTH_SHORT).show();
    }

    private void spam(History.Row r) {
        String line = Spam.mark(this, r.pkg, r.title, r.text, r.time, r.chat, r.id);
        Toast.makeText(this, line, Toast.LENGTH_SHORT).show();
        marked.add(key(r));
        rows.remove(r);
        redraw();
    }

    private static String key(History.Row r) {
        return r.id + "|" + r.time;
    }

    /** One row of the list. */
    private final class RowView extends LinearLayout {
        private final TextView when, title, body;
        private final Button open, spam;
        private History.Row row;

        RowView() {
            super(HistoryActivity.this);
            setOrientation(VERTICAL);
            View line = new View(HistoryActivity.this);
            line.setBackgroundColor(0x33888888);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1));
            lp.setMargins(0, dp(10), 0, dp(8));
            addView(line, lp);
            when = text(this, 13);
            when.setAlpha(0.7f);
            title = text(this, 16);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            body = text(this, 15);
            LinearLayout buttons = new LinearLayout(HistoryActivity.this);
            open = button("Open", () -> open(row));
            spam = button("Spam", () -> spam(row));
            buttons.addView(open);
            buttons.addView(spam);
            addView(buttons);
        }

        void show(History.Row r) {
            row = r;
            when.setText(Poster.label(HistoryActivity.this, r.pkg) + "  ·  " + DateUtils.getRelativeTimeSpanString(r.time));
            title.setText(r.title);
            title.setVisibility(r.title.isEmpty() ? GONE : VISIBLE);
            body.setText(r.group && !r.sender.isEmpty() ? r.sender + ": " + r.text : r.text);
            boolean mark = !r.group && Spam.canMark(HistoryActivity.this, r.pkg, r.chat, false, replied(r));
            spam.setVisibility(mark ? VISIBLE : GONE);
        }
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        return c;
    }

    private TextView text(LinearLayout into, int sp) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setPadding(0, dp(2), 0, dp(2));
        into.addView(t, wide());
        return t;
    }

    private Button button(String label, Runnable r) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> r.run());
        return b;
    }

    private static LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private static LinearLayout.LayoutParams narrow() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
