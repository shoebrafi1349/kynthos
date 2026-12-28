package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamBadgeTest {
    private static StreamStats.Snapshot snap(float fps, float loss, int rtt) {
        return new StreamStats.Snapshot(fps, fps, fps, rtt, 3f, -1f, loss, 0, 8.5f, 1920, 1080, "HEVC", 60f);
    }

    @Test
    public void theBadgeAppearsOnlyAfterSeveralStrugglingSecondsInARow() {
        StreamBadge.Gate g = new StreamBadge.Gate();
        assertFalse(g.record(true));
        assertFalse(g.record(true));
        assertFalse(g.visible());
        assertTrue(g.record(true));
        assertTrue(g.visible());
    }

    @Test
    public void bannerGateTriggerAndReset() {
        StreamBadge.Gate g = new StreamBadge.Gate();
        assertFalse(g.record(true));
        assertFalse(g.record(true));
        assertFalse(g.visible());
        assertTrue(g.record(true));
        assertTrue(g.visible());
        for (int i = 0; i < 9; i++) {
            g.record(false);
            assertTrue(g.visible());
        }
        g.record(false);
        assertFalse(g.visible());
    }

    @Test
    public void aGoodSecondBreaksTheRunBeforeTheBadgeShows() {
        StreamBadge.Gate g = new StreamBadge.Gate();
        g.record(true);
        g.record(true);
        g.record(false);
        g.record(true);
        assertFalse(g.visible());
    }

    @Test
    public void theBadgeStaysUntilTheStreamHasBeenCalmForAWhile() {
        StreamBadge.Gate g = new StreamBadge.Gate();
        for (int i = 0; i < StreamBadge.SHOW_AFTER; i++) g.record(true);
        for (int i = 0; i < StreamBadge.HIDE_AFTER - 1; i++) g.record(false);
        assertTrue(g.visible());
        g.record(false);
        assertFalse(g.visible());
    }

    @Test
    public void aStreamThatNeverRecoversStillLosesTheBadgeAfterTheCeiling() {
        StreamBadge.Gate g = new StreamBadge.Gate();
        for (int i = 0; i < StreamBadge.SHOW_AFTER; i++) g.record(true);
        assertTrue(g.visible());
        for (int i = 0; i < StreamBadge.SHOW_MAX - 1; i++) g.record(true);
        assertTrue(g.visible());
        g.record(true);
        assertFalse(g.visible());
    }

    @Test
    public void theBadgeStaysAwayForAWhileAfterTheCeilingThenCanReturn() {
        StreamBadge.Gate g = new StreamBadge.Gate();
        for (int i = 0; i < StreamBadge.SHOW_AFTER + StreamBadge.SHOW_MAX; i++) g.record(true);
        assertFalse(g.visible());
        for (int i = 0; i < StreamBadge.QUIET_AFTER_MAX; i++) {
            assertFalse(g.record(true));
            assertFalse(g.visible());
        }
        for (int i = 0; i < StreamBadge.SHOW_AFTER - 1; i++) g.record(true);
        assertTrue(g.record(true));
        assertTrue(g.visible());
    }

    @Test
    public void stateIsGreenAmberOrRed() {
        assertEquals("ok", StreamBadge.state(snap(60, 0f, 14)));
        assertEquals("warn", StreamBadge.state(snap(47, 1.8f, 31)));
        assertEquals("bad", StreamBadge.state(snap(30, 6f, 90)));
    }

    @Test
    public void lostIsShownWithOneDecimal() {
        assertEquals("1.8", StreamBadge.lostText(snap(47, 1.8f, 31)));
    }
}
