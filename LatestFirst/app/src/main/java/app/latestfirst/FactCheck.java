package app.latestfirst;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trial: instead of listing advert wording, which never ends, ask whether a company text
 * carries a real fact for the reader: a code, money moved, an account or reference number, an order,
 * delivery or booking, something due, an appointment, a change to their service. Plain Java.
 * Nothing is hidden because of this yet: the app only records what it would hide.
 */
final class FactCheck {
    private static Pattern p(String re) {
        return Pattern.compile(re, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static class Fact {
        final Pattern re; final String label;
        Fact(String label, String re) { this.label = label; this.re = p(re); }
        boolean in(String s) { return re.matcher(s).find(); }
    }

    private static final String MONEY = "(?:₹|\\brs\\.? ?|\\binr ?)[\\d,]*\\d(?:\\.\\d+)?";

    /** A day, date or clock time. */
    private static final String WHEN = "(?:\\btoday\\b|\\btomorrow\\b|\\btonight\\b|\\b\\d{1,2}[-/]\\d{1,2}(?:[-/]\\d{2,4})?\\b"
            + "|\\b\\d{1,2}(?:st|nd|rd|th)?[- ]?(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*"
            + "|\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* \\d{1,2}\\b"
            + "|\\b(?:mon|tues|wednes|thurs|fri|satur|sun)day\\b|\\b\\d{1,2}(?::\\d{2})? ?(?:am|pm)\\b|\\b\\d{1,2}:\\d{2}\\b)";

    /** A bill, EMI, fee... word with "due" (or similar) soon after it and a sum or a date later on its line. */
    private static final String DUE_WORD = "\\b(bill|emi|premium|instal?l?ment|sip|dues?|rent|fees?|payment|invoice)\\b(?=[^\\n]{0,90}\\b(due|overdue|generated|debited)\\b)";
    private static final String DUE_ON = "\\b(due|overdue) (on|by|date|since)\\b[^.!?\\n]{0,20}";

    /**
     * "Something due". It used to be one pattern, DUE_WORD + "(?=[^\\n]*(MONEY|WHEN))" | DUE_ON + WHEN,
     * whose second lookahead read to the end of the line again for every bill / due word: a long
     * line of them took seconds. This gives exactly the same answer in one pass per line: a word
     * qualifies when a sum or a date starts at or after its end on the same line, so it is enough
     * to know the LAST place on the line where one starts.
     */
    private static final class DueFact extends Fact {
        private final Pattern word = p(DUE_WORD);
        private final Pattern moneyOrWhen = p("(?:" + MONEY + "|" + WHEN + ")");
        private final Pattern dueOn = p(DUE_ON + WHEN);

        DueFact(String label) { super(label, DUE_WORD + "(?=[^\\n]*(" + MONEY + "|" + WHEN + "))" + "|" + DUE_ON + WHEN); }

        @Override
        boolean in(String s) {
            Matcher w = word.matcher(s);
            Matcher mw = moneyOrWhen.matcher(s);
            mw.useTransparentBounds(true);
            mw.useAnchoringBounds(false);
            int lineEnd = -1, last = -1;
            while (w.find()) {
                int at = w.end();
                if (at > lineEnd) {
                    lineEnd = s.indexOf('\n', at);
                    if (lineEnd < 0) lineEnd = s.length();
                    last = -1;
                    for (int q = lineEnd - 1; q >= at; q--) {
                        mw.region(q, s.length());
                        if (mw.lookingAt()) { last = q; break; }
                    }
                }
                if (last >= at) return true;
            }
            return dueOn.matcher(s).find();
        }
    }

    private static final DueFact DUE = new DueFact("something due");

    /** For tests: the fast check and the old single pattern must always agree. */
    static boolean somethingDue(String s) { return DUE.in(s); }
    static boolean somethingDueByPattern(String s) { return DUE.re.matcher(s).find(); }

    private static final Fact[] FACTS = {
            new Fact("a code", "\\b(otp|one[- ]time (password|pin|code)|verification code|security code|passcode)\\b"
                    + "|\\b\\d{3}[ -]?\\d{1,5}\\b[^.!?\\n]{0,30}\\b(to (verify|log ?in|sign ?in|confirm|authenticate)|is your [^.!?\\n]{0,20}code)"
                    + "|\\b(share|use|enter) (the )?(code|pin)\\b[^.!?\\n]{0,12}\\b\\d{3,8}\\b"
                    + "|\\b(use|enter) \\d{4,8} (to|for|as)\\b"),
            new Fact("your account or card number", "\\b(a/c|ac|acct|account|card|folio|wallet|loan)\\b[^.\\n]{0,24}?(\\b[x]{1,}\\d{3,}|\\*+ ?\\d{3,}|\\bending (in |with )?\\d{3,})"
                    + "|\\b[x]{2,}\\d{3,}\\b|\\*{2,}\\d{3,}|\\b(a/c|acct|account|card) ending (in |with )?\\d{3,}"),
            new Fact("a reference number", "\\b(ref|reference|txn|transaction|utr|rrn|order|booking|pnr|awb|ticket|complaint|request|sr|crn|policy|folio|application|consignment|tracking|shipment|invoice|receipt|enrolment|registration|roll|case|docket|consumer|connection)"
                    + "\\b ?(no\\b|number\\b|id\\b|#)?\\.?\\s*(is |: ?|- ?|# ?)?(?=[a-z/-]{0,12}\\d)[a-z0-9/-]{5,}"),
            new Fact("money moved", "\\b(debited|deducted|withdrawn|reversed|refunded)\\b"
                    + "|" + MONEY + "[^.!?\\n]{0,40}\\b(has been |have been |was |is )?(credited|received|paid|sent|transferred|spent)\\b"
                    + "|\\b(credited|received|paid|sent|transferred|spent)\\b[^.!?\\n]{0,25}" + MONEY
                    + "|\\b(we(['’]ve| have)? received|you(['’]ve| have)? (paid|spent|sent))\\b"
                    + "|\\bpayment\\b[^.!?\\n]{0,40}\\b(received|successful|failed|declined|unsuccessful|processed|pending)\\b"
                    + "|\\b(transaction|txn|upi|autopay|auto-?debit|mandate)\\b[^.!?\\n]{0,50}\\b(successful|failed|declined|processed|executed|created|revoked|paused)\\b"
                    + "|\\brefund\\b[^.!?\\n]{0,40}\\b(processed|initiated|credited|issued)\\b"
                    + "|\\b(avl|available|closing|ledger) (bal|balance)\\b"),
            new Fact("an order or delivery", "\\bout for delivery\\b|\\b(has been|was|is|been) (shipped|dispatched|delivered|picked up|cancelled|packed|returned)\\b"
                    + "|\\byour (order|parcel|package|shipment|courier|consignment)\\b[^.!?\\n]{0,60}\\b(placed|confirmed|shipped|dispatched|delivered|arriving|arrive|reach|delayed|cancelled|picked)\\b"
                    + "|\\b(delivery (partner|agent|executive|boy)|your (driver|rider|captain|cab))\\b"),
            DUE,
            new Fact("a booking or appointment", "\\b(appointment|booking|reservation|slot|interview|exam|test|class|meeting|visit|pickup|delivery|flight|train|bus|show|session|check-?in)\\b"
                    + "[^.!?\\n]{0,70}\\b(is |has been |was )?(confirmed|booked|scheduled|rescheduled|cancelled|delayed|postponed|moved)\\b"
                    + "|\\byour (appointment|booking|reservation|slot|interview|exam|flight|train|ticket)\\b[^\\n]{0,80}" + WHEN
                    + "|\\bpnr\\b|\\bboarding pass\\b|\\bgate (no\\.? )?[a-z]?\\d+\\b|\\bshortlisted\\b|\\badmit card\\b"),
            new Fact("your request or record", "\\byour (request|complaint|application|ticket|query|kyc|claim|return|refund|cancellation|documents?|nomination|mandate)\\b"
                    + "[^.!?\\n]{0,70}\\b(has been|is|was) (successfully )?(received|registered|submitted|accepted|rejected|resolved|closed|processed|completed|updated|verified|initiated|under (process|review))\\b"
                    + "|\\b(report|reports|result|results|statement|certificate|contract note|e-?statement)\\b[^.!?\\n]{0,40}\\b(is|are|has been|have been) (now )?(ready|available|sent|generated|published|declared|emailed|dispatched)\\b"
                    + "|\\b(statement|contract note)\\b[^.!?\\n]{0,40}\\b(for|dated)\\b[^.!?\\n]{0,20}" + WHEN
                    + "|\\bunits?\\b[^.!?\\n]{0,40}\\b(allott?ed|redeemed)\\b|\\bmargin (shortfall|call)\\b|\\b(allott?ed|redemption)\\b[^.!?\\n]{0,40}\\b(folio|units?)\\b"),
            new Fact("account security", "\\b(password|mpin|pin)\\b[^.!?\\n]{0,40}\\b(changed|reset|updated|set)\\b|\\bnew (device|log-?in|sign-?in)\\b|\\b(log-?in|sign-?in) (attempt|from|detected|to your)\\b"
                    + "|\\b(logged|signed) in\\b|\\bsuspicious activity\\b|\\bif (this was|it was|this is) not (you|done by you)\\b|\\bif not (you|done by you)\\b"
                    + "|\\byour [^.!?\\n]{0,30}\\b(has been|was|is) (temporarily )?(blocked|unblocked|locked|deactivated|activated|frozen|suspended|disabled|enabled)\\b"),
            new Fact("your plan, usage or supply", "\\b\\d{1,3} ?% of (your )?[^.!?\\n]{0,30}\\b(data|limit|quota)\\b|\\b(data|quota)\\b[^.!?\\n]{0,40}\\b(used|consumed|exhausted)\\b"
                    + "|\\brecharge\\b[^.!?\\n]{0,40}\\b(successful|done|completed|failed)\\b|\\byour [^.!?\\n]{0,40}\\b(plan|pack|validity|policy|subscription|membership)\\b[^.!?\\n]{0,30}\\b(expires?|expired|ends|ended|lapses?|lapsed)\\b[^.!?\\n]{0,15}" + WHEN
                    + "|\\bport(ing|-in)? (request|code)\\b|\\bupc\\b"
                    + "|\\b(power|electricity|water|gas) (supply )?(will be |is |has been )?(off|shut|interrupted|disrupted|suspended|restored|unavailable)\\b|\\b(scheduled|planned) (power )?(outage|shutdown|maintenance)\\b|\\bmeter reading\\b"),
            // General signs that something happened to the reader's own things.
            new Fact("something failed or changed", "\\b(unpaid|bounced?|overdue|unsuccessful|could not be (processed|effected|completed|delivered)|(has |have )?failed|rejected|declined|incorrect (mpin|pin|password|otp))\\b"
                    + "|\\b(is |has been |was |will be )?(cancelled|rescheduled|postponed)\\b|\\brunning late\\b|\\bnow departs\\b|\\bgate changed\\b|\\bno (water|power|electricity) supply\\b|\\breturned (unpaid|to sender)\\b|\\bsuccess(ful)?!"
                    + "|\\b(change|reset|update|activation|registration|payment|login|e-?mandate)\\)? (is )?successful\\b"),
            new Fact("account security", "\\blog-?in alert\\b|\\bnot you\\?|\\byou have accessed\\b|\\battempts? (left|remaining)\\b|\\bmore attempts?\\b"),
            new Fact("a reference number", "\\b(reference|ref|tracking|transaction) (number|no\\.?|id)\\b[^.!?\\n]{0,45}?\\bis:? ?(?=[a-z/-]{0,12}\\d)[a-z0-9/-]{5,}"),
            new Fact("your own identifier", "\\b[a-z]{0,6}x{3,}[a-z0-9#]{0,6}\\d[a-z0-9]*\\b|\\b[a-z]{2,6}x{4,}\\d?[a-z]\\b"),
            new Fact("a balance or statement", "\\b(fund|securities|account|wallet|available|your)\\b[^.!?\\n]{0,20}\\bbal(ance)?\\b[^a-z\\n]{0,6}(is )?(\\d|₹|rs|inr)"
                    + "|\\b(sent|e-?mailed|dispatched) (to|on) your (registered )?(e-?mail|mobile)\\b|\\bon your registered e-?mail\\b"),
            new Fact("a booking or appointment", "\\b(trip|ticket|order|booking|reservation)\\b[^!?\\n]{0,40}\\bis confirmed\\b"
                    + "|\\bappointment\\b[^!?\\n]{0,60}" + WHEN),
            new Fact("your plan, usage or supply", "\\b(plan|pack|validity|policy)\\b[^.!?\\n]{0,20}\\b(expired|expires|expiring)\\b[^.!?\\n]{0,20}(" + WHEN + "|\\bsoon\\b)"),
            new Fact("someone at your door", "\\b(visitor|guest|delivery)\\b[^.!?\\n]{0,40}\\b(at the (main )?gate|waiting at|has (entered|arrived|checked in)|approve entry)\\b"),
    };

    /** Mostly not Latin letters: the rules cannot read it, so it is never judged. */
    private static boolean otherScript(String s) {
        int latin = 0, other = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetter(c)) continue;
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN) latin++;
            else other++;
        }
        return other > latin;
    }

    /** What real fact the text carries, or null if none was found. */
    static String fact(String text) {
        if (text == null) return "nothing to read";
        String s = text.trim();
        if (s.isEmpty()) return "nothing to read";
        if (otherScript(s)) return "not in English letters";
        for (Fact f : FACTS) {
            if (f.in(s)) return f.label;
        }
        return null;
    }
}
