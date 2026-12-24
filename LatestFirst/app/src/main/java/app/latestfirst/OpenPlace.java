package app.latestfirst;

/**
 * Where an opened stack goes (the "split stack" fix, asked for on 30 Nov). Plain Java, so the
 * JVM tests can check it.
 *
 * Opening a stack used to turn the stack's own notification into the bottom box, updated in
 * place, while the newer boxes and the header went up as new notifications. OxygenOS puts new
 * posts at the very top of the shade, so a stack that was not the top card split: the new boxes
 * landed on top and the bottom box stayed lower down, with other apps' cards between them.
 *
 * Now the stack's own notification becomes the bottom box only when the stack is known to be the
 * top card. Otherwise every box is posted new (they land on top together) and the old stack goes,
 * the same path that was already used for a stack that buzzed a moment ago. The opened group then
 * sits at the top of the shade as one block.
 */
final class OpenPlace {
    private OpenPlace() {
    }

    /** Android keeps a notification that just buzzed above all others for about 10 s. */
    static final long BUZZ_HOLD_MS = 11_000;

    /**
     * true: an opened stack always stays one block (moves to the top when it was lower down).
     * false: the lf20 behaviour (opens in place, can split). One switch to roll back.
     */
    static final boolean KEEP_TOGETHER = true;

    /**
     * Whether the stack's own notification becomes the bottom box of the opened group.
     *
     * @param first     the group is being opened now (no boxes yet)
     * @param off       page offset (0 = the newest messages)
     * @param alertedAt when the stack last buzzed (uptime ms), or null
     * @param now       uptime ms now
     * @param onTop     the stack is known to be the top card of the shade
     */
    static boolean stackBecomesBottomBox(boolean first, int off, Long alertedAt, long now, boolean onTop) {
        if (!first || off != 0) return false;
        if (alertedAt != null && now - alertedAt <= BUZZ_HOLD_MS) return false;
        return onTop || !KEEP_TOGETHER;
    }
}
