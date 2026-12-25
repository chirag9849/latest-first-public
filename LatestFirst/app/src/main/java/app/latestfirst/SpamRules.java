package app.latestfirst;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Decides whether a notification is spam: an app selling its subscription or another product,
 * a business promo on WhatsApp, a promotional or scam SMS. Plain Java (no Android) so it can be
 * tested on the PC. Errs on the side of showing: a notification is only skipped when several
 * selling cues add up, and never when it looks like a real transaction, a code or a person.
 */
final class SpamRules {
    /** PUBLISHER: Moneycontrol and ET, where a notification with no news in it is spam too. */
    enum Kind { APP, PUBLISHER, CHAT, SMS, NEVER }

    static final class Verdict {
        final int score;
        final String reason;   // null = show it
        Verdict(int score, String reason) { this.score = score; this.reason = reason; }
    }

    /** Skip an app notification at this score. */
    static final int APP_LIMIT = 4;
    /** A chat from someone with a name (saved contact or business): needs far more. */
    static final int NAMED_CHAT_LIMIT = 6;
    /** A chat or SMS from a bare phone number. */
    static final int UNKNOWN_LIMIT = 4;

    private static Pattern p(String re) {
        return Pattern.compile(re, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static final class Cue {
        final Pattern re; final int w; final String label;
        Cue(String re, int w, String label) { this.re = p(re); this.w = w; this.label = label; }
    }

    /** Real things that must always show, whatever else the text says. */
    private static final Pattern GUARD = p("\\b(otp|one[- ]time (password|pin)|verification code|security code|passcode"
            + "|debited|credited|deducted|withdrawn|spent (rs|inr|₹)|txn|transaction (of|id|alert|successful|failed)"
            + "|a/c (no|x+|\\*)|upi (ref|txn|id)|refund(ed| of| initiated| processed)"
            + "|order (has been|is|was) |out for delivery|delivered|shipped|dispatched|arriving (today|tomorrow|by|in|at|now)|your (driver|ride|cab|captain|rider|delivery partner)"
            + "|pnr|booking (id|ref|confirmed|is confirmed)|e-?ticket|boarding pass|check-?in (is )?open"
            + "|emi (of|due|is due)|payment (of|due|received|failed|successful)|bill (of|is due|generated|amount)"
            + "|password|log-?in (attempt|from|detected)|new (device|login|sign-?in)|security alert|suspicious activity"
            + "|interview|shortlist|offer letter|appointment|meeting (at|today|tomorrow|in)|class (at|today|cancelled)|auto[- ]?renews on|will be charged to your"
            + "|folio (no|number)|(sip|instal+ment)\\b[^\\n]{0,80}\\bis due)\\b");

    /**
     * Marks of a business advertisement that a person does not write. One is enough for a text
     * or chat from a business, even from a sender already on a card. All taken from real misses.
     */
    private static final Cue[] ADVERT = {
            // The risk line alone is on every statement too: it needs pitch words and no service words.
            new Cue("\\A(?=[\\s\\S]*mutual fund investments? (are |is )?subject to market risks?)"
                    + "(?![\\s\\S]*\\b(allott?ed|processed|redemption|statement|folio)\\b)"
                    + "(?=[\\s\\S]*(start investing|invest now|\\bcagr\\b|\\bintroducing\\b|\\bnfo\\b|new fund offer))", 1, "fund advert"),
            new Cue("\\A(?=[\\s\\S]*lifetime[- ]free\\b[^.!?\\n]{0,40}\\bcredit ?card)"
                    + "(?=[\\s\\S]*(unlock free|unlimited benefits|apply now))", 1, "card advert"),
            new Cue("relationship\\s+manager\\s+tried\\s+reaching\\s+you\\s+earlier\\s+but\\s+couldn['’]?t\\s+connect\\."
                    + "\\s+you\\s+may\\s+reach\\s+us", 1, "sales follow-up"),
            // Jio's own promos in Telugu: best prices, more from every recharge, free games, feedback
            // requests. Never a complaint, an ending plan or data used.
            new Cue("\\A[a-z]{2}-jio[a-z]*-s\\n(?![\\s\\S]*(ఫిర్యాదు|ముగు|\\d ?%))[\\s\\S]*"
                    + "(అత్యుత్తమ ధరల|మరింత ప్రయోజనం పొందండి|ఆటలను ఆడండి|మీ అభిప్రాయం మాకు విలువైనది|అనుభవాన్ని మరింత మెరుగ్గా)", 1, "telecom promo"),
    };

    /** What an app puts where a picture or file was: it says nothing either way. */
    private static final Pattern PLACEHOLDER = p("^[^\\p{L}\\p{N}]*((image|photo|video|gif|sticker|audio|document|voice message)[^\\p{L}\\p{N}]*)?$");

    /** Selling: each different cue adds its weight. */
    private static final Cue[] PROMO = {
            new Cue("(?<!\\d)\\d+ ?% ?off|flat \\d+ ?%|up ?to (?<!\\d)\\d+ ?% ", 2, "% off"),
            new Cue("flat (₹|rs\\.? ?|inr ?)\\d", 2, "flat ₹"),
            new Cue("\\bdiscount(s|ed)?\\b", 2, "discount"),
            new Cue("coupon|promo ?code|use code|apply code|voucher", 2, "coupon"),
            new Cue("cashback|cash back", 2, "cashback"),
            new Cue("free trial|\\btrial (pack|period|offer)|try (it )?free|free for (you|(?<!\\d)\\d+ (days|months))", 2, "free trial"),
            new Cue("(only|just|@|at|for) ?(₹|rs\\.? ?|inr ?)\\d", 1, "price"),
            new Cue("save (₹|rs|inr|(?<!\\d)\\d+ ?%|big|more)", 2, "save"),
            new Cue("offer (ends|expires|valid|closes)|ends (tonight|today|soon|in \\d)|ending soon|last (chance|day|few hours)"
                    + "|\\bhurry\\b|limited[- ](time|period|offer|seats|slots)|don'?t miss|dont miss|missing out|before it'?s gone", 2, "urgency"),
            new Cue("upgrade (now|to|today|your)", 2, "upgrade"),
            new Cue("renew (now|today|your)|(plan|membership|subscription) (expires|expired|ending|is ending)", 2, "renew"),
            new Cue("unlock (premium|pro|prime|exclusive|all|full|unlimited|access)", 2, "unlock"),
            new Cue("exclusive (offer|deal|access|discount|benefits?)|special (offer|price|deal)", 2, "special offer"),
            new Cue("\\bmembership\\b", 2, "membership"),
            new Cue("subscribe (now|today|to|at|for|and)|subscribe!|subscription (plan|offer|at|for just)", 2, "subscribe"),
            new Cue("tap to claim|claim (your|now|it|the)|waiting for you|is waiting for you|you'?ve been selected", 2, "claim"),
            new Cue("you deserve|the raise you|treat yourself", 2, "you deserve"),
            new Cue("lowest price|best price|prices? slashed", 2, "price drop"),
            new Cue("(black friday|cyber monday|big billion|great indian|mega|end of season|flash|festive|diwali|new year|clearance) (sale|deal|offer|bonanza)"
                    + "|sale (is )?(live|starts|ends|now on)", 2, "sale"),
            new Cue("shop now|buy now|order now|book now|install now|download (the app )?now|grab (it|now|yours|the deal)|get it now", 2, "buy now"),
            new Cue("free (\\S+ ){0,3}(masterclass|workshop|webinar|session|course|training|demat|delivery|shipping|gift|access)", 3, "free event"),
            new Cue("join (our|the|this) (free )?(masterclass|webinar|workshop|session|course|community)|register (now|today|for free)", 2, "join"),
            new Cue("explore .{0,40}with (moneycontrol|mc|et money|etmoney|us)|with moneycontrol\\b", 2, "cross-sell"),
            new Cue("invest(ing)? (in gold|in digital|journey|today|now|with)|digital gold|start (your )?(sip|investing|trading)"
                    + "|open (a |your )?(free )?(demat|trading) account", 2, "invest pitch"),
            new Cue("(check|see|know) how much you (could|can) (get|save|earn|borrow)", 2, "how much you could get"),
            new Cue("loan against|against your (mutual fund|shares|portfolio|gold)|instant (loan|credit|cash)|pre-?approved|credit limit", 2, "loan pitch"),
            new Cue("your time to|it'?s time to (invest|upgrade|start|grow|switch)", 2, "nudge"),
            new Cue("moneycontrol pro|\\bmc ?pro\\b|super ?pro\\b|et ?prime\\b|etprime|times prime|linkedin premium|spotify premium"
                    + "|youtube premium|chatgpt (plus|pro)|\\bgo premium|try premium|get premium|premium (plan|member(?!ship)|for)"
                    // news talks about a "premium membership tier": only one sold to the reader counts here
                    + "|\\b(join|buy|our)( the| a| an| our)? premium membership", 3, "paid plan"),
            new Cue("\\bpro\\b(?![- ]?(rata|bono|tem|russian|palestin|israel|government|democracy|business|growth|active))", 1, "pro"),
            new Cue("\\bprime\\b(?! (minister|time|location|property|focus|video:?))", 1, "prime"),
            new Cue("\\bpremium\\b", 1, "premium"),
            new Cue("🎁|🔥🔥|💰|🤑|⏰", 1, "emoji"),
    };

    /** Paid-section teasers: the title itself names the paid product (e.g. Moneycontrol "Pro Opinion"). */
    private static final Pattern PAID_TITLE = p("^\\s*(mc |moneycontrol )?(pro|super pro)( opinion| pick| picks| exclusive| insight| research| idea| ideas)?\\.?\\s*$"
            + "|^\\s*(et prime|etprime|prime exclusive)\\b");

    /** News words: an article about offers, IPOs and deals is not an offer. */
    private static final Cue[] NEWS = {
            new Cue("\\bipo\\b|\\bofs\\b|offer for sale|open offer|\\bgmp\\b|times subscribed|subscribed \\d|fully subscribed|oversubscribed", 2, "ipo"),
            new Cue("\\b(sensex|nifty|nasdaq|dow|s&p|bse|nse)\\b", 2, "index"),
            new Cue("\\bcrore\\b|\\bbillion\\b|\\bmillion\\b|\\btrillion\\b", 1, "big number"),
            new Cue("\\bq[1-4]\\b|quarter|results|earnings|net profit|revenue", 2, "results"),
            new Cue("acqui(re|res|red|sition)|stake|merger|deal (with|worth|for)|buyout", 2, "deal news"),
            new Cue("\\b(rbi|sebi(?![- ]?reg(\\.|istered| ))|fed|ecb|govt|government|minister|court|tariffs?|parliament|ministry|regulator|central bank|watchdog|irdai|npci|epfo|cabinet)\\b", 2, "policy"),
            new Cue("\\b(hikes?|raises?|cuts?|slashes?)\\b[^.!?\\n]{0,40}\\b(prices?|tariffs?|fees?)\\b", 2, "price change news"),
            new Cue("rate (cut|hike)|inflation|\\bgdp\\b|recession", 2, "macro"),
            new Cue("\\bsays\\b|\\breports?\\b|sources|according to|live updates", 1, "reporting"),
            new Cue("\\blaunch(ed|es)\\b|\\bunveil|\\bannounce[sd]?\\b", 1, "launch news"),
    };

    /** Start of the title, of the text, or of a sentence in them. */
    private static final String START = "(^|\\n|[.!?✅] )(?:(?!\\n|[.!?✅] )\\W)*";

    /** Something a pitch hands you ("claim your approved cash offer"). */
    private static final String OFFER = "(offers?|discounts?|rewards?|cashback|gift|voucher|coupons?|bonus|freebie|deals?)\\b";

    /**
     * Moneycontrol and ET only: things with nothing to read in them (a nudge to check your
     * portfolio or some data, an offer, a class, an unnamed trade tip). Any one is enough, unless
     * the notification carries news of its own. Each must read as a pitch or a nudge aimed at the
     * reader: a single word such as "claim", "webinar" or "annual fee" is common in real headlines.
     */
    private static final Cue[] BAIT = {
            // the sentence ends at the data word: nothing is said about it
            new Cue(START + "(check|see|view|track)( out)?\\b(?:(?!\\b(how|why|if|whether)\\b)[^.!?:\\n]){0,30}?\\b(fii|dii|portfolio|credit score)\\b"
                    + "([ /,]+(and |& )?(fii|dii)\\b)?( (data|activity|score|health|figures|numbers))?( for)?( today| now)?(?= *($|\\n|[^a-z0-9 :,'’]))", 1, "check some data"),
            new Cue("how (healthy|strong|good|safe|risky|diversified) is your (own |current )?(portfolio|investments?|finances|financial health)\\b(?=( right now| today)? *($|\\n|[?!.]))"
                    + "|(portfolio|financial) health[- ]?check", 1, "portfolio check"),
            new Cue(START + "(claim|redeem|activate|grab|avail)\\b( [^ .!?:\\n]+){0,3}? " + OFFER
                    + "|\\b(claim|redeem|activate|grab|avail) (your|this|these) ([^ .!?:\\n]+ ){0,3}?" + OFFER
                    + "|(tap|click)( here)? to claim", 1, "claim"),
            new Cue("(congrats|congratulations)\\b[^\\n]{0,20}\\b(eligible|pre-?approved|selected|qualified)"
                    + "|you(['’]re| are|['’]ve been| have been) (now )?pre-?approved"
                    + "|you(['’]re| are| have been) (now )?(eligible|selected|qualified) for ([^ .!?\\n]+ ){0,4}?(offer|loan|credit card|credit limit|discount|cashback|reward|upgrade)s?\\b"
                    + "|\\b(offers?|rewards?|bonus|discounts?|cashback|deals?)\\b[^.!?\\n]{0,30}\\b(waiting for you|just for you)", 1, "you're eligible"),
            new Cue("(pre-?)?approved (cash|loan|credit)( [a-z]+)? offer|your ([a-z]+ ){0,2}(cash|loan) offer"
                    + "|(get|avail|apply for|unlock) (an? )?instant (cash|loan|funds)|instant (cash|loan|funds) (@|at |starting|in (minutes|seconds|\\d))"
                    + "|need extra (funds|cash|money)\\b|access the funds you need"
                    + "|(access|get|raise|unlock) (the |some )?(funds|cash|money) without (interrupting|breaking|selling|redeeming|touching)"
                    + "|this isn['’]?t a loan|(get|avail|apply for) (an? )?(instant )?loan against your"
                    + "|(get|borrow|raise|unlock)\\b[^.!?\\n]{0,25} against your (mutual fund|shares|portfolio|investments)", 1, "loan pitch"),
            new Cue("your (perfect|best|ideal|right) (credit )?card\\b|(perfect|best|ideal|right) credit card (is here|for you|awaits)"
                    + "|(=|\\+) *more rewards|(get|earn|unlock|enjoy) (up ?to )?(more|(?<!\\d)\\d+x) rewards|(?<!\\d)\\d+x rewards\\b[^.!?\\n]{0,30}(waiting|for you|await)"
                    + "|rewards your (lifestyle|spends?|spending)\\b|start earning ([a-z]*coins|rewards|points|cashback)", 1, "card or rewards pitch"),
            new Cue("\\b(free|our) ([^ .!?\\n]+ ){0,3}?(master ?class|webinar|workshop)"
                    + "|\\b(join|register|enrol|enroll|sign up)\\b[^.!?\\n]{0,40}\\b(master ?class|webinar|workshop)"
                    + "|(master ?class|webinar|workshop)\\b[^.!?\\n]{0,20}\\bfor free\\b"
                    + "|\\b(learn|master)( the)?( stock)? (markets?|trading|investing)\\b[^\\n]{0,40}\\b(free|zero experience|basics|step[- ]by[- ]step|master ?class)"
                    + "|no finance background|ask the expert is live", 1, "class pitch"),
            // a children's course: "others have started, has yours?", or "Join students ..." to live classes
            new Cue("\\d\\+? (students|kids|children|teens|learners) (have )?(already )?(started|begun) learning\\b"
                    + "[^.!?\\n]{0,40}[.!\\n] *has (yours|your (child|kid|teen|son|daughter))"
                    + "( (started|begun|joined|enrolled|signed up))?( yet)? *\\?"
                    + "|" + START + "join ([\\d,]+\\+? )?(students|kids|children|teens|learners) from [\\d,]+\\+? schools\\b"
                    + "[^\\n]{0,160}\\blive\\b[^.!?\\n]{0,30}\\b(sessions|classes)\\b", 1, "course pitch"),
            new Cue("(click|tap) to unlock|unlock now|view trade\\b|(make the most of|check out) (this|the) trade setup|(two|three|2|3) trades for today"
                    + "|(equity|technical|trading) call (just )?(dropped|is live|alert)|pro (equity|technical|trading) call"
                    + "|(?<!\\d)\\d+\\+? chart patterns|(^|\\n)chart patterns?\\n|(channel|pattern|wedge|triangle|flag) formed!|pattern details", 1, "unnamed trade tip"),
            new Cue("buy digital (gold|silver)\\b[^.!?\\n]{0,40}\\b((on|with) (moneycontrol|mc|et money)\\b|in a few taps)"
                    + "|(explore|invest in) (24k )?digital gold( with| on)\\b|(diwali|festive|sale|our|your) deal is (almost|nearly) (done|over)"
                    + "|get \\d\\+\\d (months?|years?)", 1, "product pitch"),
            new Cue("your (daily )?(news)?paper\\b[^.!?\\n]{0,40}(pdf|available|ready)|(^|\\n)et e-?paper\\n|(today['’]?s|your)( et)? e-?paper"
                    + "|(read|download|get)( the| your| today['’]?s)?( et)? e-?paper", 1, "e-paper promo"),
            new Cue("\\b(cash|loans?) on (your )?(mfs?|mutual funds?) (is|are) now available at (a )?flat \\d", 1, "loan pitch"),
            new Cue(START + "trade closed (with|at) [\\d.]+ ?% profit by [^.\\n]{2,40}\\. check now", 1, "trade tip boast"),
            new Cue("get ready for the day ahead\\W*(track|check) (the )?(opening|pre-?market) cues", 1, "pre-market nudge"),
    };

    /** An alert you set yourself always shows. */
    private static final Pattern OWN_ALERT = p("price alert|your alert|in your watchlist"
            + "|your (target|stop[- ]?loss)\\b[^.!?\\n]{0,40}\\b(reached|hit|triggered)");

    /** Scam and junk patterns seen in WhatsApp and SMS from strangers. */
    private static final Cue[] SCAM = {
            new Cue("part[- ]time (job|work)|work from home|wfh (job|work)|home based (job|work)", 3, "job scam"),
            new Cue("daily (income|earning|payout|profit)|earn (₹|rs|inr|up ?to|\\d|daily|money|from home|extra)|per day (income|earning|salary)|(?<!\\d)\\d+ ?(/-)? ?per day", 3, "earn"),
            new Cue("guaranteed (returns?|profit|income)|double (your|the) (money|investment)|(?<!\\d)\\d+ ?% (daily|weekly|monthly) (returns?|profit)", 3, "returns"),
            new Cue("investment (plan|scheme|opportunity|group)|crypto|bitcoin|usdt|forex|trading (tips|signals|group|call)|stock tips|sure ?shot", 2, "trading"),
            new Cue("task (based|job)|like (videos|youtube|posts) (and|&) earn|rating (job|task)|review (job|task)|simple tasks?", 3, "task scam"),
            new Cue("(join|add) (our|my|this|the) (group|channel|telegram|whatsapp)|t\\.me/|telegram", 2, "join group"),
            new Cue("bit\\.ly|tinyurl|cutt\\.ly|rb\\.gy|wa\\.me/|is\\.gd", 2, "short link"),
            new Cue("(loan|credit card) (approved|sanctioned|offer|limit)|instant loan|pre-?approved|low interest", 2, "loan"),
            new Cue("kyc (update|expir|pending|suspend|block)|(account|card|sim|number|wallet) (will be |has been |is )?(blocked|suspended|deactivated|frozen|closed)"
                    + "|electricity .{0,40}(disconnect|cut)|update your (pan|kyc|aadhaar)", 3, "threat"),
            new Cue("click (here|the link|below|on the link)|tap the link|visit the link", 1, "click"),
            new Cue("lottery|lucky (draw|winner|customer)|you (have )?won|\\bwinner\\b|congratulations|prize|jackpot", 3, "prize"),
            new Cue("dear (customer|user|sir/madam|member)", 1, "dear customer"),
    };

    private static final Pattern URL = p("https?://|www\\.|\\b[a-z0-9-]+\\.(com|in|xyz|top|link|site|online|app)/");
    /** Indian SMS headers end in -P (promotional), -S (service), -T (transactional), -G (government). */
    private static final Pattern SMS_HEADER = Pattern.compile("^[A-Z]{2}-[A-Z0-9]{2,9}(-[PSTG])?$");
    private static final Pattern SMS_PROMO_HEADER = Pattern.compile("^[A-Z]{2}-[A-Z0-9]{2,9}-P$");
    private static final Pattern PHONE = Pattern.compile("^[+\\d][\\d\\s\\-()]{6,}$");

    /** An app's own notification (not a chat or an SMS). */
    static boolean isApp(Kind kind) {
        return kind == Kind.APP || kind == Kind.PUBLISHER;
    }

    /** Which app rules a package gets: Moneycontrol and ET have the stricter ones. */
    static Kind appKind(String pkg) {
        return "com.divum.MoneyControl".equals(pkg) || "com.et.reader.activities".equals(pkg) ? Kind.PUBLISHER : Kind.APP;
    }

    static boolean isPhoneNumber(String title) {
        return title != null && PHONE.matcher(title.trim()).matches();
    }

    static boolean isSmsHeader(String title) {
        return title != null && SMS_HEADER.matcher(title.trim()).matches();
    }

    /**
     * @param title   app title, or for chats the chat name / sender
     * @param text    the message text (for chats: the other person's recent messages)
     * @param group   group chat (never skipped)
     * @param replied you have written in this chat (never skipped)
     */
    static Verdict judge(Kind kind, String title, String text, boolean group, boolean replied) {
        if (kind == Kind.NEVER) return new Verdict(0, null);
        String t = title == null ? "" : title.trim();
        String x = text == null ? "" : text;
        String all = (t + "\n" + x).toLowerCase(Locale.ROOT);

        if (kind == Kind.SMS && SMS_PROMO_HEADER.matcher(t).matches()) return new Verdict(10, "promotional SMS (" + t + ")");
        if (GUARD.matcher(all).find()) return new Verdict(0, null);
        boolean app = isApp(kind);
        if (!app && (group || replied)) return new Verdict(0, null);
        // Not scored: banks, orders and bills use these. Promos sent as "-S" are caught only by ADVERT.
        if (kind == Kind.SMS && t.matches("^[A-Z]{2}-[A-Z0-9]{2,9}-[STG]$")) return new Verdict(0, null);

        List<String> hits = new ArrayList<>();
        int score = 0;
        for (Cue c : PROMO) if (c.re.matcher(all).find()) { score += c.w; hits.add(c.label); }
        // The title is the paid product itself ("Pro Opinion"): a teaser for the paid section.
        if (app && PAID_TITLE.matcher(t).find()) return new Verdict(10, "promo: paid section (" + t + ")");
        int news = 0;
        for (Cue c : NEWS) if (c.re.matcher(all).find()) news += c.w;
        if (kind == Kind.PUBLISHER && news < 2 && !OWN_ALERT.matcher(all).find()) {
            for (Cue c : BAIT) if (c.re.matcher(all).find()) return new Verdict(10, "no news in it: " + c.label);
        }
        score -= Math.min(news, 4);

        // A bare phone number is a stranger. A business SMS header (VK-JIOINF) is a registered
        // company: treated like a named sender (needs a much higher score).
        boolean stranger = !app && isPhoneNumber(t);
        if (!app) {
            int scam = 0;
            for (Cue c : SCAM) if (c.re.matcher(all).find()) { scam += c.w; hits.add(c.label); }
            if (stranger) {
                score += scam + 1;
                if (URL.matcher(all).find()) score += 1;
            } else {
                score += scam / 2;
            }
        }
        int limit = app ? APP_LIMIT : stranger ? UNKNOWN_LIMIT : NAMED_CHAT_LIMIT;
        String what = app ? "promo" : stranger ? "spam from unknown sender" : "business promo";
        if (score >= limit) return new Verdict(score, what + ": " + String.join(", ", hits));
        return new Verdict(Math.max(score, 0), null);
    }

    /**
     * Which messages of a notification to judge. An app sends a hidden message again, as history,
     * with the next one, which must be judged without it. If all that is new is pictures, which
     * say nothing, they are all judged together. Empty: every one was hidden before.
     */
    static List<String> unhidden(List<String> messages, List<Boolean> hidden) {
        List<String> rest = new ArrayList<>();
        boolean words = false;
        for (int i = 0; i < messages.size(); i++) {
            if (hidden.get(i)) continue;
            rest.add(messages.get(i));
            if (!PLACEHOLDER.matcher(messages.get(i).trim()).matches()) words = true;
        }
        return words || rest.isEmpty() ? rest : messages;
    }

    private static boolean isGovernmentSms(String t) {
        return t.endsWith("-G") && SMS_HEADER.matcher(t).matches();
    }

    /** Why every new message here is an advertisement, or null if any of them might not be. */
    static String advert(Kind kind, String title, List<String> messages, boolean group, boolean replied) {
        if (isApp(kind) || kind == Kind.NEVER || group || replied) return null;
        String t = title == null ? "" : title.trim();
        if (kind == Kind.SMS && isGovernmentSms(t)) return null;
        String why = null;
        for (String m : messages) {
            if (PLACEHOLDER.matcher(m.trim()).matches()) continue;
            String all = (t + "\n" + m).toLowerCase(Locale.ROOT);
            if (GUARD.matcher(all).find()) return null;
            String hit = null;
            for (Cue c : ADVERT) if (c.re.matcher(all).find()) { hit = c.label; break; }
            if (hit == null) return null;
            why = hit;
        }
        return why == null ? null : "advert: " + why;
    }

    /**
     * A chat or text message. A sender you are already being shown is only hidden when everything
     * new from them is an advertisement (or it is a promotional "-P" text).
     *
     * @param messages the other side's messages; only the new ones when {@code onCard}
     */
    static Verdict judgeChat(Kind kind, String title, List<String> messages, boolean group, boolean replied, boolean onCard) {
        Verdict v = new Verdict(0, null);
        String t = title == null ? "" : title.trim();
        if (!onCard || (kind == Kind.SMS && SMS_PROMO_HEADER.matcher(t).matches())) {
            v = judge(kind, title, String.join("\n", messages).trim(), group, replied);
            if (v.reason != null) return v;
        }
        String ad = advert(kind, title, messages, group, replied);
        return ad != null ? new Verdict(10, ad) : v;
    }

    /** A code, money moved, a booking, something due...: for {@link SpamMarks}, which never hides one. */
    static boolean guarded(String title, String text) {
        return GUARD.matcher((title + "\n" + text).toLowerCase(Locale.ROOT)).find();
    }

    /** A picture, a file or only emoji: nothing to compare. */
    static boolean wordless(String text) {
        return PLACEHOLDER.matcher(text.trim()).matches();
    }

    /** No news words and not an alert you set yourself (Moneycontrol / ET repeat trial). */
    static boolean noNews(String title, String text) {
        String all = ((title == null ? "" : title) + "\n" + (text == null ? "" : text)).toLowerCase(Locale.ROOT);
        int news = 0;
        for (Cue c : NEWS) if (c.re.matcher(all).find()) news += c.w;
        return news < 2 && !OWN_ALERT.matcher(all).find();
    }

    /** Same message with different numbers ("₹1 for 30 days" / "₹49 for 3 months") = same template. */
    static String template(String title, String text) {
        String s = ((title == null ? "" : title) + " " + (text == null ? "" : text)).toLowerCase(Locale.ROOT);
        s = s.replaceAll("(?<!\\d)\\d+([.,]\\d+)*", "#").replaceAll("[^\\p{L}#]+", " ").trim().replaceAll(" +", " ");
        return s.length() > 160 ? s.substring(0, 160) : s;
    }
}
