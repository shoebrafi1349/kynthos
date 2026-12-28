package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamTvScreensTest {
    private static final StreamPlan.Step TV_GOOD = StreamPlan.defaultStep(ScreenType.Type.TV, StreamPlan.Preset.GOOD);
    private static final StreamPlan.Step TV_OK = StreamPlan.defaultStep(ScreenType.Type.TV, StreamPlan.Preset.OK);
    private static final StreamPlan.Step TV_POOR = StreamPlan.defaultStep(ScreenType.Type.TV, StreamPlan.Preset.POOR);

    @Test
    public void theFourCardsAreTheTvProfilesFromVeryPoorToGood() {
        assertEquals(4, StreamTvScreens.Choice.values().length);
        assertEquals(StreamTvScreens.Choice.VERY_POOR, StreamTvScreens.Choice.values()[0]);
        assertEquals(StreamTvScreens.Choice.POOR, StreamTvScreens.Choice.values()[1]);
        assertEquals(StreamTvScreens.Choice.OK, StreamTvScreens.Choice.values()[2]);
        assertEquals(StreamTvScreens.Choice.GOOD, StreamTvScreens.Choice.values()[3]);

        assertEquals(1_200, StreamTvScreens.Choice.VERY_POOR.step().kbps);
        assertEquals("1.2 Mb/s", StreamTvScreens.Choice.VERY_POOR.rate());
        assertEquals("480p · 30 · 1.2 Mb/s", StreamTvScreens.Choice.VERY_POOR.detail());
        assertEquals("Very poor", StreamTvScreens.Choice.VERY_POOR.label);
        assertEquals(10_000, StreamTvScreens.Choice.POOR.step().kbps);
        assertEquals(24_000, StreamTvScreens.Choice.OK.step().kbps);
        assertEquals(TV_GOOD, StreamTvScreens.Choice.GOOD.step());
        assertEquals("24 Mb/s", StreamTvScreens.Choice.OK.rate());
        assertEquals("720p · 30 · 10 Mb/s", StreamTvScreens.Choice.POOR.detail());
    }

    @Test
    public void aSavedPresetFindsItsCard() {
        assertEquals(StreamTvScreens.Choice.GOOD, StreamTvScreens.choiceOf(StreamPlan.Preset.GOOD));
        assertEquals(StreamTvScreens.Choice.OK, StreamTvScreens.choiceOf(StreamPlan.Preset.OK));
        assertEquals(StreamTvScreens.Choice.POOR, StreamTvScreens.choiceOf(StreamPlan.Preset.POOR));
        assertEquals(StreamTvScreens.Choice.VERY_POOR, StreamTvScreens.choiceOf(StreamPlan.Preset.VERY_POOR));
        assertNull(StreamTvScreens.choiceOf(null));
    }

    @Test
    public void theBestCardThatFitsTheLinkIsRecommended() {
        // 70 % of 90 Mb/s is 63: Good (55) fits.
        assertEquals(StreamTvScreens.Choice.GOOD, StreamTvScreens.recommended(90_000));
        // 70 % of 40 Mb/s is 28: OK (24) fits, Good (55) does not.
        assertEquals(StreamTvScreens.Choice.OK, StreamTvScreens.recommended(40_000));
        // 70 % of 18 Mb/s is 12.6: only Poor (10) fits.
        assertEquals(StreamTvScreens.Choice.POOR, StreamTvScreens.recommended(18_000));
    }

    @Test
    public void aLinkTooSlowForAnyCardRecommendsPoorAndNeverVeryPoor() {
        assertEquals(StreamTvScreens.Choice.POOR, StreamTvScreens.recommended(4_000));
        assertEquals(StreamTvScreens.Choice.POOR, StreamTvScreens.recommended(1_000));
    }

    @Test
    public void nothingIsRecommendedWhileTheLinkSpeedIsUnknown() {
        assertNull(StreamTvScreens.recommended(0));
        assertNull(StreamTvScreens.recommended(-1));
    }

    @Test
    public void theQualityRowNamesTheChoiceOrSaysItWasLowered() {
        assertEquals("OK · 24 Mb/s", StreamTvScreens.qualityValue(StreamTvScreens.Choice.OK, TV_OK));
        assertEquals("Good · 10 Mb/s, lowered", StreamTvScreens.qualityValue(StreamTvScreens.Choice.GOOD, TV_POOR));
        assertEquals("720p · 30 · 3.5 Mb/s", StreamTvScreens.qualityValue(null, StreamPlan.ladder(true).get(8)));
        assertEquals("1080p · 45 · 11 Mb/s", StreamTvScreens.qualityValue(null, StreamPlan.ladder(true).get(3)));
    }

    @Test
    public void theNoteExplainsWhyTheNextStreamStartsLower() {
        String n = StreamTvScreens.autoNote(true, TV_POOR, TV_GOOD);
        assertTrue(n.startsWith("Why not 55?"));
        assertTrue(n.contains("720p · 30 at 10 Mb/s"));
        assertFalse(n.contains(String.valueOf((char) 0x2014)));
    }

    @Test
    public void theNoteIsPlainWhenNothingIsLowered() {
        assertTrue(StreamTvScreens.autoNote(true, null, TV_GOOD).contains("one step at a time"));
        assertTrue(StreamTvScreens.autoNote(false, TV_POOR, TV_GOOD).contains("always starts"));
    }
}
