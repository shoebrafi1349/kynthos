package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;
import app.kynthos.home.StreamQualityText.Fit;
import app.kynthos.home.StreamQualityText.KynthosNote;

import org.junit.Test;

public class StreamQualityTextTest {
    private static final Step SMOOTH = new Step(720, 30, 3_500);
    private static final Step BALANCED = new Step(720, 60, 8_000);

    @Test
    public void mbpsHasOneDecimalOnlyWhenNeeded() {
        assertEquals("3.5", StreamQualityText.mbps(3_500));
        assertEquals("15", StreamQualityText.mbps(15_000));
        assertEquals("5.4", StreamQualityText.mbps(5_400));
    }

    @Test
    public void theNetworkLineNamesTheNetworkAndTheMeasuredSpeed() {
        assertEquals("You are on mobile data", StreamQualityText.youAreOn(Network.MOBILE));
        assertEquals("You are on your home Wi-Fi", StreamQualityText.youAreOn(Network.HOME));
        assertEquals("about 5.4 Mb/s", StreamQualityText.downlinkText(5_400));
    }

    @Test
    public void anUnknownSpeedSaysSoInsteadOfInventingOne() {
        assertEquals("speed not measured yet", StreamQualityText.downlinkText(0));
        assertEquals("speed not measured yet", StreamQualityText.downlinkText(-5));
    }

    @Test
    public void aCardSummaryGivesResolutionRateAndTopBitrate() {
        assertEquals("Native 720p · 30 fps · up to 3.5 Mb/s", StreamQualityText.capLine(SMOOTH));
        assertEquals("Native 1080p · 60 fps · up to 15 Mb/s", StreamQualityText.capLine(StreamPlan.ladder(false).get(0)));
        assertEquals("1080p · 60 fps · up to 20 Mb/s", StreamQualityText.capLine(StreamPlan.ladder(true).get(0)));
    }

    @Test
    public void everyPresetAndNetworkHasAName() {
        assertEquals("Good", StreamQualityText.presetLabel(Preset.GOOD));
        assertEquals("OK", StreamQualityText.presetLabel(Preset.OK));
        assertEquals("Poor", StreamQualityText.presetLabel(Preset.POOR));
        assertEquals("Very poor", StreamQualityText.presetLabel(Preset.VERY_POOR));
        assertEquals("Home Wi-Fi", StreamQualityText.networkName(Network.HOME));
        assertEquals("Other Wi-Fi", StreamQualityText.networkName(Network.OTHER_WIFI));
        assertEquals("Mobile data", StreamQualityText.networkName(Network.MOBILE));
    }

    @Test
    public void aStepThatFitsTheLinkIsOk() {
        KynthosNote n = StreamQualityText.fit(SMOOTH, 5_400);
        assertEquals(Fit.FITS, n.fit);
        assertEquals("OK", n.word());
        assertEquals("This link carries about 5.4 Mb/s, so 3.5 Mb/s leaves room for dips.", n.text);
    }

    @Test
    public void aStepTheLinkCannotCarryWarnsWithTheRealNumbers() {
        KynthosNote n = StreamQualityText.fit(BALANCED, 5_400);
        assertEquals(Fit.TIGHT, n.fit);
        assertEquals("Tight", n.word());
        assertEquals("This link carries about 5.4 Mb/s, so 8 Mb/s may stutter.", n.text);
    }

    @Test
    public void theFitNoteFollowsTheSeventyPercentRule() {
        // 70 % of 5 Mb/s is 3.5: exactly 3.5 still fits, 4 does not.
        assertEquals(Fit.FITS, StreamQualityText.fit(new Step(720, 30, 3_500), 5_000).fit);
        assertEquals(Fit.TIGHT, StreamQualityText.fit(new Step(720, 30, 4_000), 5_000).fit);
    }

    @Test
    public void withNoMeasurementTheFitNoteIsUnknownNotOk() {
        KynthosNote n = StreamQualityText.fit(BALANCED, 0);
        assertEquals(Fit.UNKNOWN, n.fit);
        assertEquals("?", n.word());
        assertTrue(n.text.contains("not measured yet"));
    }

