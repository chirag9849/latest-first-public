package app.latestfirst;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Marks made with the "Spam" button: rewordings of a marked advert should go, genuine messages
 * from the same sender must stay. Every name, number and text here is invented.
 */
public class SpamMarksTest {
    private static final String WA = "com.whatsapp", SMS = "com.google.android.apps.messaging";
    private static final String MC = "com.divum.MoneyControl", ET = "com.et.reader.activities";

    /** One marked advert, rewordings that should match it, and genuine messages from the same sender. */
    private static final class Case {
        final String pkg, title;
        final boolean bySender;
        String markedTitle, marked;
        final List<String[]> rewordings = new ArrayList<>();
        final List<String[]> genuine = new ArrayList<>();

        /** A chat or text sender. */
        static Case chat(String pkg, String sender, String marked) {
            Case c = new Case(pkg, sender, true);
            c.markedTitle = sender;
            c.marked = marked;
            return c;
        }

        /** An app's own notification: each text has its own title. */
        static Case app(String pkg, String title, String marked) {
            Case c = new Case(pkg, title, false);
            c.markedTitle = title;
            c.marked = marked;
            return c;
        }

        private Case(String pkg, String title, boolean bySender) {
            this.pkg = pkg;
            this.title = title;
            this.bySender = bySender;
        }

        Case again(String... texts) {
            for (String t : texts) rewordings.add(new String[]{title, t});
            return this;
        }

        Case againAs(String newTitle, String text) {
            rewordings.add(new String[]{newTitle, text});
            return this;
        }

        Case keep(String... texts) {
            for (String t : texts) genuine.add(new String[]{title, t});
            return this;
        }

        Case keepAs(String newTitle, String text) {
            genuine.add(new String[]{newTitle, text});
            return this;
        }

        SpamMarks.Mark mark() {
            return new SpamMarks.Mark(pkg, markedTitle, marked, bySender);
        }
    }

