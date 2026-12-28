package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class TvInputLogicTest {
    private static final List<Boolean> NONE = Arrays.asList();

    @Test
    public void theSuggestedNamesLeaveOutTheSetTopBox() {
        List<String> names = Arrays.asList(TvInputLogic.SUGGESTED_NAMES);
        assertFalse(names.contains("Set-top box"));
        assertEquals(Arrays.asList("HDMI 1", "PlayStation", "Laptop", "Fire Stick"), names);
    }

    @Test
    public void thePlainNameIsHdmi1AndACustomNameIsKept() {
        assertEquals("HDMI 1", TvInputLogic.label(""));
        assertEquals("HDMI 1", TvInputLogic.label(null));
        assertEquals("HDMI 1", TvInputLogic.label("hdmi 1"));
        assertEquals("Set-top box", TvInputLogic.label("  Set-top box "));
    }

    @Test
    public void theTvLabelWritesJustHdmi1WithoutACustomName() {
        assertEquals("HDMI 1", TvInputLogic.osdText(""));
        assertEquals("HDMI 1", TvInputLogic.osdText("HDMI 1"));
        assertEquals("PlayStation · HDMI 1", TvInputLogic.osdText("PlayStation"));
    }

    @Test
    public void namesLoseControlCharactersAndAreCut() {
        assertEquals("ab", TvInputLogic.cleanName("a\nb"));
        assertEquals(TvInputLogic.NAME_MAX, TvInputLogic.cleanName("x".repeat(60)).length());
    }

    @Test
    public void hdmi1IsFoundByLabelThenTypeThenAnyHdmiLabel() {
        assertEquals(1, TvInputLogic.pickHdmi1(Arrays.asList("AV", "HDMI 1", "HDMI 2"), NONE));
        assertEquals(0, TvInputLogic.pickHdmi1(Arrays.asList("HDMI1 (ARC)", "HDMI 2"), NONE));
        assertEquals(2, TvInputLogic.pickHdmi1(Arrays.asList("AV", "Antenna", "Set-top"), Arrays.asList(false, false, true)));
        assertEquals(1, TvInputLogic.pickHdmi1(Arrays.asList("AV", "HDMI 3"), NONE));
        assertEquals(-1, TvInputLogic.pickHdmi1(Arrays.asList("AV", "Antenna"), NONE));
        assertEquals(-1, TvInputLogic.pickHdmi1(Arrays.asList(), NONE));
    }

    @Test
    public void onlyKnownTargetsAreActedOn() {
        assertTrue(TvInputLogic.isTarget("hdmi1"));
        assertTrue(TvInputLogic.isTarget("kynthos"));
        assertFalse(TvInputLogic.isTarget("hdmi2"));
        assertFalse(TvInputLogic.isTarget(null));
    }

    @Test
    public void theTvLeavesHdmiWhenKynthosComesUpOrAnAppAfterTheGrace() {
        assertFalse(TvInputLogic.stillOnHdmi(false, 0, 10_000, true, false));
        assertTrue(TvInputLogic.stillOnHdmi(true, 0, 1_000, false, false));
        assertTrue(TvInputLogic.stillOnHdmi(true, 0, 60_000, false, true));
        assertFalse(TvInputLogic.stillOnHdmi(true, 0, TvInputLogic.LEAVE_GRACE_MS + 1, false, false));
        assertFalse(TvInputLogic.stillOnHdmi(true, 0, 1_000, true, false));
        assertTrue(TvInputLogic.stillOnHdmi(true, 0, 100, true, false));
    }

    @Test
    public void thePanelFocusStartsOnTheTileThatSwitchesAway() {
        assertEquals(1, TvInputLogic.startTile(false));
        assertEquals(0, TvInputLogic.startTile(true));
        assertEquals("hdmi1", TvInputLogic.stateValue(true));
        assertEquals("kynthos", TvInputLogic.stateValue(false));
    }
}
