package app.latestfirst;

import java.util.List;
import java.util.Objects;

/** The rules for what counts as new, in plain Java (no Android) so they can be tested on the PC. */
final class Fresh {
    private Fresh() {
    }

    /** Closer than this to your clear, a notification's own time may still be the cleared one's. */
    static final long CLEAR_SLACK_MS = 10_000;

    /**
     * You cleared a notification and the app posts the same words again: a new event ("Your order is
     * here" for the next order), or the old one re-sent?
     * @param when the app's own time for it, 0 if it gave none
     * @param once the app asked to alert once only: it is updating, not telling you something new
     */
    static boolean newEvent(long when, long clearedAt, boolean once) {
        return !once && when > clearedAt + CLEAR_SLACK_MS;
    }

    /** One chat message, as far as telling an edit from a new message needs it. */
    static final class Line {
        final long time;
        final String sender, text;

        Line(long time, CharSequence sender, CharSequence text) {
            this.time = time;
            this.sender = sender == null ? null : sender.toString();
            this.text = String.valueOf(text);
        }

        boolean sameSlot(Line o) {
            return time == o.time && Objects.equals(sender, o.sender);
        }
    }

    /**
     * Which message on the card {@code line} is the edited version of: its index in {@code card}, or
     * -1 if it is a message of its own. Same time and sender, and the old words are gone from what the
     * app sends now ({@code sent}). Whole-second times (WhatsApp) can belong to two messages, so then
     * the app must also be re-sending another message we know: it lists them all, and left this one out.
     */
    static int editOf(Line line, List<Line> card, List<Line> sent) {
        for (Line s : card) if (s.sameSlot(line) && s.text.equals(line.text)) return -1; // already on it
        for (int i = 0; i < card.size(); i++) {
            Line old = card.get(i);
            if (!old.sameSlot(line)) continue;
            boolean stillSent = false, resent = false;
            for (Line s : sent) {
                if (s.sameSlot(old) && s.text.equals(old.text)) stillSent = true;
                for (Line k : card) if (k != old && k.sameSlot(s) && k.text.equals(s.text)) resent = true;
            }
            if (!stillSent && (line.time % 1000 != 0 || resent)) return i;
        }
        return -1;
    }

    /**
     * Cards that just went up new are on top, in the order they were posted. Is the shade still newest
     * first? {@code stayed} = times of the cards that did not move, {@code landed} = the new ones.
     */
    static boolean inOrder(List<Long> stayed, List<Long> landed) {
        long top = Long.MIN_VALUE;
        for (long t : stayed) top = Math.max(top, t);
        for (long t : landed) {
            if (t < top) return false;
            top = t;
        }
        return true;
    }
}