    private static List<Case> cases() {
        return Arrays.asList(
                Case.app(MC, "Market data", "Check the FII and DII data for today")
                        .again("Check the FII and DII data for 12 May", "Check today's FII and DII data now")
                        .againAs("Market data", "See the FII and DII data for today")
                        .keepAs("Market data", "FII sold shares worth Rs 2,310 crore, DII data shows buying of Rs 1,875 crore today")
                        .keepAs("Markets", "FII and DII data: foreign investors turn net buyers for the third day as Nifty climbs")
                        .keepAs("Economy", "Retail inflation data for April due today, economists see a slight rise")
                        .keepAs("Price alert", "Your price alert: Acme Steel crossed 540 today")
                        .keepAs("Markets", "Sensex ends flat ahead of the RBI policy decision")
                        .keepAs("Your portfolio", "Your target for Acme Steel has been reached today"),
                Case.app(MC, "Go Pro today", "Get 50% off on Moneycontrol Pro. Offer ends tonight, subscribe now")
                        .again("Get 40% off on Moneycontrol Pro. Offer ends tonight, subscribe now",
                                "Offer ends tonight: flat 50% off on Moneycontrol Pro, subscribe today")
                        .againAs("Go Pro this week", "Get 60% off on Moneycontrol Pro. Offer ends soon, subscribe now")
                        .keepAs("Companies", "Zed Motors offers 50% off on service charges as monsoon demand slows, sources say")
                        .keepAs("IPO", "Acme Foods IPO subscribed 12 times on the last day, offer ends today")
                        .keepAs("Policy", "Government may end the tax offer on new pension subscriptions tonight")
                        .keepAs("Markets", "Moneycontrol Pro Weekender: what the quarter results say about banks")
                        .keepAs("Results", "Zed Motors Q3 net profit falls 50% as discounts bite"),
                Case.app(ET, "Learn trading", "Free masterclass on options trading this Sunday. Register now and book your seat")
                        .again("Free masterclass on options trading this Saturday. Register now and book your seat",
                                "Register now: free options trading masterclass this Sunday, book your seat today",
                                "Last 20 seats! Free masterclass on options trading this Sunday, register now")
                        .keepAs("Markets", "SEBI proposes new rules for options trading from Sunday, brokers told to register clients again")
                        .keepAs("Markets", "Options trading volumes fall to a six month low, NSE data shows")
                        .keepAs("Careers", "Why a free masterclass is now the favourite sales tool of finfluencers")
                        .keepAs("Policy", "Court asks trading app to register its advisers before Sunday")
                        .keepAs("Economy", "Seat sharing talks end on Sunday as parties book a new round"),
                Case.app("com.example.shop", "Weekend sale is live", "Flat 60% off on shoes, bags and watches. Shop now before stocks run out")
                        .again("Flat 70% off on shoes, bags and watches. Shop now before stocks run out",
                                "Shoes, bags and watches at flat 60% off. Shop before stocks run out!")
                        .againAs("Sale ends tonight", "Flat 60% off on shoes, bags and watches. Hurry, shop now")
                        .keepAs("Your order", "Your order of running shoes has been shipped and arrives tomorrow")
                        .keepAs("Return update", "Pickup for your return of the leather bag is scheduled for Friday")
                        .keepAs("Refund", "Refund of Rs 1,299 initiated for the watch you returned")
                        .keepAs("Back in stock", "The shoes in your size are back in stock")
                        .keepAs("Your cart", "You left a bag in your cart")
                        .keepAs("Your order", "Your watch is packed and will leave our warehouse today")
                        .keepAs("Seller message", "The seller has replied to your question about the shoes"),
                Case.app("com.example.food", "Hungry?", "Get 60% off up to ₹120 on your next order. Use code YUMMY60")
                        .again("Get 50% off up to ₹100 on your next order. Use code YUMMY50",
                                "Get 60% off up to ₹150 on your next food order with code TASTY60")
                        .againAs("Still hungry?", "Get 40% off up to ₹80 on your next order. Use code YUMMY40")
                        .keepAs("Order update", "Your order is being prepared by Spice Garden")
                        .keepAs("On the way", "Your delivery partner is on the way with your order")
                        .keepAs("Order update", "Spice Garden could not take your order, you have not been charged")
                        .keepAs("How was it?", "Rate your last order from Spice Garden")
                        .keepAs("Order delayed", "Your next order update: the restaurant needs 15 more minutes"),
                Case.chat(SMS, "VK-XYZBNK-S", "Dear customer, get a pre-approved personal loan of up to Rs 500000 at low interest. Apply now on xyzbank.example T&C apply")
                        .again("Dear customer, get a pre-approved personal loan of up to Rs 800000 at low interest. Apply now on xyzbank.example T&C apply",
                                "Dear customer, your pre-approved personal loan of Rs 300000 is ready at low interest. Apply now on xyzbank.example",
                                "Need funds? Instant personal loan, pre-approved for you. Apply today. T&C apply")
                        .againAs("JM-XYZBNK-S", "Dear customer, get a pre-approved personal loan of up to Rs 500000 at low interest. Apply now on xyzbank.example T&C apply")
                        .keep("Dear customer, Rs 2500 debited from a/c XX4321 on 04-05. Not you? Call the bank",
                                "Dear customer, your salary of Rs 40000 is credited to a/c XX4321",
                                "Dear customer, EMI of Rs 8200 for your personal loan is due on 7 May. Keep your account funded",
                                "Dear customer, we have received your personal loan application. Our officer will call you",
                                "Dear customer, your personal loan statement for April is ready on xyzbank.example",
                                "Dear customer, update your KYC at any branch before 30 June to keep your account active",
                                "Dear customer, the interest rate on your personal loan changes to 11 percent from June",
                                "Dear customer, your cheque book is on its way by post. T&C apply",
                                "Dear customer, your appointment at the Lake Road branch is confirmed for Monday",
                                "Dear customer, never share your OTP or PIN with anyone. The bank will not ask for it",
                                "482913 is your code to log in to xyzbank.example net banking"),
                Case.chat(SMS, "JM-TELCOM", "Recharge with Rs 299 and enjoy unlimited calls and 2GB data per day for 28 days. Recharge now")
                        .again("Recharge with Rs 349 and enjoy unlimited calls and 3GB data per day for 28 days. Recharge now",
                                "Enjoy unlimited calls and 2GB data per day for 56 days with Rs 579. Recharge now!")
                        .againAs("VM-TELCOM-P", "Recharge with Rs 299 and enjoy unlimited calls, 2GB data per day for 28 days")
                        .keep("90% of your daily 2GB data is used. It resets at midnight",
                                "Your plan expires tomorrow. Recharge to keep incoming calls active",
                                "Recharge of Rs 299 successful. Validity 28 days",
                                "You have 3 missed calls from an unknown number while your phone was off",
                                "Your complaint about network at your area is resolved. Reply 1 if calls still drop",
                                "Your SIM replacement request is received and will be active in 24 hours",
                                // These echo the advert's words but say something happened.
                                "Your recharge of Rs 299 is successful. Enjoy unlimited calls and 2GB data per day for 28 days",
                                "Rs 299 pack activated: unlimited calls and 2GB data per day for 28 days"),
                Case.chat(WA, "Glow Salon", "Monsoon offer: 40% off on hair spa and facials this week. Book your slot today")
                        .again("Monsoon offer: 30% off on hair spa and facials this week. Book your slot today!",
                                "Festive offer: 40% off on facials and hair spa all week. Book your slot",
                                "This week only, 40% off hair spa and facials. Book today")
                        .keep("Your appointment for the hair spa is confirmed at 5 pm today",
                                "Hi, our stylist is unwell. Can we move your slot to 6 pm?",
                                "Please bring the old bill for the facial package when you come",
                                "You left your scarf here this afternoon, we have kept it at the desk",
                                "Thank you for visiting. Your bill of Rs 900 is attached",
                                "We are closed on Friday this week, so your slot moves to Saturday",
                                "Booked: hair spa and facials at 40% off this week, your slot is today"),
                Case.chat(WA, "+91 90000 00001", "Part time job opportunity! Earn Rs 3000 daily by liking videos from home. Reply YES to join")
                        .again("Part time job opportunity! Earn Rs 5000 daily by liking videos from home. Reply YES to join",
                                "Great part time job! Like videos from home and earn Rs 2000 daily. Reply YES",
                                "Hiring now: simple online tasks, good daily income, message us")
                        .keep("Hi, I saw your ad for the study table. Is it still available?",
                                "This is the plumber, I will reach your home by 4",
                                "Sorry, wrong number",
                                "I am the courier guy, standing at your gate with a parcel",
                                "Part of the job is done, I will finish the rest from home tomorrow"),
                Case.chat(WA, "Uncle Ravi", "Good morning 🌸 May your day be filled with joy and blessings. Forward this to everyone you love")
                        .again("Good morning 🌞 May your day be filled with joy and blessings! Forward to everyone you love",
                                "Good evening 🌸 May your day be filled with joy, peace and blessings. Forward this to everyone you love")
                        .keep("Good morning, are you coming home this weekend?",
                                "Good morning 🌸",
                                "Happy birthday! May your year be filled with joy 🎂",
                                "Can you forward me the train ticket? Your aunt wants it",
                                "I love the photos you sent, everyone here saw them"),
                Case.chat(WA, "Fashion Bazaar", "आज ही खरीदें और पाएं 50% की भारी छूट सभी कपड़ों पर, ऑफर सीमित समय के लिए")
                        .again("आज ही खरीदें और पाएं 70% की भारी छूट सभी कपड़ों पर, ऑफर सीमित समय के लिए",
                                "भारी छूट! सभी कपड़ों पर 50% की छूट, आज ही खरीदें, ऑफर सीमित समय के लिए")
                        .keep("आपके कपड़े तैयार हैं, आज शाम को दुकान से ले जाएं",
                                "आपका बिल 850 रुपये का है, धन्यवाद",
                                "कल दुकान बंद रहेगी, आप सोमवार को आएं",
                                "आज ही आ जाइए, आपकी सिलाई पूरी हो गई है",
                                "आप अपना थैला हमारी दुकान पर भूल गए हैं"),
                Case.chat(SMS, "AD-VASTRA", "ఈ రోజు మాత్రమే అన్ని బట్టలపై 50% భారీ తగ్గింపు, వెంటనే మా షోరూమ్ సందర్శించండి")
                        .again("ఈ రోజు మాత్రమే అన్ని బట్టలపై 60% భారీ తగ్గింపు, వెంటనే మా షోరూమ్ సందర్శించండి",
                                "అన్ని బట్టలపై 50% భారీ తగ్గింపు ఈ రోజు మాత్రమే. మా షోరూమ్ సందర్శించండి")
                        .keep("మీ బట్టలు సిద్ధంగా ఉన్నాయి, మా షోరూమ్ నుండి తీసుకోండి",
                                "మీ బిల్లు 1200 రూపాయలు, ధన్యవాదాలు",
                                "రేపు మా షోరూమ్ మూసి ఉంటుంది",
                                "ఈ రోజు మీ కొలతలు ఇవ్వడానికి రండి"),
                Case.chat(WA, "Pizza Point", "🔥🔥 MEGA DEAL 🔥🔥 Buy 1 get 1 free on all large pizzas today only 🍕🍕")
                        .again("🔥 MEGA DEAL 🔥 Buy 1 get 1 free on all medium pizzas today only 🍕",
                                "MEGA DEAL!! Today only: buy 1 large pizza, get 1 free 🍕")
                        .keep("Your pizzas are out for delivery 🍕",
                                "Sorry, we are out of large bases today. Will a medium pizza do? 🍕",
                                "🔥🔥",
                                "📷 Photo",
                                "Rider is at your door, please collect your pizza",
                                "Received: buy 1 get 1 free on all large pizzas today 🍕"),
                Case.app("com.example.cover", "Protect your family", "Get a Rs 1 crore term insurance plan at just Rs 499 a month. Get your free quote")
                        .again("Get a Rs 2 crore term insurance plan at just Rs 899 a month. Get your free quote")
                        .againAs("Secure your family", "Term insurance plan of Rs 1 crore at just Rs 499 a month. Get a free quote today")
                        .keepAs("Premium due", "Your term insurance premium of Rs 499 is due on 12 June")
                        .keepAs("Policy document", "Your term insurance policy document is ready to download")
                        .keepAs("Claim update", "We have approved your family health claim")
                        .keepAs("Medical test", "Your medical test for the term plan is booked for Tuesday 9 am"),
                Case.app("com.example.fly", "Holiday sale", "Flights from Rs 999! Book your dream holiday before the sale ends at midnight")
                        .again("Flights from Rs 1499! Book your dream holiday before the sale ends at midnight")
                        .againAs("Last day of the sale", "Flights from Rs 999. Book your dream holiday before the sale ends tonight")
                        .keepAs("Flight delayed", "Your flight to Goa is delayed by 40 minutes, new departure 6.40 pm")
                        .keepAs("Gate change", "Your holiday flight now boards from gate 12")
                        .keepAs("Trip reminder", "Web check-in is open for your flight tomorrow")
                        .keepAs("Schedule change", "Your flight on 3 June has been cancelled. Choose a new flight before midnight"),
                Case.app("com.example.jobs", "Try Premium", "Try Premium free for 1 month and see who viewed your profile this week")
                        .again("Try Premium free for 2 months and see who viewed your profile this week")
                        .againAs("Premium", "See who viewed your profile this week: try Premium free for 1 month")
                        .keepAs("New message", "Asha sent you a message about the analyst role")
                        .keepAs("Application update", "Your profile was viewed by the recruiter for your application this week")
                        .keepAs("Weekly summary", "Your post was seen 120 times this week"));
    }

