package app.latestfirst;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** The fact check on made-up texts. Every text here is invented. */
public class FactCheckTest {
    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    @Test
    public void somethingDueIsFound() {
        assertEquals("something due", FactCheck.fact("Your electricity bill is due on 12/05. Pay now"));
        assertEquals("something due", FactCheck.fact("EMI of Rs 4,500 due tomorrow for loan"));
        assertNull(FactCheck.fact("Big sale on everything, shop now"));
    }

    /** A long line of "due due due ..." took seconds (the check read to the line end for every word). */
    @Test(timeout = 5000)
    public void aLongLineOfDueWordsIsQuick() {
        long t0 = System.nanoTime();
        assertNull(FactCheck.fact(repeat("due ", 5000)));
        assertEquals("something due", FactCheck.fact(repeat("due ", 5000) + "Rs 10"));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue("took " + ms + " ms", ms < 2000);
    }

    /** The fast check gives exactly the old pattern's answer. */
    @Test
    public void fastCheckAgreesWithTheOldPattern() {
        String[] t = {"bill", "emi", "sip", "dues", "rent", "fees", "payment", "invoice", "due", "overdue", "generated",
                "debited", "due on", "due by", "overdue since", "Rs. 500", "rs12", "INR 99.5", "₹1,200", "today",
                "tomorrow", "12/05", "5 pm", "10:30", "3rd jan", "jan 3", "monday", "\n", ".", "!", "?", ",", "-",
                "x", "billing", "your", "is", "12", "2026"};
        Random r = new Random(7);
        int found = 0;
        for (int i = 0; i < 20000; i++) {
            StringBuilder b = new StringBuilder();
            for (int j = 1 + r.nextInt(30); j > 0; j--) {
                String w = t[r.nextInt(t.length)];
                b.append(r.nextInt(4) == 0 ? w.toUpperCase() : w);
                if (r.nextInt(3) > 0) b.append(' ');
            }
            String s = b.toString();
            boolean old = FactCheck.somethingDueByPattern(s);
            if (old) found++;
            assertEquals(s, old, FactCheck.somethingDue(s));
        }
        assertTrue(found > 1000);
    }
}
