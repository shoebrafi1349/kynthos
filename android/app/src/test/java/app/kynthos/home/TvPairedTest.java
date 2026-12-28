package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TvPairedTest {
    @Test
    public void noTvShowsOnlyPlayAndHome() {
        assertArrayEquals(new int[]{0, 2}, TvPaired.visibleTabs(false));
    }

    @Test
    public void pairedTvAddsTheTvTab() {
        assertArrayEquals(new int[]{0, 1, 2}, TvPaired.visibleTabs(true));
    }

    @Test
    public void tvTabRequestWithoutTvLandsOnHome() {
        assertEquals(TvPaired.TAB_HOME, TvPaired.landingTab(TvPaired.TAB_TV, false));
        assertEquals(TvPaired.TAB_TV, TvPaired.landingTab(TvPaired.TAB_TV, true));
        assertEquals(TvPaired.TAB_PLAY, TvPaired.landingTab(TvPaired.TAB_PLAY, false));
    }

    @Test
    public void cardShowsOnlyWithNoTvAndNotClosed() {
        assertTrue(TvPaired.cardShown(false, false));
        assertFalse(TvPaired.cardShown(false, true));
        assertFalse(TvPaired.cardShown(true, false));
    }

    @Test
    public void guideButtonNeedsAnAddress() {
        assertFalse(TvPaired.hasGuide(""));
        assertFalse(TvPaired.hasGuide("  "));
        assertFalse(TvPaired.hasGuide(null));
        assertTrue(TvPaired.hasGuide("https://example.org/guide"));
    }
}
