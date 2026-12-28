package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TvTokensTest {
    @Test
    public void informationTextNeverGoesBelowTwentyFourPixels() {
        // 1.25 cq of a 1920 px screen is 24 px.
        assertEquals(24f, TvTokens.INFO_MIN_CQ * 19.2f, 0.01f);
        assertEquals(TvTokens.INFO_MIN_CQ, TvTokens.info(0.85f), 0f);
        assertEquals(1.4f, TvTokens.info(1.4f), 0f);
    }

    @Test
    public void focusMovesInOneHundredFiftyMillisecondsAndSafeMarginIsFivePercent() {
        assertEquals(150, TvTokens.FOCUS_MS);
        assertEquals(5f, TvTokens.SAFE_MARGIN_CQ, 0f);
        assertTrue(TvTokens.TOAST_SHOWN_MS > TvTokens.TOAST_IN_MS);
    }

    @Test
    public void onlyTheCurrentAndNextHeroStayInMemory() {
        assertEquals(2, TvTokens.HERO_KEEP);
    }
}
