package app.latestfirst;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Checks the spam rules and the fact check on made-up notifications. No real messages:
 * every name, number and text here is invented.
 */
public class SpamRulesTest {
    private static SpamRules.Verdict judge(SpamRules.Kind kind, String title, String text) {
        return SpamRules.judge(kind, title, text, false, false);
    }

    @Test
    public void appPromoIsHidden() {
        SpamRules.Verdict v = judge(SpamRules.Kind.APP, "Subscribe to Super PRO",
                "Get 50% off today only. Claim your offer now!");
        assertNotNull(v.reason);
        assertTrue(v.score >= SpamRules.APP_LIMIT);
    }

    @Test
    public void deliveryUpdateIsShown() {
        assertNull(judge(SpamRules.Kind.APP, "Your order",
                "Your order has been shipped and will arrive tomorrow").reason);
    }

    @Test
    public void aCodeIsNeverHiddenEvenWithSellingWords() {
        assertNull(judge(SpamRules.Kind.APP, "Exclusive deal",
                "Your OTP is 482913. Use it to get 50% off, claim now!").reason);
    }

    @Test
    public void publisherPaidSectionIsHiddenButNewsIsShown() {
        assertNotNull(judge(SpamRules.Kind.PUBLISHER, "Pro Opinion", "Read what our experts think").reason);
        assertNull(judge(SpamRules.Kind.PUBLISHER, "Markets",
                "Sensex ends 400 points higher as banks lead a rally").reason);
    }

    @Test
    public void namedFriendTalkingAboutASaleIsShown() {
        assertNull(judge(SpamRules.Kind.CHAT, "Alex", "50% off sale at the mall, want to go?").reason);
    }

    @Test
    public void jobScamFromUnknownNumberIsHiddenButNotInAGroup() {
        String scam = "Part-time job! Earn 5000 per day from home. Join t.me/fakejobs now";
        assertNotNull(judge(SpamRules.Kind.CHAT, "+1 555-0100", scam).reason);
        assertNull(SpamRules.judge(SpamRules.Kind.CHAT, "+1 555-0100", scam, true, false).reason);
    }

    @Test
    public void promotionalSmsHeaderIsHiddenAndServiceSmsIsShown() {
        assertNotNull(judge(SpamRules.Kind.SMS, "AX-SHOPIN-P", "Big sale this weekend").reason);
        assertNull(judge(SpamRules.Kind.SMS, "AX-MYBANK-S", "Rs 500 debited from a/c XX1234").reason);
    }

    @Test
    public void neverKindIsNeverJudged() {
        SpamRules.Verdict v = judge(SpamRules.Kind.NEVER, "Promo", "Subscribe now, 90% off, claim today");
        assertNull(v.reason);
        assertEquals(0, v.score);
    }

    @Test
    public void emptyAndNullTextDoNotCrash() {
        assertNull(judge(SpamRules.Kind.APP, "", "").reason);
        judge(SpamRules.Kind.CHAT, null, null);
        judge(SpamRules.Kind.SMS, null, "");
    }

    @Test
    public void factCheckNamesCodesAndMoney() {
        assertEquals("a code", FactCheck.fact("Your OTP is 482913"));
        assertEquals("money moved", FactCheck.fact("Rs 500 debited from your account on 02-12"));
        assertNull(FactCheck.fact("See you at lunch"));
    }

    private static String repeat(String part, int length) {
        StringBuilder b = new StringBuilder();
        while (b.length() < length) b.append(part);
        return b.toString();
    }

    /** Long runs of digits or punctuation used to take seconds on the main thread. */
    @Test(timeout = 10_000)
    public void longMessagesAreJudgedQuickly() {
        String digits = repeat("7", 5120);
        SpamRules.judge(SpamRules.Kind.CHAT, "+1 555-0100", "warm up", false, false);
        long start = System.nanoTime();
        for (int i = 0; i < 6; i++) SpamRules.judge(SpamRules.Kind.CHAT, "+1 555-0100", digits, false, false);
        for (String part : new String[]{"? ? ", "\n", ". ", "1 "}) {
            SpamRules.judge(SpamRules.Kind.PUBLISHER, "Markets", repeat(part, 5120), false, false);
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        // About 150 ms here after the fix (several seconds before it); the limit leaves room for slow CI.
        assertTrue("took " + ms + " ms", ms < 2_500);
    }

    /**
     * The speed fix must not change a verdict. Any number of spaces, emoji or other
     * non-letters before a cue at the start still counts as the start, as it always has.
     */
    @Test
    public void startCueAfterManyNonLetters() {
        for (String lead : new String[]{"", "   ", repeat(" ", 11), repeat("\uD83D\uDE42", 22), "** -- ## !! ** "}) {
            SpamRules.Verdict v = judge(SpamRules.Kind.PUBLISHER, "Markets", lead + "check the fii data today");
            assertEquals("lead [" + lead + "]", "no news in it: check some data", v.reason);
        }
    }

    /** "Something due" still looks for the amount or date anywhere on the same line. */
    @Test
    public void dueAmountFarAlongTheLine() {
        assertEquals("something due", FactCheck.fact("Your electricity bill is due" + repeat(" and more words", 450) + " Rs 1,200"));
    }

    @Test
    public void sameTemplateWithDifferentNumbers() {
        assertEquals(SpamRules.template("Offer", "Rs 1 for 30 days"), SpamRules.template("Offer", "Rs 49 for 3 days"));
    }
}
