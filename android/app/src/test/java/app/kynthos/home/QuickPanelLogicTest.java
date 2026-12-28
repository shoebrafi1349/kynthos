package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

public class QuickPanelLogicTest {
    @Test
    public void tilesFollowTheApprovedOrderAndHaveNoGoogleHome() {
        assertEquals(Arrays.asList("switch_home", "all_apps", "kynthos_settings", "pc_sleep_wake", "pc_shutdown",
                "pc_volume", "tv_volume", "inputs", "picture", "sound", "wifi", "bluetooth", "controllers",
                "sleep_timer", "accessibility", "power"),
                QuickPanelLogic.keys(QuickPanelLogic.tiles()));
    }

    @Test
    public void rightAndLeftStayInsideTheirRow() {
        assertEquals(1, QuickPanelLogic.move(0, QuickPanelLogic.RIGHT, 12));
        assertEquals(1, QuickPanelLogic.move(1, QuickPanelLogic.RIGHT, 12));
        assertEquals(0, QuickPanelLogic.move(1, QuickPanelLogic.LEFT, 12));
        assertEquals(2, QuickPanelLogic.move(2, QuickPanelLogic.LEFT, 12));
    }

    @Test
    public void downAndUpMoveByTwoAndUpFromTheTopRowReachesTheGear() {
        assertEquals(4, QuickPanelLogic.move(2, QuickPanelLogic.DOWN, 12));
        assertEquals(2, QuickPanelLogic.move(4, QuickPanelLogic.UP, 12));
        assertEquals(QuickPanelLogic.GEAR, QuickPanelLogic.move(1, QuickPanelLogic.UP, 12));
        assertEquals(0, QuickPanelLogic.move(QuickPanelLogic.GEAR, QuickPanelLogic.DOWN, 12));
        assertEquals(QuickPanelLogic.GEAR, QuickPanelLogic.move(QuickPanelLogic.GEAR, QuickPanelLogic.LEFT, 12));
    }

    @Test
    public void downFromTheLastRowStaysAndAShortLastRowIsReached() {
        assertEquals(11, QuickPanelLogic.move(11, QuickPanelLogic.DOWN, 12));
        // Five tiles: row 2 holds only tile 4.
        assertEquals(4, QuickPanelLogic.move(3, QuickPanelLogic.DOWN, 5));
        assertEquals(4, QuickPanelLogic.move(4, QuickPanelLogic.DOWN, 5));
        assertEquals(4, QuickPanelLogic.move(4, QuickPanelLogic.RIGHT, 5));
    }

    @Test
    public void sleepTimerWalksThroughTheStepsAndWrapsToOff() {
        int m = 0;
        int[] seen = new int[7];
        for (int i = 0; i < seen.length; i++) {
            m = QuickPanelLogic.nextSleepMinutes(m);
            seen[i] = m;
        }
        assertEquals(Arrays.toString(new int[]{15, 30, 60, 90, 120, 0, 15}), Arrays.toString(seen));
    }

    @Test
    public void sleepTimerRoundsAMinutesLeftBetweenStepsUp() {
        assertEquals(30, QuickPanelLogic.nextSleepMinutes(22));
        assertEquals("off", QuickPanelLogic.sleepLabel(0));
        assertEquals("in 30 min", QuickPanelLogic.sleepLabel(30));
    }

    @Test
    public void stockHomeCountsAsOffOnlyWhenDisabled() {
        assertFalse(QuickPanelLogic.isStockDisabled(0));
        assertFalse(QuickPanelLogic.isStockDisabled(1));
        assertTrue(QuickPanelLogic.isStockDisabled(2));
        assertTrue(QuickPanelLogic.isStockDisabled(3));
    }

