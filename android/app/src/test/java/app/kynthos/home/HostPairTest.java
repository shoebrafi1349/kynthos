package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.stream.nvstream.http.PairingManager.PairState;

import org.junit.Test;

/** The pure parts of KynthosHostPair: which offer counts as a one-time code, and the words for each result. */
public class HostPairTest {
    private static KynthosApi.HostPair offer(String method, String otp, String passphrase) {
        KynthosApi.HostPair h = new KynthosApi.HostPair();
        h.method = method;
        h.otp = otp;
        h.passphrase = passphrase;
        return h;
    }

    // ------------------------------------------------------------ one-time code or PIN

    @Test
    public void aCompleteOtpOfferIsUsed() {
        assertTrue(KynthosHostPair.isOneTimeCode(offer("otp", "1234", "secret")));
    }

    @Test
    public void noOfferMeansTheDeviceShowsAPinInstead() {
        assertFalse(KynthosHostPair.isOneTimeCode(null));
    }

    @Test
    public void aPinOfferIsNotAOneTimeCode() {
        assertFalse(KynthosHostPair.isOneTimeCode(offer("pin", "1234", "secret")));
        assertFalse(KynthosHostPair.isOneTimeCode(offer(null, "1234", "secret")));
    }

    @Test
    public void anOtpOfferMissingItsCodeOrPassphraseFallsBackToThePin() {
        assertFalse(KynthosHostPair.isOneTimeCode(offer("otp", null, "secret")));
        assertFalse(KynthosHostPair.isOneTimeCode(offer("otp", "1234", null)));
    }

    @Test
    public void theMethodNameIsCaseSensitive() {
        assertFalse(KynthosHostPair.isOneTimeCode(offer("OTP", "1234", "secret")));
    }

    // ------------------------------------------------------------ the pairing result

    @Test
    public void pairedIsGoodWithNoMessage() {
        KynthosHostPair.Outcome o = KynthosHostPair.outcomeOf(PairState.PAIRED);
        assertTrue(o.ok);
        assertEquals("", o.message);
    }

    @Test
    public void anotherDeviceInProgressTellsThePersonToWait() {
        KynthosHostPair.Outcome o = KynthosHostPair.outcomeOf(PairState.ALREADY_IN_PROGRESS);
        assertFalse(o.ok);
        assertTrue(o.message, o.message.contains("another device"));
        assertTrue(o.message, o.message.contains("Wait"));
    }

    @Test
    public void aWrongPinAndAFailureShareOneMessage() {
        KynthosHostPair.Outcome wrong = KynthosHostPair.outcomeOf(PairState.PIN_WRONG);
        KynthosHostPair.Outcome failed = KynthosHostPair.outcomeOf(PairState.FAILED);
        assertFalse(wrong.ok);
        assertFalse(failed.ok);
        assertEquals(wrong.message, failed.message);
        assertEquals("Your PC did not accept this device. Try again.", failed.message);
    }

    @Test
    public void notPairedIsAFailureNotASuccess() {
        assertFalse(KynthosHostPair.outcomeOf(PairState.NOT_PAIRED).ok);
    }

    @Test
    public void everyStateHasAMessageUnlessItIsGood() {
        for (PairState s : PairState.values()) {
            KynthosHostPair.Outcome o = KynthosHostPair.outcomeOf(s);
            assertEquals(s.name(), s == PairState.PAIRED, o.ok);
            assertEquals(s.name(), o.ok, o.message.isEmpty());
        }
    }

    @Test
    public void failureWordsHaveNoEmDash() {
        for (PairState s : PairState.values()) {
            assertFalse(s.name(), KynthosHostPair.outcomeOf(s).message.contains("\u2014"));
        }
    }

    // ------------------------------------------------------------ the PC refusing

    @Test
    public void aRateLimitedRefusalNamesTheWait() {
        KynthosHostPair.Outcome o = KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(429, "x", "rateLimited", 30));
        assertFalse(o.ok);
        assertTrue(o.message, o.message.contains("30 seconds"));
    }

    @Test
    public void aMissingPcSetupIsExplainedFromAnyReasonWhenTheStatusIs404() {
        KynthosHostPair.Outcome o = KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(404, "x", "whatever", 0));
        assertTrue(o.message, o.message.contains("not finished setting up"));
    }

    @Test
    public void aHostFailureUsesTheGeneralLine() {
        KynthosHostPair.Outcome o = KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(502, "x", "hostFailed", 0));
        assertEquals("Your PC's screen sharing did not accept this device. Try again.", o.message);
    }

    @Test
    public void aServerErrorWithNoReasonUsesTheGeneralLine() {
        KynthosHostPair.Outcome o = KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(500, "boom"));
        assertEquals("Your PC's screen sharing did not accept this device. Try again.", o.message);
    }

    @Test
    public void anUnknownClientErrorSaysThePcDidNotAcceptIt() {
        KynthosHostPair.Outcome o = KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(400, "x", "weird", 0));
        assertEquals("Your PC did not accept that. Try again.", o.message);
    }

    @Test
    public void aReusedCodeTellsThePersonToRemoveTheDeviceOnThePc() {
        KynthosHostPair.Outcome o = KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(409, "x", "alreadyIssued", 0));
        assertTrue(o.message, o.message.contains("remove this device"));
    }

    @Test
    public void aRefusalIsAlwaysAFailure() {
        String[] reasons = {"alreadyIssued", "notAllowed", "rateLimited", "notSetUp", "hostLoginFailed",
                "hostUnreachable", "hostFailed", ""};
        for (String r : reasons) {
            assertFalse(r, KynthosHostPair.apiErrorOutcome(new KynthosApi.ApiException(400, "x", r, 0)).ok);
        }
    }

    @Test
    public void goodAndFailBuildTheTwoShapesOfOutcome() {
        assertTrue(KynthosHostPair.Outcome.good().ok);
        KynthosHostPair.Outcome f = KynthosHostPair.Outcome.fail("nope");
        assertFalse(f.ok);
        assertEquals("nope", f.message);
    }
}
