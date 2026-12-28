package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Locale;

/** What a problem report hides, and what it must leave readable. */
public class ProblemReportLogicTest {
    private static final ProblemReportLogic.Known KNOWN = new ProblemReportLogic.Known(
            Arrays.asList("GAMING-PC", "Living Room PC", "PC"), "Anna's phone", "Blue House 5G");

    private static String clean(String text) {
        return ProblemReportLogic.clean(text, KNOWN).text;
    }

    private static void hides(String secret, String text) {
        String out = clean(text);
        assertFalse(out, out.toLowerCase(Locale.US).contains(secret.toLowerCase(Locale.US)));
        assertTrue(out, out.contains("["));
    }

    private static void keeps(String text) {
        assertEquals(text, clean(text));
    }

    @Test
    public void knownNamesAreHiddenInAnyCase() {
        assertEquals("Could not reach [your PC] today", clean("Could not reach gaming-pc today"));
        hides("anna", "Sent from ANNA'S PHONE at home");
        hides("blue house", "Joined blue house 5g");
    }

    @Test
    public void aLongerNameWinsOverAShorterOneInsideIt() {
        assertEquals("[your PC] slept", clean("Living Room PC slept"));
    }

    @Test
    public void aShortNameIsHiddenOnlyAsAWholeWord() {
        assertEquals("The [your PC] shows UPCOMING", clean("The PC shows UPCOMING"));
    }

    @Test
    public void namesInsideLinksAreHiddenToo() {
        hides("living%20room", "GET /play/Living%20Room%20PC/start");
        hides("living+room", "open Living+Room+PC now");
    }

    @Test
    public void addressesAreHidden() {
        hides("192.168.1.20", "timeout 192.168.1.20:47110 after 5 s");
        hides("100.64.0.20", "via 100.64.0.20");
        hides("fe80", "from fe80::1c2d:3e4f%wlan0 ok");
        hides("2001:db8", "to 2001:db8:0:1:2:3:4:5 ok");
        hides("192.168.1.9", "mapped ::ffff:192.168.1.9 ok");
        hides("aa:bb", "wake AA:BB:CC:DD:EE:FF sent");
        hides("aa-bb", "wake AA-BB-CC-DD-EE-FF sent");
        hides("tail1234", "https://my-pc.tail1234.ts.net/hello");
        hides("anna@", "mail anna@example.com please");
    }

    @Test
    public void secretsAreHidden() {
        hides("9f86d081", "Authorization: Bearer 9f86d081884c7d659a2feaa0c55ad015");
        hides("eyJhbGci", "token=eyJhbGciOiJIUzI1NiJ9-abc_DEF12345 end");
        hides("482917", "code: 482917");
        hides("482917", "482917 is your PIN");
        hides("key=1", "https://example.com/art?key=12345&x=2");
    }

    @Test
    public void aSecretAroundAKnownNameLeavesNothingBehind() {
        String out = clean("cookie abcdefgh12GAMING-PCzyxwvuts98 end");
        assertFalse(out, out.contains("abcdefgh"));
        assertFalse(out, out.contains("zyxwvuts"));
        assertTrue(out, out.startsWith("cookie [") && out.endsWith("] end"));
    }

    @Test
    public void ordinaryTextAndVersionsStay() {
        keeps("Kynthos 20.2.6 build 261223.1509 on Android 16");
        keeps("Stream lost after 125 s, 60 fps, 1920x1080, 12.5 Mbps, error -100");
        keeps("At 18:05:33 the picture froze");
        keeps("Error 503172 while decoding");
        keeps("a well-known-problem-that-keeps-coming-back");
    }

    @Test
    public void spansPointAtTheMarks() {
        ProblemReportLogic.CleanResult r = ProblemReportLogic.clean("GAMING-PC at 192.168.1.20 and GAMING-PC", KNOWN);
        assertEquals(3, r.spans.size());
        for (ProblemReportLogic.Span s : r.spans) {
            assertEquals(s.replacement, r.text.substring(s.start, s.end));
        }
    }

    @Test
    public void theReportCleansTheNoteAndSaysThePcPartIsMissing() {
        ProblemReportLogic.CleanResult r = ProblemReportLogic.build(new ProblemReportLogic.Input(
                ProblemReportLogic.Reason.STUTTERS, "GAMING-PC is slow, my pin 123456", "20.2.6", "16", "Galaxy",
                "lost at 192.168.1.20", null), KNOWN);
        assertTrue(r.text.contains("Problem: Picture stutters"));
        assertFalse(r.text.contains("GAMING-PC"));
        assertFalse(r.text.contains("123456"));
        assertFalse(r.text.contains("192.168"));
        assertTrue(r.text.contains(ProblemReportLogic.PC_NOT_INCLUDED_LINE));
    }

    @Test
    public void partsThatAreOffAreLeftOut() {
        ProblemReportLogic.CleanResult r = ProblemReportLogic.build(new ProblemReportLogic.Input(
                ProblemReportLogic.Reason.OTHER, "", "20.2.6", "16", "Galaxy", "facts",
                new ProblemReportLogic.Parts(false, false, false)), KNOWN);
        assertFalse(r.text.contains("20.2.6"));
        assertFalse(r.text.contains("Galaxy"));
        assertFalse(r.text.contains("facts"));
    }

    @Test
    public void hidesWhatTheSecondReviewFound() {
        String[][] cases = {
                {"mail josé@example.com now", "josé"},
                {"IP:fd7a:115c::1 failed", "115c"},
                {"fd7a:115c::1: timeout", "115c"},
                {"PIN 1234 refused", "1234"},
                {"code 482 913 refused", "482"},
                {"code: 482-913", "913"},
                {"host desktop-ab12cd gone", "ab12cd"},
                {"host attic.local gone", "attic"},
                {"see myhouse.duckdns.org:8080", "myhouse"},
                {"open https://example.com/a#key=s3cret", "s3cret"},
                {"at C:\\Users\\Asha Example\\AppData\\x.log", "Asha"},
                {"at C:\\Users\\Asha Example\\AppData\\x.log", "Example"},
                {"at C:\\Users\\Asha", "Asha"},
        };
        for (String[] c : cases) {
            String out = ProblemReportLogic.clean(c[0], ProblemReportLogic.Known.EMPTY).text;
            assertFalse(c[0] + " -> " + out, out.contains(c[1]));
        }
        String plain = "Lost after 12:34:56, 1080p at 60, version 261223.1509, error 1234";
        assertEquals(plain, ProblemReportLogic.clean(plain, ProblemReportLogic.Known.EMPTY).text);
    }
}
