package app.latestfirst;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Names (notification titles) in log lines. The name here is invented. */
public class DbgNameTest {
    @Test
    public void namesStayInDebugLogsAndAreHiddenInReleaseLogs() {
        assertEquals("Asha Rao", Dbg.name("Asha Rao", true));
        assertEquals("(name hidden)", Dbg.name("Asha Rao", false));
        assertEquals("null", Dbg.name(null, false));
        // The unit tests run the debug build, which is what the app is built as for daily use: unchanged.
        assertEquals(BuildConfig.DEBUG ? "Asha Rao" : "(name hidden)", Dbg.name("Asha Rao"));
        assertEquals(true, BuildConfig.DEBUG);
    }
}
