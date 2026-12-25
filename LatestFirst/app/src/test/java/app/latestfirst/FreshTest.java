package app.latestfirst;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class FreshTest {
    private static final long T = 1_800_000_000_000L; // a whole second

    private static Fresh.Line l(long time, String sender, String text) {
        return new Fresh.Line(time, sender, text);
    }

    @Test
    public void sameWordsAgainAreNewOnlyWithALaterTime() {
        assertTrue(Fresh.newEvent(T + 60_000, T, false));
        assertFalse("the one you cleared, re-sent", Fresh.newEvent(T - 5_000, T, false));
        assertFalse("posted while you were clearing it", Fresh.newEvent(T + 9_000, T, false));
        assertFalse("an update", Fresh.newEvent(T + 60_000, T, true));
        assertFalse("no time given", Fresh.newEvent(0, T, false));
    }

    @Test
    public void editedMessageReplacesTheOldOne() {
        List<Fresh.Line> card = Arrays.asList(l(T - 5_000, "Asha", "hello"), l(T, "Asha", "at five"));
        List<Fresh.Line> sent = Arrays.asList(l(T - 5_000, "Asha", "hello"), l(T, "Asha", "at six"));
        assertEquals(1, Fresh.editOf(sent.get(1), card, sent));
        // Exact times never clash by chance: no other message is needed as proof.
        List<Fresh.Line> one = Collections.singletonList(l(T + 7, "Asha", "at five"));
        assertEquals(0, Fresh.editOf(l(T + 7, "Asha", "at six"), one, Collections.singletonList(l(T + 7, "Asha", "at six"))));
    }

    @Test
    public void twoMessagesInOneSecondAreBothKept() {
        List<Fresh.Line> card = Arrays.asList(l(T - 5_000, "Asha", "hello"), l(T, "Asha", "at five"));
        Fresh.Line second = l(T, "Asha", "or six");
        assertEquals("both sent", -1, Fresh.editOf(second, card, Arrays.asList(card.get(0), card.get(1), second)));
        assertEquals("only the new one sent: no proof", -1, Fresh.editOf(second, card, Collections.singletonList(second)));
        Fresh.Line other = l(T, "Ravi", "or six");
        assertEquals("another person", -1, Fresh.editOf(other, card, Arrays.asList(card.get(0), other)));
        assertEquals("nothing changed", -1, Fresh.editOf(card.get(1), card, card));
    }

    @Test
    public void shadeOrder() {
        assertTrue(Fresh.inOrder(Arrays.asList(5L, 9L), Arrays.asList(9L, 12L)));
        assertTrue(Fresh.inOrder(Collections.emptyList(), Collections.singletonList(1L)));
        assertTrue(Fresh.inOrder(Collections.singletonList(5L), Collections.emptyList()));
        assertFalse("a newer card stayed below", Fresh.inOrder(Collections.singletonList(20L), Collections.singletonList(12L)));
        assertFalse("landed the wrong way round", Fresh.inOrder(Collections.emptyList(), Arrays.asList(12L, 9L)));
    }
}
