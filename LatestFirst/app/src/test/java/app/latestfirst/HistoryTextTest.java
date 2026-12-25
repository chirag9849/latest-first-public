package app.latestfirst;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** The history's plain Java parts, on made-up texts: login codes are never kept, everything else is. */
public class HistoryTextTest {
    private static final String[] CODES = {
            "482913 is your OTP for login. Valid for 10 minutes.",
            "Your OTP is 4821",
            "Use 73920416 as your one time password to continue.",
            "One-time passcode: 55021",
            "Your verification code is 123456",
            "Your WhatsApp code: 123-456\nDon't share this code with others",
            "123 456 is your Instagram code. Don't share it.",
            "G-482913 is your Google verification code.",
            "<#> 902117 is your Amazon security code",
            "Login code: 48213. Do not give this code to anyone.",
            "Passcode 661204 expires in 5 minutes",
            "482913 is your code for Examplepay",
            "Your Zapride code is 7712",
            "Enter this code 339021 to reset your account",
            "Use code 4821 to log in to your account",
            "OTP for your payment of Rs 2,500.00 to Example Store on card ending 0000 is 664210",
            "Sample Bank: your MPIN is 2580",
            "Verification code\n804412",
            "Dear user, 5521 is your sign-in code",
            // Hindi and Hinglish
            "Aapka OTP 482913 hai, kisi ko na batayein",
            "Aapka code 4821 hai",
            "Login ke liye 552211 dalein. Yeh code kisi se share na karein",
            "आपका ओटीपी 482913 है",
            "आपका सत्यापन कोड 4821 है",
            "लॉगिन कोड: 903311",
    };

    private static final String[] ORDINARY = {
            "Your order 45821 shipped and arrives tomorrow",
            "Meeting at 1430 in room 2",
            "Deliver to the new flat, pin code 560076",
            "My area pin code is 560076, near the park",
            "Your pincode 400001 is now serviceable",
            "Rs 4999 debited from your account ending 1234",
            "Sale ends 25-12-2026, up to 70% off",
            "Flight XY 4521 is delayed by 40 minutes",
            "Sensex closes at 81234.56, up 450 points",
            "Call me on 98765 43210 when you reach",
            "Invoice 7781 for 12500 is attached",
            "Your ticket 99812 has been updated",
            "Use promo code 2026 for free delivery",
            "Coupon code: 5000 gets you a gift",
            "Error code: 4041 while syncing",
            "The code review is at 1600 today",
            "Scan the QR code at gate 1204",
            "Never share your OTP with anyone",
            "Please tell the OTP to the delivery agent when he arrives",
            "Your verification is complete for application 12",
            "Hotpot at 2000? Bring 4 people",
            "I have 123456 steps this week, beat that",
            "Year 2026 wrapped: 1500 songs played",
            "OTP limit raised to Rs 50000 per day",
            // Hindi and Hinglish
            "Kal 1130 baje milte hain",
            "Bhai 5000 bhej dena, rent dena hai",
            "Mera pin code 560076 hai, parcel wahi bhejna",
            "आपका ऑर्डर 45821 भेज दिया गया है",
            "पिन कोड 110001 वाले घर पर आना",
            "आज 2500 रुपये जमा हुए",
    };

    @Test
    public void codesAreSpotted() {
        for (String s : CODES) assertTrue(s, HistoryText.looksLikeCode(s));
    }

    @Test
    public void ordinaryTextsAreKept() {
        for (String s : ORDINARY) assertFalse(s, HistoryText.looksLikeCode(s));
        assertFalse(HistoryText.looksLikeCode(""));
        assertFalse(HistoryText.looksLikeCode(null));
    }

    @Test
    public void theNumberHasToBeNearTheWords() {
        String filler = String.join("", Collections.nCopies(20, "plain words "));
        assertFalse(HistoryText.looksLikeCode("Never share your OTP. " + filler + "Ref 45821"));
        assertFalse(HistoryText.looksLikeCode("Ref 45821 " + filler + "Never share your OTP."));
    }

    @Test
    public void searchWords() {
        assertEquals(Arrays.asList("Rent", "due"), HistoryText.words("  Rent \n due "));
        assertTrue(HistoryText.words("   ").isEmpty());
        assertTrue(HistoryText.words(null).isEmpty());
    }

    @Test
    public void likeTakesEveryCharacterAsItIs() {
        assertEquals("%rent%", HistoryText.like("rent"));
        assertEquals("%50\\%\\_a\\\\b%", HistoryText.like("50%_a\\b"));
    }
}
