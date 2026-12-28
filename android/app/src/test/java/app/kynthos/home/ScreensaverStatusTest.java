package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ScreensaverStatusTest {
    @Test
    public void wantedAndSetReadsOn() {
        assertEquals("Kynthos, on", ScreensaverSetting.statusLine(true, true));
    }

    @Test
    public void wantedButNotSetSaysOneStepLeft() {
        assertEquals("one step left", ScreensaverSetting.statusLine(true, false));
    }

    @Test
    public void notWantedReadsOff() {
        assertEquals("off", ScreensaverSetting.statusLine(false, false));
        assertEquals("off", ScreensaverSetting.statusLine(false, true));
    }
}
