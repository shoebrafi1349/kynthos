package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StatusLayoutTest {
    // The launcher's carousel: slot widths, the gap, the centre slot and the focused scale.
    private static final float[][] SLOT = {{8.7f}, {10.2f}, {17.25f}, {10.2f}, {8.7f}};
    private static final float GAP = 1.65f;
    private static final int CENTRE = 2;
    private static final float SCALE = 1.1f;
    private static final float START = 4f;

    @Test
    public void focusedPosterLeftEdgeCountsTheGrowFromTheScale() {
        float plain = START + 8.7f + GAP + 10.2f + GAP;
        float left = StatusLayout.posterLeftCq(SLOT, CENTRE, GAP, START, SCALE);
        assertEquals(plain - 17.25f * 0.05f, left, 0.001f);
    }

    @Test
    public void statusLineEndsLeftOfTheFocusedPoster() {
        float left = StatusLayout.posterLeftCq(SLOT, CENTRE, GAP, START, SCALE);
        float width = StatusLayout.lineWidthCq(left);
        assertTrue(START + width < left);
        assertTrue(left - (START + width) >= StatusLayout.POSTER_GAP_CQ - 0.001f);
    }

    @Test
    public void lineWidthIsCappedAtAboutTwentyTwoPercent() {
        assertEquals(StatusLayout.MAX_LINE_CQ, StatusLayout.lineWidthCq(80f), 0.001f);
        assertEquals(22f, StatusLayout.MAX_LINE_CQ, 0.001f);
    }

    @Test
    public void aPosterVeryNearTheEdgeStillLeavesAReadableLine() {
        assertEquals(StatusLayout.MIN_LINE_CQ, StatusLayout.lineWidthCq(START), 0.001f);
    }

    @Test
    public void weatherGetsAShareAndTheNetworkLineTheRest() {
        float group = 20f;
        float w = StatusLayout.weatherMaxCq(group);
        assertEquals(group * StatusLayout.WEATHER_SHARE, w, 0.001f);
        assertTrue(w < group / 2);
    }
}
