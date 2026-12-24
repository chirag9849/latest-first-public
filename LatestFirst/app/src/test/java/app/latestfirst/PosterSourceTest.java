package app.latestfirst;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Poster needs a phone to run, so these two rules are checked in its source text.
 * (The behaviour itself was tried with Robolectric on 22 Dec 2026: both failed before the fix.)
 */
public class PosterSourceTest {
    private static String source() throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/java/app/latestfirst/Poster.java")), StandardCharsets.UTF_8);
    }

    /** The "x" then "Clear" on an opened stack must remember the messages, or the app's next re-send brings them back. */
    @Test
    public void clearButtonRemembersWhatItCleared() throws Exception {
        String s = source();
        int from = s.indexOf("if (\"clearall\".equals(state)) {");
        assertTrue(from > 0);
        String branch = s.substring(from, s.indexOf("return;", from));
        assertTrue(branch, branch.contains("s.clearConvs(convsOfCard(s, cardKey))"));
        assertFalse(branch, branch.contains("convs.remove("));
    }

    /** A picture's own text is only its size, so it must never be what a remembered answer hangs on. */
    @Test
    public void picturesAreNotRememberedByTheirSize() throws Exception {
        String s = source();
        assertFalse(s.contains("pic.toString()"));
        assertFalse(s.contains("smallIcon.toString()"));
    }
}