    private static boolean marked(List<SpamMarks.Mark> marks, Case c, String title, String text) {
        for (SpamMarks.Mark m : marks) {
            if (SpamMarks.matches(m, c.pkg, c.bySender, title, text)) return true;
        }
        return false;
    }

    @Test
    public void noGenuineMessageIsHiddenByAnyMark() {
        List<SpamMarks.Mark> marks = new ArrayList<>();
        for (Case c : cases()) marks.add(c.mark());
        List<String> wrong = new ArrayList<>();
        int genuine = 0;
        for (Case c : cases()) {
            for (String[] g : c.genuine) {
                genuine++;
                if (marked(marks, c, g[0], g[1])) wrong.add(g[0] + " | " + g[1]);
            }
        }
        System.out.println("genuine hidden: " + wrong.size() + " of " + genuine);
        assertTrue("need at least 60 genuine, have " + genuine, genuine >= 60);
        assertEquals(new ArrayList<String>(), wrong);
    }

    @Test
    public void rewordingsOfAMarkedAdvertAreCaught() {
        List<String> missed = new ArrayList<>();
        int total = 0;
        for (Case c : cases()) {
            assertNull(c.marked, SpamMarks.whyNotLearn(c.bySender, c.markedTitle, c.marked));
            for (String[] r : c.rewordings) {
                total++;
                if (!marked(Arrays.asList(c.mark()), c, r[0], r[1])) missed.add(r[1]);
            }
        }
        System.out.println("rewordings caught: " + (total - missed.size()) + " of " + total);
        for (String m : missed) System.out.println("  missed: " + m);
        assertTrue(cases().size() >= 12);
        assertTrue("only " + (total - missed.size()) + " of " + total, total - missed.size() >= total * 3 / 4);
    }

