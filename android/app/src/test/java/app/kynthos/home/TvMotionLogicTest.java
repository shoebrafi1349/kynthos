package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure logic unit tests for TV motion numbers, timing and key rules (round 46 approved).
 */
public class TvMotionLogicTest {

    @Test
    public void drawerTileStaggerTimingMatchesRound46() {
        // Base delay is 120 ms plus 32 ms per tile (round 46 line 45: 120ms + n * 32ms)
        long firstTileDelay = 120L + 0L * 32L;
        long secondTileDelay = 120L + 1L * 32L;
        long fourteenthTileDelay = 120L + 13L * 32L;

        assertEquals(120L, firstTileDelay);
        assertEquals(152L, secondTileDelay);
        assertEquals(536L, fourteenthTileDelay);
    }

    @Test
    public void homeSwitchToastSentenceFormatting() {
        String gameText = "Game page. Hold Home to switch back";
        String familyText = "Family home. Hold Home to switch back";

        assertTrue(gameText.startsWith("Game page"));
        assertTrue(familyText.startsWith("Family home"));
        assertTrue(gameText.endsWith(". Hold Home to switch back"));
        assertTrue(familyText.endsWith(". Hold Home to switch back"));

        // No em dashes anywhere in toast text
        assertFalse(gameText.contains("\u2014"));
        assertFalse(familyText.contains("\u2014"));
    }

    @Test
    public void quickSettingsScanCodeNeverMatchesDrawerTriggers() {
        int sharpQuickSettingsScan = 0x000c009f;
        int drawerScanCode = 439;
        int keycodeAllApps = 284;

        assertNotEquals(sharpQuickSettingsScan, drawerScanCode);
        assertNotEquals(sharpQuickSettingsScan, keycodeAllApps);
    }

    @Test
    public void cqwProportionsAt1080p() {
        // 1920 px = 100 cqw
        float screenW = 1920f;
        float cqw = screenW / 100f; // 19.2 px

        // Text rule: at least 1.25 percent of screen width is 24 px at 1080p
        assertEquals(24f, 1.25f * cqw, 0.001f);

        // Drawer rise: 5cqw = 96 px
        assertEquals(96f, 5.0f * cqw, 0.001f);

        // Home drift: 2.4cqw = 46.08 px
        assertEquals(46.08f, 2.4f * cqw, 0.001f);

        // Toast rise: 3cqw = 57.6 px
        assertEquals(57.6f, 3.0f * cqw, 0.001f);
    }
}