    @Test
    public void quickKeysAreTheSharpScanCodeAndSettings() {
        assertTrue(QuickPanelLogic.isQuickKey(0, 0x000c009f));
        assertTrue(QuickPanelLogic.isQuickKey(176, 0));
        assertTrue(QuickPanelLogic.isQuickKey(0, 240));
        assertTrue(QuickPanelLogic.isQuickKey(83, 240));
        assertFalse(QuickPanelLogic.isQuickKey(66, 28));
        assertFalse(QuickPanelLogic.isQuickKey(66, 240));
    }

    @Test
    public void clockLinesMatchTheMockUp() {
        assertEquals("Wednesday, 4 November", QuickPanelLogic.dateLine(3, 4, 10));
        assertEquals("7:20 pm", QuickPanelLogic.timeLine(19, 20));
        assertEquals("12:05 am", QuickPanelLogic.timeLine(0, 5));
        assertEquals("12:00 pm", QuickPanelLogic.timeLine(12, 0));
    }

    @Test
    public void streamingAddsANowStreamingSectionOnTop() {
        java.util.List<QuickPanelLogic.Item> t = QuickPanelLogic.tiles(true);
        assertEquals("stream_back", t.get(0).key);
        assertEquals(QuickPanelLogic.tiles(false).size() + 3, t.size());
    }

    @Test
    public void sectionsStartNewRowsAndFocusMovesOverThem() {
        java.util.List<QuickPanelLogic.Item> t = QuickPanelLogic.tiles(false);
        java.util.List<int[]> rows = QuickPanelLogic.rows(t);
        // Kynthos has three tiles: a row of two, then a row of one; the PC section starts a new row.
        assertEquals(2, rows.get(0).length);
        assertEquals(1, rows.get(1).length);
        assertEquals(3, rows.get(2)[0]);
        assertEquals(2, QuickPanelLogic.move(0, QuickPanelLogic.DOWN, rows));
        assertEquals(3, QuickPanelLogic.move(2, QuickPanelLogic.DOWN, rows));
        assertEquals(QuickPanelLogic.GEAR, QuickPanelLogic.move(0, QuickPanelLogic.UP, rows));
        assertEquals(2, QuickPanelLogic.move(2, QuickPanelLogic.RIGHT, rows));
    }

    @Test
    public void wideTilesTakeAWholeRow() {
        java.util.List<QuickPanelLogic.Item> t = QuickPanelLogic.tiles(false);
        java.util.List<int[]> rows = QuickPanelLogic.rows(t);
        for (int[] row : rows) {
            for (int k : row) {
                if (t.get(k).wide) assertEquals(1, row.length);
            }
        }
        // The volume line is the first row of This TV and the last tile, TV power, is alone too.
        int vol = QuickPanelLogic.keys(t).indexOf("tv_volume");
        assertTrue(t.get(vol).wide);
        assertTrue(t.get(QuickPanelLogic.keys(t).indexOf("power")).wide);
        assertTrue(t.get(QuickPanelLogic.keys(t).indexOf("kynthos_settings")).wide);
    }

    @Test
    public void everyTileSitsInExactlyOneRow() {
        for (boolean streaming : new boolean[]{false, true}) {
            java.util.List<QuickPanelLogic.Item> t = QuickPanelLogic.tiles(streaming);
            int count = 0;
            for (int[] row : QuickPanelLogic.rows(t)) count += row.length;
            assertEquals(t.size(), count);
        }
    }

    @Test
    public void noticesAreEmptyUnlessTheSleepTimerIsOn() {
        assertTrue(QuickPanelLogic.notices(0).isEmpty());
        assertEquals(1, QuickPanelLogic.notices(25).size());
    }

    @Test
    public void tvVolumeStepsByAboutATwentiethAndStaysInRange() {
        assertEquals(5, QuickPanelLogic.tvVolumeStep(0, 100, QuickPanelLogic.RIGHT));
        assertEquals(100, QuickPanelLogic.tvVolumeStep(98, 100, QuickPanelLogic.RIGHT));
        assertEquals(0, QuickPanelLogic.tvVolumeStep(2, 100, QuickPanelLogic.LEFT));
        assertEquals(8, QuickPanelLogic.tvVolumeStep(7, 15, QuickPanelLogic.RIGHT));
        assertEquals(7, QuickPanelLogic.tvVolumeStep(7, 15, QuickPanelLogic.UP));
    }

