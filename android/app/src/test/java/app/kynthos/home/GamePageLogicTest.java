package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GamePageLogicTest {
    @Test
    public void focusedCoverMeasurementsMatchTunedValues() {
        float expectedWidth = 20f * 1.06f; // 21.2
        assertEquals(expectedWidth, GamePageLogic.focusedCoverWidthCq(), 0.001f);
        float expectedHeight = expectedWidth * 430f / 920f;
        assertEquals(expectedHeight, GamePageLogic.focusedCoverHeightCq(), 0.001f);
    }

    @Test
    public void squareSizesFallOffWithDistance() {
        float adj = GamePageLogic.squareSizeCq(1);
        float far = GamePageLogic.squareSizeCq(2);
        assertEquals(5.4f * 1.22f, adj, 0.001f);
        assertEquals(3.6f * 1.22f, far, 0.001f);
        assertTrue(adj > far);
        assertEquals(0.90f, GamePageLogic.squareOpacity(1), 0.001f);
        assertEquals(0.55f, GamePageLogic.squareOpacity(2), 0.001f);
    }

    @Test
    public void miniSquareDetectionFollowsMockupThreshold() {
        assertFalse(GamePageLogic.isMiniSquare(5.4f * 1.22f));
        assertTrue(GamePageLogic.isMiniSquare(3.6f * 1.22f));
        assertTrue(GamePageLogic.isMiniSquare(4.4f));
        assertFalse(GamePageLogic.isMiniSquare(6.2f));
    }

    @Test
    public void textMinimumFloorEnforced() {
        assertEquals(1.25f, GamePageLogic.clampTextMin(0.76f), 0.001f);
        assertEquals(1.25f, GamePageLogic.clampTextMin(1.0f), 0.001f);
        assertEquals(1.50f, GamePageLogic.clampTextMin(1.50f), 0.001f);
    }

    @Test
    public void gameDetailsCoverMeasuresTunedValues() {
        float expectedWidth = 17f * 1.6f; // 27.2
        assertEquals(expectedWidth, GamePageLogic.detailsCoverWidthCq(), 0.001f);
        float expectedHeight = expectedWidth * 430f / 920f;
        assertEquals(expectedHeight, GamePageLogic.detailsCoverHeightCq(), 0.001f);
    }

    @Test
    public void slotMeasurementsMatchMockup() {
        assertEquals(GamePageLogic.focusedCoverWidthCq(), GamePageLogic.slotWidthCq(0), 0.001f);
        assertEquals(GamePageLogic.focusedCoverHeightCq(), GamePageLogic.slotHeightCq(0), 0.001f);
        assertEquals(6.2f, GamePageLogic.slotWidthCq(1), 0.001f);
        assertEquals(6.2f, GamePageLogic.slotHeightCq(1), 0.001f);
        assertEquals(4.4f, GamePageLogic.slotWidthCq(2), 0.001f);
        assertEquals(3.4f, GamePageLogic.slotWidthCq(3), 0.001f);

        assertEquals(1.0f, GamePageLogic.slotOpacity(0), 0.001f);
        assertEquals(0.72f, GamePageLogic.slotOpacity(1), 0.001f);
        assertEquals(0.45f, GamePageLogic.slotOpacity(2), 0.001f);
        assertEquals(0.20f, GamePageLogic.slotOpacity(3), 0.001f);
    }

    @Test
    // Positions for the 56.25cqw tall screen with the focused cover centred.
    public void slotTopPositioningMatchesMockup() {
        assertEquals(23.1f, GamePageLogic.slotTopCq(0), 0.001f);
        assertEquals(15.9f, GamePageLogic.slotTopCq(-1), 0.001f);
        assertEquals(34.0f, GamePageLogic.slotTopCq(1), 0.001f);
        assertEquals(10.5f, GamePageLogic.slotTopCq(-2), 0.001f);
        assertEquals(41.2f, GamePageLogic.slotTopCq(2), 0.001f);
    }

    @Test
    public void determineStatePrioritizesCorrectly() {
        assertEquals(GamePageLogic.CoverState.RUNNING,
                GamePageLogic.determineState(true, false, false, false));
        assertEquals(GamePageLogic.CoverState.NOT_INSTALLED,
                GamePageLogic.determineState(false, false, true, false));
        assertEquals(GamePageLogic.CoverState.RECENT,
                GamePageLogic.determineState(false, true, true, true));
        assertEquals(GamePageLogic.CoverState.NEW_GAME,
                GamePageLogic.determineState(false, true, false, false));
        assertEquals(GamePageLogic.CoverState.NONE,
                GamePageLogic.determineState(false, true, true, false));
    }

    @Test
    public void parseIsoTimestampWithoutUtcConversion() {
        long epoch = 1700000000000L;
        assertEquals(epoch, GamePageLogic.parseIsoTimestamp("1700000000000"));
        assertEquals(0L, GamePageLogic.parseIsoTimestamp(null));
        assertEquals(0L, GamePageLogic.parseIsoTimestamp(""));
        assertEquals(0L, GamePageLogic.parseIsoTimestamp("not-a-date"));

        long parsed = GamePageLogic.parseIsoTimestamp("2026-11-04T03:00:00Z");
        assertTrue(parsed > 0L);
    }

    @Test
    public void toastGamePageLabelConstantMatchesApprovedString() {
        assertEquals("Game page", GamePageLogic.TOAST_GAME_PAGE_LABEL);
    }

    @Test
    public void recentPlayedWithinTwoDays() {
        long now = 100_000_000L;
        long recentTime = now - (3L * 3600L * 1000L); // 3 hours ago
        long oldTime = now - (3L * 24L * 3600L * 1000L); // 3 days ago

        assertTrue(GamePageLogic.isRecent(now, recentTime));
        assertFalse(GamePageLogic.isRecent(now, oldTime));
        assertEquals("3h ago", GamePageLogic.recentFooter(now, recentTime));
        assertNull(GamePageLogic.recentFooter(now, oldTime));
    }

    @Test
    public void timesFromThePcAreUtcWhereverTheTvIs() {
        java.util.TimeZone before = java.util.TimeZone.getDefault();
        try {
            for (String zone : new String[]{"Asia/Kolkata", "UTC", "America/New_York"}) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone));
                assertEquals(1798453862000L, GamePageLogic.parseIsoTimestamp("2026-12-28T10:31:02.123Z"));
                assertEquals(1798453862000L, GamePageLogic.parseIsoTimestamp("2026-12-28T10:31:02+00:00"));
            }
        } finally {
            java.util.TimeZone.setDefault(before);
        }
    }

    @Test
    public void recentFooterFormatsMinutesHoursDays() {
        long now = 500_000_000L;
        assertEquals("45m ago", GamePageLogic.recentFooter(now, now - 45L * 60L * 1000L));
        assertEquals("2h ago", GamePageLogic.recentFooter(now, now - 2L * 3600L * 1000L));
        assertEquals("1d ago", GamePageLogic.recentFooter(now, now - 25L * 3600L * 1000L));
    }

    @Test
    public void hoursPlayedFormatting() {
        assertEquals("83 h", GamePageLogic.hoursPlayed(83L * 3600L));
        assertEquals("8 h", GamePageLogic.hoursPlayed(7L * 3600L + 56L * 60L));
        assertEquals("7 h", GamePageLogic.hoursPlayed(7L * 3600L + 20L * 60L));
        assertEquals("59 min", GamePageLogic.hoursPlayed(59L * 60L + 50L));
        assertEquals("45 min", GamePageLogic.hoursPlayed(45L * 60L));
        assertEquals("", GamePageLogic.hoursPlayed(0L));
    }

    // Round 50: Games home wraps around

    @Test
    public void shortListsDoNotWrap() {
        assertFalse(GamePageLogic.canWrap(7));
        assertTrue(GamePageLogic.canWrap(8));
        assertEquals(-1, GamePageLogic.nextIndex(0, -1, 7));
        assertEquals(-1, GamePageLogic.nextIndex(6, 1, 7));
        assertEquals(-3, GamePageLogic.distance(0, 3, 7));
        assertFalse(GamePageLogic.stepWraps(6, 1, 7));
    }

    @Test
    public void stepsGoRoundTheEndsOfALongList() {
        assertEquals(0, GamePageLogic.nextIndex(7, 1, 8));
        assertEquals(7, GamePageLogic.nextIndex(0, -1, 8));
        assertEquals(4, GamePageLogic.nextIndex(3, 1, 8));
        assertTrue(GamePageLogic.stepWraps(7, 1, 8));
        assertTrue(GamePageLogic.stepWraps(0, -1, 8));
        assertFalse(GamePageLogic.stepWraps(3, 1, 8));
    }

    @Test
    public void distanceIsTheShortWayRoundWithOneParkedCover() {
        int n = 8;
        // focused on the last game: the first game is one step below, the one before last is above
        assertEquals(0, GamePageLogic.distance(7, 7, n));
        assertEquals(1, GamePageLogic.distance(0, 7, n));
        assertEquals(-1, GamePageLogic.distance(6, 7, n));
        assertEquals(3, GamePageLogic.distance(2, 7, n));
        // every cover gets a different slot in -4..3, so exactly one is parked at -4
        for (int sel = 0; sel < n; sel++) {
            boolean[] seen = new boolean[8];
            for (int i = 0; i < n; i++) {
                int d = GamePageLogic.distance(i, sel, n);
                assertTrue(d >= -4 && d <= 3);
                assertFalse(seen[d + 4]);
                seen[d + 4] = true;
            }
            assertEquals(-4, GamePageLogic.distance(Math.floorMod(sel - 4, n), sel, n));
        }
        // a longer list still keeps the slots -4..3 for the near covers
        assertEquals(3, GamePageLogic.distance(3, 0, 20));
        assertEquals(-4, GamePageLogic.distance(16, 0, 20));
    }

    @Test
    public void onlyTheCoverGoingRoundTheBackJumps() {
        assertTrue(GamePageLogic.jumpedRoundBack(-4, 3, 8));
        assertTrue(GamePageLogic.jumpedRoundBack(3, -4, 8));
        assertFalse(GamePageLogic.jumpedRoundBack(0, 1, 8));
        assertFalse(GamePageLogic.jumpedRoundBack(-3, -4, 8));
        // OK on a cover three slots away moves every cover by three: that still glides
        assertFalse(GamePageLogic.jumpedRoundBack(0, 3, 8));
        assertFalse(GamePageLogic.jumpedRoundBack(-3, 0, 8));
        assertFalse(GamePageLogic.jumpedRoundBack(Integer.MAX_VALUE, 2, 8));
        // a list that does not wrap never jumps
        assertFalse(GamePageLogic.jumpedRoundBack(-4, 3, 7));
    }
}
