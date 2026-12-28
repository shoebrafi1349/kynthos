package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PcOffStateTest {
    private static final String TAILNET = "100.64.0.11";
    private static final String HOME = "192.168.1.20";

    @Test
    public void onlyTheAwayRangeCountsAsATailscaleAddress() {
        assertTrue(PcOffState.isTailscaleAddress("100.64.0.1"));
        assertTrue(PcOffState.isTailscaleAddress(" 100.127.255.254 "));
        assertFalse(PcOffState.isTailscaleAddress("100.0.0.1"));
        assertFalse(PcOffState.isTailscaleAddress("100.128.0.1"));
        assertFalse(PcOffState.isTailscaleAddress("100.example.com"));
        assertFalse(PcOffState.isTailscaleAddress(null));
    }

    @Test
    public void aChangedCauseOrWakeButtonMeansTheViewMustBeRebuilt() {
        PcOffState off = PcOffState.decide(false, TAILNET, true, true);
        PcOffState asleep = PcOffState.decide(true, HOME, true, true);
        PcOffState quiet = PcOffState.decide(true, HOME, false, true);
        assertTrue(off.differsFrom(asleep));
        assertTrue(asleep.differsFrom(quiet));
        assertFalse(asleep.differsFrom(PcOffState.decide(true, HOME, true, true)));
        assertTrue(asleep.differsFrom(null));
    }

    @Test
    public void tailscaleComingBackOnRemovesTheTailscaleWording() {
        assertEquals(PcOffState.Cause.TAILSCALE_OFF, PcOffState.decide(false, TAILNET, true, true).cause);
        assertEquals(PcOffState.Cause.ASLEEP, PcOffState.decide(true, TAILNET, true, true).cause);
    }

    @Test
    public void noVpnWithATailscaleAddressIsTailscaleOff() {
        PcOffState s = PcOffState.decide(false, TAILNET, true, true);
        assertEquals(PcOffState.Cause.TAILSCALE_OFF, s.cause);
        assertFalse(s.showWake);
        assertEquals(PcOffState.Focus.TRY_AGAIN, s.focusStart);
    }

    @Test
    public void vpnUpWithATailscaleAddressMeansThePcIsNotAnswering() {
        PcOffState s = PcOffState.decide(true, TAILNET, false, true);
        assertEquals(PcOffState.Cause.NOT_ANSWERING, s.cause);
    }

    @Test
    public void aHomeAddressWithNoVpnIsNeverBlamedOnTailscale() {
        PcOffState s = PcOffState.decide(false, HOME, false, true);
        assertEquals(PcOffState.Cause.NOT_ANSWERING, s.cause);
    }

    @Test
    public void wakeIsOfferedAndFocusedFirstWhenTheWakeDataIsKnownAtHome() {
        PcOffState s = PcOffState.decide(false, HOME, true, true);
        assertEquals(PcOffState.Cause.ASLEEP, s.cause);
        assertTrue(s.showWake);
        assertEquals(PcOffState.Focus.WAKE, s.focusStart);
    }

    @Test
    public void withoutWakeDataOnlyTryAgainShowsAndTakesFocus() {
        PcOffState s = PcOffState.decide(false, HOME, false, true);
        assertFalse(s.showWake);
        assertEquals(PcOffState.Focus.TRY_AGAIN, s.focusStart);
    }

    @Test
    public void wakeIsNotOfferedAwayFromTheHomeNetwork() {
        PcOffState s = PcOffState.decide(true, TAILNET, true, false);
        assertFalse(s.showWake);
        assertEquals(PcOffState.Cause.NOT_ANSWERING, s.cause);
    }

    @Test
    public void aMissingHostIsHandled() {
        assertEquals(PcOffState.Cause.NOT_ANSWERING, PcOffState.decide(false, null, false, true).cause);
    }

    @Test
    public void leftAndRightMoveBetweenTheTwoButtons() {
        assertEquals(PcOffState.Focus.TRY_AGAIN, PcOffState.move(PcOffState.Focus.WAKE, true, true));
        assertEquals(PcOffState.Focus.WAKE, PcOffState.move(PcOffState.Focus.TRY_AGAIN, false, true));
        assertEquals(PcOffState.Focus.WAKE, PcOffState.move(PcOffState.Focus.WAKE, false, true));
        assertEquals(PcOffState.Focus.TRY_AGAIN, PcOffState.move(PcOffState.Focus.TRY_AGAIN, true, true));
    }

    @Test
    public void withOneButtonTheFocusNeverMoves() {
        assertEquals(PcOffState.Focus.TRY_AGAIN, PcOffState.move(PcOffState.Focus.TRY_AGAIN, true, false));
        assertEquals(PcOffState.Focus.TRY_AGAIN, PcOffState.move(PcOffState.Focus.TRY_AGAIN, false, false));
    }

    @Test
    public void textIsTheApprovedWordingWithNoDashes() {
        assertEquals("Your PC is not answering", PcOffState.TITLE);
        assertEquals("It may be asleep, off, or not on this network. Kynthos will keep checking.", PcOffState.BODY);
        assertEquals(20_000L, PcOffState.RECHECK_MS);
        assertFalse(PcOffState.BODY.contains(String.valueOf((char) 0x2014)));
    }
}