    @Test
    public void timeLineIsTwentyFourHourWhenAsked() {
        assertEquals("19:20", QuickPanelLogic.timeLine(19, 20, true));
        assertEquals("00:05", QuickPanelLogic.timeLine(0, 5, true));
        assertEquals("7:20 pm", QuickPanelLogic.timeLine(19, 20, false));
    }

    @Test
    public void theTvInputRowSitsOnTopWithKynthosAndHdmi1() {
        java.util.List<QuickPanelLogic.Item> t = QuickPanelLogic.tiles(false, false, "");
        assertEquals("input_kynthos", t.get(0).key);
        assertEquals("input_hdmi", t.get(1).key);
        assertEquals("TV input", t.get(0).section);
        assertEquals(QuickPanelLogic.tiles(false).size() + QuickPanelLogic.INPUT_TILES, t.size());
        java.util.List<int[]> rows = QuickPanelLogic.rows(t);
        assertEquals(2, rows.get(0).length);
        assertEquals(0, rows.get(0)[0]);
        assertEquals(1, rows.get(0)[1]);
    }

    @Test
    public void theGreenDotMarksTheCurrentInputAndTheTileUsesTheName() {
        java.util.List<QuickPanelLogic.Item> onKynthos = QuickPanelLogic.tiles(false, false, "Set-top box");
        assertTrue(onKynthos.get(0).current);
        assertFalse(onKynthos.get(1).current);
        assertEquals("Set-top box", onKynthos.get(1).label);
        assertEquals("HDMI 1", onKynthos.get(1).sub);
        java.util.List<QuickPanelLogic.Item> onHdmi = QuickPanelLogic.tiles(false, true, "");
        assertFalse(onHdmi.get(0).current);
        assertTrue(onHdmi.get(1).current);
        assertEquals("HDMI 1", onHdmi.get(1).label);
    }

    @Test
    public void streamingTilesSitBetweenTheInputRowAndTheRest() {
        java.util.List<QuickPanelLogic.Item> t = QuickPanelLogic.tiles(true, false, "");
        assertEquals("stream_back", t.get(QuickPanelLogic.INPUT_TILES).key);
    }

    @Test
    public void kynthosIsHomeWhenItsEntryIsEnabledOrItHoldsTheHomeRole() {
        assertTrue(QuickPanelLogic.isKynthosHome(1, null, "app.kynthos.android"));
        assertTrue(QuickPanelLogic.isKynthosHome(0, "app.kynthos.android", "app.kynthos.android"));
        assertFalse(QuickPanelLogic.isKynthosHome(0, "com.google.android.apps.tv.launcherx", "app.kynthos.android"));
        assertFalse(QuickPanelLogic.isKynthosHome(2, null, "app.kynthos.android"));
        assertFalse(QuickPanelLogic.isKynthosHome(0, null, null));
    }

    @Test
    public void nowStreamingShowsOnlyForThisTvsLiveSession() {
        assertTrue(QuickPanelLogic.isThisTvStream("TV", true, false, "SHARP"));
        assertTrue(QuickPanelLogic.isThisTvStream("Sharp TV", null, null, "sharp tv"));
        assertFalse(QuickPanelLogic.isThisTvStream("Phone", true, false, "Sharp TV"));
        assertFalse(QuickPanelLogic.isThisTvStream("TV", false, false, "Sharp TV"));
        assertFalse(QuickPanelLogic.isThisTvStream("TV", true, true, "Sharp TV"));
        assertFalse(QuickPanelLogic.isThisTvStream("", true, false, "Sharp TV"));
        assertFalse(QuickPanelLogic.isThisTvStream(null, null, null, "Sharp TV"));
    }
}
