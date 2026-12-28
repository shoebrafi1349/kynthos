package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Round 57: the TV tab's small rules. */
public class TvTabTest {
    @Test
    public void theMiniClockWakesAtTheNextMinute() {
        assertEquals(60_000L, TvTab.msToNextMinute(0));
        assertEquals(1_000L, TvTab.msToNextMinute(59_000L));
        assertEquals(59_999L, TvTab.msToNextMinute(120_001L));
    }

    @Test
    public void theStateLineTellsTheTruth() {
        assertTrue(TvTab.stateWords(TvRemote.State.ON).contains("On the TV now"));
        assertEquals("The TV is off", TvTab.stateWords(TvRemote.State.OFF));
        assertEquals("Can't reach the TV", TvTab.stateWords(TvRemote.State.UNREACHABLE));
    }

    @Test
    public void wirelessDebuggingShowsItsAddressOnlyWhenOn() {
        assertEquals("192.168.1.22:5555", TvTab.adbLine(true, "192.168.1.22"));
        assertEquals("off", TvTab.adbLine(false, "192.168.1.22"));
        assertEquals("on", TvTab.adbLine(true, ""));
    }

    @Test
    public void anAppTileShowsTheFirstLetter() {
        assertEquals("S", TvTab.appLetter("SmartTube"));
        assertEquals("?", TvTab.appLetter("  "));
    }

    @Test
    public void theQuickPanelKeyIsTheRemotesGearKey() {
        assertEquals(176, TvRemote.Key.QUICK.keyCode);
        assertTrue(QuickPanelLogic.isQuickKey(TvRemote.Key.QUICK.keyCode, 0));
    }

    @Test
    public void theAppsRowStartsWithSmartTube() {
        assertEquals("SmartTube", GoogleRemoteKeys.knownApps().get(0).label);
    }
}