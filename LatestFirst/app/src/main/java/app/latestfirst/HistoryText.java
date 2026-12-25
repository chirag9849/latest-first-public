package app.latestfirst;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The plain Java parts of the history (no Android), so they can be checked on the PC. */
final class HistoryText {
    private static final int MAX_WORDS = 20;
    /** How far from the words that announce a code its number may be. */
    private static final int NEAR = 120;

    /** 4 to 8 digits, or "123 456" / "123-456" ("G-123456" too). Not part of a longer number, an amount or a decimal. */
    private static final Pattern NUMBER = p("(?<![0-9])(?<![0-9][.,])(?<!\\b(?:rs|inr)[. ]{0,2})(?<![₹$][ ]?)"
            + "(?:[0-9]{3}[ -][0-9]{3}|[0-9]{4,8})(?![0-9]|[.,][0-9])");

    /** "Codes" anyone may know: taken out first, so "your pin code is 560076" stays an address. */
    private static final Pattern PUBLIC_CODE = p("\\b(?:pin|postal|zip|area|std|isd|country|promo|coupon|discount|offer"
            + "|voucher|referral|invite|error|status|course|product|item|employee|source|branch|ifsc|qr|bar|dress)[- ]?codes?\\b");

    private static final Pattern CODE_WORDS = p("\\botps?(?![a-z])"
            + "|one[- ]?time[- ]?(?:password|passcode|pass code|pin|code)"
            + "|\\b(?:verification|verify|security|log[- ]?in|sign[- ]?in|authentication|auth|confirmation|access"
            + "|activation|reset|2fa)[- ]?(?:code|pin)\\b"
            + "|\\bpass ?code\\b|\\bm-?pin\\b|\\btemporary password\\b|\\byour (?:[\\w-]+ ){0,2}pin is\\b"
            + "|\\bcode\\s*(?:is\\b|:)"
            + "|\\bis (?:your|the) (?:[\\w-]+ ){0,3}code\\b"
            + "|\\b(?:enter|use) (?:this |the )?code:? ?(?=[0-9])"
            + "|\\bcode\\b[^\\n]{0,30}\\bto (?:verify|log[- ]?in|sign[- ]?in)"
            + "|\\b(?:do not|don['’]?t|never) share (?:this |the |your )?(?:[\\w-]+ )?code\\b"
            // Hinglish and Hindi
            + "|\\bcode\\b[^\\n]{0,20}\\bkisi (?:ko|se)\\b|\\b(?:aapka|apka) (?:[\\w-]+ )?code\\b"
            + "|ओटीपी|वन[- ]?टाइम|सत्यापन कोड|वेरिफिकेशन कोड|सुरक्षा कोड|लॉगिन कोड|पासकोड|कोड किसी");

    private HistoryText() {
    }

    private static Pattern p(String re) {
        return Pattern.compile(re, Pattern.CASE_INSENSITIVE);
    }

    /** The words of a search; every one of them has to match. */
    static List<String> words(String query) {
        List<String> out = new ArrayList<>();
        if (query == null) return out;
        for (String w : query.split("\\s+")) if (!w.isEmpty() && out.size() < MAX_WORDS) out.add(w);
        return out;
    }

    /** A "contains" pattern for LIKE ... ESCAPE '\', in which a typed % or _ is just that character. */
    static String like(String word) {
        return "%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    /** A one-time or login code: such a text is never kept. */
    static boolean looksLikeCode(String text) {
        if (text == null) return false;
        String t = PUBLIC_CODE.matcher(text).replaceAll(" ");
        Matcher words = CODE_WORDS.matcher(t);
        while (words.find()) {
            Matcher number = NUMBER.matcher(t);
            number.region(Math.max(0, words.start() - NEAR), Math.min(t.length(), words.end() + NEAR));
            number.useTransparentBounds(true); // so a number cut by the window is not taken for a code
            if (number.find()) return true;
        }
        return false;
    }
}