    @Test
    public void thePillAndTheToastNameTheStep() {
        assertEquals("Native 720p 30", StreamQualityText.pillStep(SMOOTH));
        assertEquals("1080p 60", StreamQualityText.pillStep(StreamPlan.ladder(true).get(0)));
        assertEquals("Slow connection. Next stream starts at Native 720p · 30 · 3.5 Mbps.", StreamQualityText.stepDownMessage(SMOOTH));
    }

    @Test
    public void stepDownMessageGeneration() {
        Step s = new Step(720, 30, 3_500, StreamPlan.Shape.NATIVE);
        assertEquals("Lowered to Native 720p · 30 · 3.5 Mbps.", StreamQualityText.fixStreamToast(s));
        assertEquals("Already on the smoothest picture. Try moving closer to the router.", StreamQualityText.alreadySmoothestText());
    }

    @Test
    public void noWordHasAnEmDash() {
        for (Preset p : Preset.values()) {
            assertFalse(StreamQualityText.presetLabel(p).contains(String.valueOf((char) 0x2014)));
        }
        for (Network n : Network.values()) {
            assertFalse(StreamQualityText.youAreOn(n).contains(String.valueOf((char) 0x2014)));
            assertFalse(StreamQualityText.networkName(n).contains(String.valueOf((char) 0x2014)));
        }
        assertFalse(StreamQualityText.stepDownMessage(SMOOTH).contains(String.valueOf((char) 0x2014)));
        assertFalse(StreamQualityText.fixStreamToast(SMOOTH).contains(String.valueOf((char) 0x2014)));
        assertFalse(StreamQualityText.alreadySmoothestText().contains(String.valueOf((char) 0x2014)));
        assertFalse(StreamQualityText.fit(BALANCED, 5_400).text.contains(String.valueOf((char) 0x2014)));
    }

    @Test
    public void theTvLineAppearsOnlyWhenTheSpeedIsKnown() {
        assertEquals("This connection carries about 38 Mb/s", StreamQualityText.tvLinkLine(38_000));
        assertEquals(null, StreamQualityText.tvLinkLine(0));
    }

    @Test
    public void aChangeIsPendingOnlyWhenTheNextStartDiffersFromTheRunningStream() {
        assertTrue(StreamQualityText.isPending(SMOOTH, BALANCED));
        assertFalse(StreamQualityText.isPending(SMOOTH, SMOOTH));
        assertFalse(StreamQualityText.isPending(SMOOTH, null));
    }

    @Test
    public void applyIsOfferedWheneverTheNextStartDiffersFromTheRunningStep() {
        assertTrue(StreamQualityText.applyOffered(SMOOTH, BALANCED, false));
        assertTrue(StreamQualityText.applyOffered(SMOOTH, BALANCED, true));
        assertFalse(StreamQualityText.applyOffered(BALANCED, BALANCED, true));
    }

    @Test
    public void applyStaysAfterAPickEvenWhenTheStreamReportedNoStep() {
        assertTrue(StreamQualityText.applyOffered(SMOOTH, null, true));
        assertFalse(StreamQualityText.applyOffered(SMOOTH, null, false));
    }

    @Test
    public void thePickerLineSaysWhatEachChoiceMeans() {
        assertEquals("1080p · 60 · 30 Mb/s", StreamQualityText.valuesLine(Preset.GOOD, new Step(1080, 60, 30_000)));
        assertEquals("720p · 30 · 3.5 Mb/s", StreamQualityText.valuesLine(Preset.POOR, new Step(720, 30, 3_500)));
        assertEquals("360p · 30 · 0.8 Mb/s", StreamQualityText.valuesLine(Preset.VERY_POOR,
                StreamPlan.defaultStep(ScreenType.Type.PHONE, Preset.VERY_POOR)));
        assertEquals("4K · 60 · 55 Mb/s", StreamQualityText.valuesLine(Preset.GOOD, new Step(2160, 60, 55_000, StreamPlan.Shape.STANDARD)));
        assertTrue(StreamQualityText.hasFixedValues(Preset.OK));
        assertTrue(StreamQualityText.hasFixedValues(Preset.GOOD));
        assertTrue(StreamQualityText.hasFixedValues(Preset.POOR));
        assertTrue(StreamQualityText.hasFixedValues(Preset.VERY_POOR));
    }

    @Test
    public void applyIsNotOfferedWithNoNextStep() {
        assertFalse(StreamQualityText.applyOffered(null, BALANCED, true));
    }
}
