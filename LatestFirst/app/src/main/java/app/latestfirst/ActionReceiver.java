package app.latestfirst;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.util.Collections;

/**
 * Handles taps and buttons on our cards:
 *  - PEEK: first tap on a card shows more lines; the redrawn card opens the app on the next tap.
 *  - FORWARD: Reply / Mark as read, passed on to the original app, then our card is updated.
 */
public class ActionReceiver extends BroadcastReceiver {
    static final String ACTION_PEEK = "app.latestfirst.PEEK";
    static final String ACTION_FORWARD = "app.latestfirst.FORWARD";
    static final String EX_KEY = "app.latestfirst.ACTION_CONV";
    static final String EX_ORIGINAL = "app.latestfirst.ACTION_ORIGINAL";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (Poster.ACTION_STATE.equals(intent.getAction())) {
            Dbg.d("LatestFirst", "tap " + intent.getStringExtra(Poster.EX_STATE) + " at " + android.os.SystemClock.uptimeMillis());
            String card = intent.getStringExtra(Poster.EX_CARD);
            String state = intent.getStringExtra(Poster.EX_STATE);
            final Context app = ctx.getApplicationContext();
            if (card != null && state != null) ShadeHelper.whenOn(app, () -> Poster.setState(app, card, state));
            return;
        }
        if (Experiments.ACTION_TAPTEST.equals(intent.getAction())) {
            Experiments.onTapB(ctx);
            return;
        }
        if (ACTION_PEEK.equals(intent.getAction())) {
            String card = intent.getStringExtra(Poster.EX_CARD);
            if (card == null) return;
            Store s = Store.get(ctx);
            if (Poster.convsOfCard(s, card).isEmpty()) return;
            s.peeked.add(card);
            Poster.postCard(ctx, card, false);
            return;
        }
        forward(ctx, intent);
    }

    private void forward(Context ctx, Intent intent) {
        Notification.Action orig = original(intent);
        String key = intent.getStringExtra(EX_KEY);
        if (orig == null || orig.actionIntent == null || key == null) return;

        Store store = Store.get(ctx);
        Store.Conv c = store.convs.get(key);
        Bundle results = RemoteInput.getResultsFromIntent(intent);
        RemoteInput[] inputs = orig.getRemoteInputs();

        try {
            if (results != null && inputs != null && inputs.length > 0) {
                Intent fill = new Intent();
                RemoteInput.addResultsToIntent(inputs, fill, results);
                RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
                orig.actionIntent.send(ctx, 0, fill);
                CharSequence typed = results.getCharSequence(inputs[0].getResultKey());
                if (c != null) {
                    long now = System.currentTimeMillis();
                    if (typed != null) c.add(new Store.Msg(null, typed, now, true, "r|" + key + "|" + now));
                    // Redraw silently; this also clears the "sending" spinner.
                    Poster.postCard(ctx, Poster.cardKey(c), false);
                } else {
                    Poster.cancelCard(ctx, key);
                }
            } else {
                orig.actionIntent.send();
                if (c != null) Poster.removeConvs(ctx, Collections.singletonList(c));
                else Poster.cancelCard(ctx, key);
            }
        } catch (PendingIntent.CanceledException e) {
            Toast.makeText(ctx, "That didn't go through. Open the app to do it there.", Toast.LENGTH_LONG).show();
        }
    }

    @SuppressWarnings("deprecation")
    private static Notification.Action original(Intent i) {
        if (Build.VERSION.SDK_INT >= 33) return i.getParcelableExtra(EX_ORIGINAL, Notification.Action.class);
        return i.getParcelableExtra(EX_ORIGINAL);
    }
}