    @Test
    public void smsPrefixAndSuffixDoNotMakeANewSender() {
        SpamMarks.Mark m = new SpamMarks.Mark(SMS, "VK-ABCDEF-S", "Visit our new showroom", true);
        assertTrue(SpamMarks.matches(m, SMS, true, "JM-ABCDEF-P", "Visit our new showroom"));
        assertTrue(SpamMarks.matches(m, SMS, true, "AD-ABCDEF", "Visit our new showroom"));
        assertFalse(SpamMarks.matches(m, SMS, true, "VK-ABCDEG-S", "Visit our new showroom"));
        assertFalse(SpamMarks.matches(m, "com.truecaller", true, "VK-ABCDEF-S", "Visit our new showroom"));
        assertFalse(SpamMarks.matches(m, SMS, true, "VK-ABCDEF-G", "Visit our new showroom"));
    }

    @Test
    public void anotherSenderOrAppIsNeverMatched() {
        SpamMarks.Mark m = new SpamMarks.Mark(WA, "Glow Salon", "Big offer on hair spa this week", true);
        assertTrue(SpamMarks.matches(m, WA, true, " glow salon ", "Big offer on hair spa this week"));
        assertFalse(SpamMarks.matches(m, WA, true, "Asha", "Big offer on hair spa this week"));
        assertFalse(SpamMarks.matches(m, SMS, true, "Glow Salon", "Big offer on hair spa this week"));
        // An app-style notice from the same package still has to carry the same sender.
        assertFalse(SpamMarks.matches(m, WA, false, "Asha", "Big offer on hair spa this week"));
    }

