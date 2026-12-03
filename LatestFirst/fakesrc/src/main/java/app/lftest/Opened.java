package app.lftest;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

/** TEST ONLY: shows (and logs) what a notification tap opened, e.g. "chat:Rohan" or "article:Markets". */
public class Opened extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String what = getIntent().getStringExtra("what");
        Log.d(Post.TAG, "OPENED " + what);
        TextView t = new TextView(this);
        t.setTextSize(28);
        t.setPadding(60, 300, 60, 60);
        t.setText(getString(R.string.app_name) + "\nopened: " + what);
        setContentView(t);
    }
}
