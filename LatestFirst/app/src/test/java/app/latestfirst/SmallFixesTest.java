package app.latestfirst;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.util.Arrays;

import org.junit.Test;

/** Small fixes from the December review. Every text and name here is invented. */
public class SmallFixesTest {
    @Test
    public void cutNeverSplitsAnEmoji() {
        String s = "abc😀def"; // "abc", one emoji (two chars), "def"
        assertEquals(3, Cut.end(s, 4));   // would split the emoji: cut before it
        assertEquals(5, Cut.end(s, 5));   // after the whole emoji: unchanged
        assertEquals(3, Cut.end(s, 3));
        assertEquals(s.length(), Cut.end(s, 100));
        assertEquals(2, Cut.end("abcdef", 2));
        assertEquals(0, Cut.end("abc", 0));
    }

    @Test
    public void judgeChatTakesANullTitle() {
        assertNotNull(SpamRules.judgeChat(SpamRules.Kind.SMS, null, Arrays.asList("Hello there"), false, false, true));
        assertNotNull(SpamRules.judgeChat(SpamRules.Kind.SMS, null, Arrays.asList("Hello there"), false, false, false));
    }
}