    @Test
    public void codesPaymentsBookingsAndGovernmentTextsAreNeverLearned() {
        String[] never = {"Your OTP is 482913", "482913 is your Acme code", "Your Acme login code: 482-913",
                "G-482913 is your verification code", "Use code 482913 to sign in", "आपका कोड 482913 है",
                "మీ కోడ్ 482913", "Rs 500 debited from your account", "Your order has been shipped",
                "Your appointment is confirmed for Monday", "Your electricity bill is due tomorrow"};
        for (String t : never) {
            assertNotNull(t, SpamMarks.whyNotLearn(true, "Acme", t));
            // Not matched either, even against a mark holding the very same words.
            assertFalse(t, SpamMarks.matches(new SpamMarks.Mark(WA, "Acme", t, true), WA, true, "Acme", t));
        }
        assertNotNull(SpamMarks.whyNotLearn(true, "VK-ACMEGV-G", "Vote on Sunday"));
        // A coupon is not a login code.
        assertNull(SpamMarks.whyNotLearn(true, "Acme", "Use code SAVE200 on orders above 1999"));
    }

    @Test
    public void picturesAndTextsWithoutWordsAreNeverLearned() {
        assertNotNull(SpamMarks.whyNotLearn(true, "Acme", "📷 Photo"));
        assertNotNull(SpamMarks.whyNotLearn(true, "Acme", "🔥🔥🔥"));
        assertNotNull(SpamMarks.whyNotLearn(true, "Acme", "12345"));
        assertNotNull(SpamMarks.whyNotLearn(true, "Acme", ""));
        assertNull(SpamMarks.whyNotLearn(false, "Big offer", ""));
    }

