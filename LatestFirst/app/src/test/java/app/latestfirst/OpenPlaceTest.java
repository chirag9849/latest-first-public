package app.latestfirst;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The split-stack fix: an opened stack opens in place only when it is the top card. */
public class OpenPlaceTest {
    private static final long NOW = 1_000_000L;

    @Test
    public void topCardOpensInPlace() {
        assertTrue(OpenPlace.stackBecomesBottomBox(true, 0, null, NOW, true));
        assertTrue(OpenPlace.stackBecomesBottomBox(true, 0, NOW - 60_000, NOW, true));
    }

    @Test
    public void stackLowerDownMovesUpAsOneBlock() {
        // Not known to be on top: every box is posted new, so none is left behind.
        assertTrue(OpenPlace.KEEP_TOGETHER);
        assertFalse(OpenPlace.stackBecomesBottomBox(true, 0, null, NOW, false));
        assertFalse(OpenPlace.stackBecomesBottomBox(true, 0, NOW - 60_000, NOW, false));
    }

    @Test
    public void justBuzzedStackIsNeverTheBottomBox() {
        assertFalse(OpenPlace.stackBecomesBottomBox(true, 0, NOW - 1_000, NOW, true));
        assertFalse(OpenPlace.stackBecomesBottomBox(true, 0, NOW - OpenPlace.BUZZ_HOLD_MS, NOW, true));
        assertTrue(OpenPlace.stackBecomesBottomBox(true, 0, NOW - OpenPlace.BUZZ_HOLD_MS - 1, NOW, true));
    }

    @Test
    public void onlyTheFirstOpenOnTheFirstPage() {
        assertFalse(OpenPlace.stackBecomesBottomBox(false, 0, null, NOW, true));
        assertFalse(OpenPlace.stackBecomesBottomBox(true, 4, null, NOW, true));
    }
}
