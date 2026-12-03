package app.latestfirst;

import android.app.Activity;
import android.os.Bundle;

/**
 * Invisible: the tap that opens a chat / article lands here for a split second. It opens exactly
 * what the original notification would have opened, then (once the shade has closed) clears just
 * that one chat or email from its stack. Other notifications of the same app stay.
 */
public class OpenActivity extends Activity {
    static final String EX_CONV = "app.latestfirst.OPEN_CONV";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String cardKey = getIntent().getStringExtra(Poster.EX_CARD);
        String convKey = getIntent().getStringExtra(EX_CONV);
        Store.Conv c = convKey == null ? null : Store.get(this).convs.get(convKey);
        if (c != null) Poster.openConv(this, cardKey, c);
        finish();
        overridePendingTransition(0, 0);
    }
}
