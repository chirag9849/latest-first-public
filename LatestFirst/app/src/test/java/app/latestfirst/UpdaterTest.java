package app.latestfirst;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The phone's updater reads only release tags of the form "lf<number>". */
public class UpdaterTest {
    @Test
    public void buildNumberFromTag() {
        assertEquals(23, Updater.buildOf("lf23"));
        assertEquals(7, Updater.buildOf("lf7"));
        assertEquals(-1, Updater.buildOf("v0.1.0"));   // the old private release
        assertEquals(-1, Updater.buildOf("lf"));
        assertEquals(-1, Updater.buildOf("lf23b"));
        assertEquals(-1, Updater.buildOf("LF23"));
        assertEquals(-1, Updater.buildOf(null));
        assertEquals(-1, Updater.buildOf("lf1234567")); // too long to be a build number
    }
}
