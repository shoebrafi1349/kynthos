package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;

public class SetupTextTest {
    private static KynthosApi.ApiException api(int status, String reason) {
        return new KynthosApi.ApiException(status, "x", reason, 0);
    }

    @Test
    public void noSessionIsWorthAskingAgainButOtherAnswersAreNot() {
        assertTrue(SetupText.isWaitingForPcSession(api(403, "noSession")));
        assertFalse(SetupText.isWaitingForPcSession(api(403, "wrong")));
        assertFalse(SetupText.isWaitingForPcSession(new PairFlow.Declined(true, "no")));
        assertFalse(SetupText.isWaitingForPcSession(new IOException("x")));
    }

    @Test
    public void retriesStopAfterTwoMinutes() {
        assertTrue(SetupText.mayRetrySession(0));
        assertTrue(SetupText.mayRetrySession(100_000));
        assertFalse(SetupText.mayRetrySession(118_000));
        assertFalse(SetupText.mayRetrySession(130_000));
        assertEquals(5000, SetupText.msUntilNewRequestAllowed(0));
        assertEquals(2000, SetupText.msUntilNewRequestAllowed(3000));
        assertEquals(0, SetupText.msUntilNewRequestAllowed(5000));
        assertEquals(0, SetupText.msUntilNewRequestAllowed(60_000));
        assertEquals(5000, SetupText.msUntilNewRequestAllowed(-1000));
        assertEquals(5000, SetupText.retryDelayMs(0));
        assertEquals(3000, SetupText.retryDelayMs(4000));
        assertEquals(3000, SetupText.retryDelayMs(60_000));
    }

    @Test
    public void hostPairErrorsGetTheirOwnWords() {
        assertTrue(SetupText.explainHostPairError(api(403, "alreadyIssued")).contains("remove this device"));
        assertTrue(SetupText.explainHostPairError(api(403, "notAllowed")).contains("does not let this device"));
        assertTrue(SetupText.explainHostPairError(api(404, "")).contains("not finished setting up"));
        assertNotNull(SetupText.explainHostPairError(api(400, "")));
    }

    @Test
    public void newHostPairCodesGetPlainMessages() {
        assertTrue(SetupText.explainHostPairError(api(409, "notSetUp")).contains("not finished setting up"));
        assertTrue(SetupText.explainHostPairError(api(502, "hostLoginFailed")).contains("sign in"));
        assertTrue(SetupText.explainHostPairError(api(502, "hostUnreachable")).contains("could not reach"));
    }

    @Test
    public void hostFailedFallsBackToThePinWay() {
        assertNull(SetupText.explainHostPairError(api(502, "hostFailed")));
        assertNull(SetupText.explainHostPairError(api(502, "")));
    }

    @Test
    public void typedHomeAddressTellsThePersonToPickOrScan() {
        assertTrue(SetupText.NEEDS_PICKED_PC.contains("QR code"));
        assertFalse(SetupText.NEEDS_PICKED_PC.contains("update"));
        assertEquals(SetupText.NEEDS_PICKED_PC,
                SetupText.explainPairError(new IOException(SetupText.NEEDS_PICKED_PC)));
    }

    @Test
    public void theTvNumberTextIsTheV21WordingWithNoDeviceCode() {
        assertEquals("Check that your PC shows the same number, then press Allow on the PC."
                + " Or type this number into Connect a device in the Kynthos app on the PC.", SetupText.TV_NUMBER_CHECK);
        assertFalse(SetupText.TV_NUMBER_CHECK.contains("—"));
        assertFalse(SetupText.TV_NUMBER_CHECK.contains("Menu"));
    }

    @Test
    public void aRefusedTvRequestDoesNotPromiseAnAutomaticRetry() {
        assertFalse(SetupText.explainPairError(new PairFlow.Declined(true, "no")).contains("new code"));
        assertFalse(SetupText.TV_REFUSED_HINT.contains("new code"));
    }

    @Test
    public void theTypedNumberScreenNamesTheAddressThatWasTyped() {
        assertTrue(SetupText.typedCheckText("192.168.1.20", PairLink.DEFAULT_PORT).startsWith("Pairing with 192.168.1.20."));
        assertTrue(SetupText.typedCheckText("192.168.1.20", 50000).startsWith("Pairing with 192.168.1.20:50000."));
        assertTrue(SetupText.typedCheckText("pc.local", PairLink.DEFAULT_PORT).contains("press Allow on the PC"));
    }
}
