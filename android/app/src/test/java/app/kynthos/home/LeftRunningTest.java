package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.LeftRunning.Kind;

import org.junit.Test;

public class LeftRunningTest {
    private static final long MIN = 60_000L;

    @Test
    public void aGameNobodyIsConnectedToIsLeftRunning() {
        assertEquals(Kind.LEFT, LeftRunning.kind(true, true, LaptopStatus.Holder.NONE));
        assertEquals("Still running on the PC", LeftRunning.chip(Kind.LEFT));
    }

    @Test
    public void theHolderDecidesTheRest() {
        assertEquals(Kind.HERE, LeftRunning.kind(true, true, LaptopStatus.Holder.THIS_PHONE));
        assertEquals(Kind.ON_TV, LeftRunning.kind(true, true, LaptopStatus.Holder.TV));
        assertEquals(Kind.OTHER_DEVICE, LeftRunning.kind(true, true, LaptopStatus.Holder.OTHER));
    }

    @Test
    public void nothingIsOfferedWhenItDoesNotRunOrThePcIsSilent() {
        assertEquals(Kind.NONE, LeftRunning.kind(false, true, LaptopStatus.Holder.NONE));
        assertEquals(Kind.NONE, LeftRunning.kind(true, false, LaptopStatus.Holder.THIS_PHONE));
        assertNull(LeftRunning.chip(Kind.NONE));
    }

    @Test
    public void theLineSaysHowLongAgo() {
        long now = 100 * 24 * 60 * MIN;
        assertEquals("You left the stream just now", LeftRunning.leftLine(now - 5_000, now));
        assertEquals("You left the stream 1 minute ago", LeftRunning.leftLine(now - MIN, now));
        assertEquals("You left the stream 12 minutes ago", LeftRunning.leftLine(now - 12 * MIN, now));
        assertEquals("You left the stream 2 hours ago", LeftRunning.leftLine(now - 130 * MIN, now));
        assertEquals("You left the stream 1 day ago", LeftRunning.leftLine(now - 25 * 60 * MIN, now));
        assertEquals("Nobody is connected to it", LeftRunning.leftLine(0, now));
        assertEquals("Nobody is connected to it", LeftRunning.leftLine(now + MIN, now));
    }

    @Test
    public void theDesktopIsNotCalledAGame() {
        assertEquals("The desktop is still open", LeftRunning.cardTitle(true, "Desktop"));
        assertEquals("End desktop", LeftRunning.confirmYes(true));
        assertEquals("Desktop ended", LeftRunning.done(true, "Desktop"));
        assertEquals("Closed Hades on the PC", LeftRunning.done(false, "Hades"));
    }

    @Test
    public void quittingWarnsAboutAnotherDevice() {
        assertTrue(LeftRunning.confirmBody(false, "Hades", Kind.OTHER_DEVICE).contains("another device"));
        assertEquals(GameRunning.quitBody("Hades"), LeftRunning.confirmBody(false, "Hades", Kind.LEFT));
    }
}
