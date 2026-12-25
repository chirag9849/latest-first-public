package app.latestfirst;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What he marked with the "Spam" button, and whether a later message is the same kind: from the
 * same sender, with the same wording (numbers aside) or mostly the same words. It errs on the side
 * of showing. Plain Java (no Android) so it can be tested on the PC.
 */
final class SpamMarks {
    private SpamMarks() {
    }

    /** Only this much of a text is compared: the hidden list keeps no more, and "Not spam" must match it. */
    static final int KEEP_CHARS = 600;

    private static final int MIN_SHARED = 4;
    private static final double MIN_OVERLAP = 0.6;

    static final class Mark {
        final String pkg, title, text;
        /** A chat or text: the title is the sender. Otherwise the app itself is. */
        final boolean bySender;

        Mark(String pkg, String title, String text, boolean bySender) {
            this.pkg = pkg;
            this.title = title;
            this.text = text;
            this.bySender = bySender;
        }
    }

    private static final Set<String> STOP = new HashSet<>(java.util.Arrays.asList(
            "the", "and", "for", "you", "your", "our", "are", "with", "this", "that", "from", "has", "have",
            "was", "will", "can", "not", "but", "all", "now"));

    /** Words that say something happened: a text with one the marked advert lacked is shown. */
    private static final Set<String> OUTCOME = new HashSet<>(java.util.Arrays.asList(
            "successful", "successfully", "confirmed", "activated", "received", "booked", "scheduled",
            "completed", "cancelled", "failed", "declined", "delayed", "expired", "expires", "disbursed",
            "सफल", "सफलतापूर्वक", "విజయవంతంగా"));

    /** A coupon ("use code SAVE50") is not a login code: it has letters in it. */
    private static final Pattern COUPON = Pattern.compile("\\b(use|promo|coupon|apply|with)( the)? code:? *(?=\\S*[a-z])\\S+");
    private static final Pattern CODE_WORD = Pattern.compile(
            "code|\\botp\\b|\\bpin\\b|verify|verification|log[- ]?in|sign[- ]?in|कोड|ओटीपी|కోడ్|ఓటీపీ|ఓటిపి");
    private static final Pattern CODE_NUMBER = Pattern.compile("(?<![\\d.,₹])(\\d{4,8}|\\d{3}[- ]\\d{3})(?![\\d%]|[.,]\\d)");

    /** One sender, whatever prefix and -P/-S/-T ending an Indian SMS header came with. */
    static String sender(String title) {
        String t = title == null ? "" : title.trim();
        if (SpamRules.isSmsHeader(t)) return "sms:" + t.split("-")[1];
        return t.toLowerCase(Locale.ROOT);
    }

    /** Null if a mark may be learned from this text (and match it), else why not. */
    static String whyNotLearn(boolean bySender, String title, String text) {
        String t = title == null ? "" : title.trim();
        String x = text == null ? "" : text;
        if (SpamRules.isSmsHeader(t) && t.endsWith("-G")) return "it is a government message";
        String rest = COUPON.matcher((t + "\n" + x).toLowerCase(Locale.ROOT)).replaceAll(" ");
        if (SpamRules.guarded(t, x) || (CODE_WORD.matcher(rest).find() && CODE_NUMBER.matcher(rest).find())) {
            return "it looks like a code, a payment or a booking";
        }
        boolean words = false;
        for (String w : tokens(content(bySender, t, x))) if (!w.equals("#")) words = true;
        if (!words || (bySender && SpamRules.wordless(x))) return "there are no words to compare";
        return null;
    }

    /** Whether this message is the same kind as the marked one. */
    static boolean matches(Mark m, String pkg, boolean bySender, String title, String text) {
        if (!m.pkg.equals(pkg)) return false;
        boolean one = bySender || m.bySender;
        if (one && !sender(m.title).equals(sender(title))) return false;
        if (whyNotLearn(one, title, text) != null) return false;
        String a = content(one, m.title, m.text), b = content(one, title, text);
        // An app's mark on something with no news in it never takes news with it.
        if (!one && SpamRules.noNews(m.title, cut(m.text)) && !SpamRules.noNews(title, cut(text))) return false;
        if (tokens(a).equals(tokens(b))) return true;
        Set<String> x = words(a), y = words(b);
        for (String w : y) if (OUTCOME.contains(w) && !x.contains(w)) return false;
        Set<String> shared = new HashSet<>(x);
        shared.retainAll(y);
        int union = x.size() + y.size() - shared.size();
        return shared.size() >= MIN_SHARED && shared.size() >= MIN_OVERLAP * union;
    }

    /** Several new messages at once go only if every one of them matches some mark. */
    static boolean all(List<Mark> marks, String pkg, boolean bySender, String title, List<String> texts) {
        for (String text : texts) {
            boolean one = false;
            for (Mark m : marks) {
                if (matches(m, pkg, bySender, title, text)) {
                    one = true;
                    break;
                }
            }
            if (!one) return false;
        }
        return !texts.isEmpty();
    }

    private static String cut(String s) {
        return s == null ? "" : s.substring(0, Cut.end(s, KEEP_CHARS));
    }

    /** What gets compared: for a sender the text alone, for an app its title too. */
    private static String content(boolean bySender, String title, String text) {
        return bySender || title == null ? cut(text) : title + "\n" + cut(text);
    }

    /**
     * The words in order, with "#" for a number. Vowel signs stay in their words (SpamRules.template
     * drops them, which makes different Hindi or Telugu words look alike). Plain character checks:
     * the phone's regex engine differs from the PC's.
     */
    private static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        String low = s.toLowerCase(Locale.ROOT) + " ";
        for (int i = 0; i < low.length(); ) {
            int c = low.codePointAt(i);
            i += Character.charCount(c);
            int type = Character.getType(c);
            if (type == Character.FORMAT) continue; // joiners inside Indian words
            boolean sign = type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK;
            if (Character.isLetter(c) || (sign && word.length() > 0)) {
                word.appendCodePoint(c);
                continue;
            }
            if (word.length() > 0) out.add(word.toString());
            word.setLength(0);
            if (Character.isDigit(c) && (out.isEmpty() || !out.get(out.size() - 1).equals("#"))) out.add("#");
        }
        return out;
    }

    private static Set<String> words(String s) {
        Set<String> out = new HashSet<>();
        for (String w : tokens(s)) if (w.codePointCount(0, w.length()) >= 3 && !STOP.contains(w)) out.add(w);
        return out;
    }
}