    @Test
    public void shortTextsNeedTheSameWording() {
        SpamMarks.Mark m = new SpamMarks.Mark(WA, "Acme", "Flat 50 off today", true);
        assertTrue(SpamMarks.matches(m, WA, true, "Acme", "FLAT 70 OFF today!!"));
        assertFalse(SpamMarks.matches(m, WA, true, "Acme", "Flat 50 off tomorrow"));
        // Vowel signs count: different Hindi words are different texts.
        SpamMarks.Mark hindi = new SpamMarks.Mark(WA, "Acme", "काम आया", true);
        assertTrue(SpamMarks.matches(hindi, WA, true, "Acme", "काम आया"));
        assertFalse(SpamMarks.matches(hindi, WA, true, "Acme", "कम आया"));
    }

    @Test
    public void aMarkWithoutNewsNeverHidesNews() {
        SpamMarks.Mark m = new SpamMarks.Mark(MC, "Market data", "Track how the banking stocks in your list moved", false);
        assertTrue(SpamMarks.matches(m, MC, false, "Market data", "Track how the banking stocks in your list moved today"));
        assertFalse(SpamMarks.matches(m, MC, false, "Market data",
                "Track how the banking stocks in your list moved after RBI results"));
    }

    @Test
    public void severalNewMessagesGoOnlyWhenEveryOneMatches() {
        List<SpamMarks.Mark> marks = Arrays.asList(
                new SpamMarks.Mark(WA, "Acme", "Big offer on hair spa this week", true),
                new SpamMarks.Mark(WA, "Acme", "Visit our new showroom", true));
        assertTrue(SpamMarks.all(marks, WA, true, "Acme",
                Arrays.asList("Visit our new showroom", "Big offer on hair spa this week")));
        assertFalse(SpamMarks.all(marks, WA, true, "Acme",
                Arrays.asList("Visit our new showroom", "are you free at five?")));
        assertFalse(SpamMarks.all(marks, WA, true, "Acme", new ArrayList<String>()));
    }

    @Test
    public void aLongTextStillMatchesItsCutCopyInTheHiddenList() {
        StringBuilder b = new StringBuilder("Acme club");
        for (char c = 'a'; c <= 'z'; c++) for (char d = 'a'; d <= 'z'; d += 2) b.append(" wo").append(c).append(d);
        String full = b.toString();
        assertTrue(full.length() > 1000);
        SpamMarks.Mark m = new SpamMarks.Mark(WA, "Acme", full, true);
        assertTrue(SpamMarks.matches(m, WA, true, "Acme", full.substring(0, SpamMarks.KEEP_CHARS)));
    }
}
