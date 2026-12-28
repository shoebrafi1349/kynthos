package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import java.util.List;

import org.junit.Test;

public class StreamCustomTest {
    private static final Step BASE = new Step(720, 30, 3_500);

    @Test
    public void theScreenStartsFromTheCustomStepOrElseTheCap() {
        Step custom = new Step(540, 60, 4_000);
        assertEquals(custom, StreamCustom.initial(custom, BASE));
        assertEquals(BASE, StreamCustom.initial(null, BASE));
    }

    @Test
    public void eachChoiceBuildsANewStepAndLeavesTheOldOneAlone() {
        Step taller = StreamCustom.withSize(BASE, StreamCustom.SIZES[1]);
        assertEquals(new Step(1080, 30, 3_500), taller);
        Step wide = StreamCustom.withSize(BASE, StreamCustom.TV_SIZES[0]);
        assertEquals(new Step(1080, 30, 3_500, Shape.STANDARD), wide);
        assertEquals(new Step(720, 60, 3_500), StreamCustom.withFps(BASE, 60));
        assertEquals(Shape.STANDARD, StreamCustom.withFps(wide, 60).shape);
        assertEquals(Shape.STANDARD, StreamCustom.withKbps(wide, 6_000).shape);
        assertEquals(new Step(720, 30, 6_000), StreamCustom.withKbps(BASE, 6_000));
        assertEquals(new Step(720, 30, 3_500), BASE);
    }

    @Test
    public void thePhoneOffersOnlyItsOwnShapeFrom1440Down() {
        String[] expected = {"Native 1440p", "Native 1080p", "Native 720p", "540p", "480p", "360p"};
        assertEquals(expected.length, StreamCustom.SIZES.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], StreamCustom.SIZES[i].label());
            assertEquals(Shape.NATIVE, StreamCustom.SIZES[i].shape);
        }
    }

    @Test
    public void theOfferedRatesAreSixtyFortyFiveAndThirty() {
        assertEquals(3, StreamCustom.FPS.length);
        assertEquals(60, StreamCustom.FPS[0]);
        assertEquals(45, StreamCustom.FPS[1]);
        assertEquals(30, StreamCustom.FPS[2]);
    }

    @Test
    public void everyHeightOffersThirtyFortyFiveAndSixtyExceptFourK() {
        assertEquals(3, StreamCustom.fpsChoices(1080).length);
        assertEquals(45, StreamCustom.fpsChoices(720)[1]);
        assertEquals(3, StreamCustom.fpsChoices(1440).length);
        assertEquals(1, StreamCustom.fpsChoices(2160).length);
        assertEquals(30, StreamCustom.fpsChoices(2160)[0]);
    }

    @Test
    public void theRateListIsACopyThatCannotBeChangedThroughTheChoices() {
        StreamCustom.fpsChoices(1080)[0] = 1;
        assertEquals(60, StreamCustom.FPS[0]);
        assertEquals(60, StreamCustom.fpsChoices(1080)[0]);
    }

    @Test
    public void fourKLocksTheRateToThirty() {
        Step wide = new Step(1080, 60, 20_000, Shape.STANDARD);
        Step fourK = StreamCustom.withSize(wide, new StreamCustom.Size(StreamPlan.FOUR_K, Shape.STANDARD));
        assertEquals(2160, fourK.height);
        assertEquals(30, fourK.fps);
        assertEquals(20_000, fourK.kbps);
        // Asking for 60 on a 4K step changes nothing.
        assertEquals(30, StreamCustom.withFps(fourK, 60).fps);
        assertEquals(30, StreamCustom.withFps(fourK, 45).fps);
        // Leaving 4K keeps the 30 it was locked to; the person picks the rate again.
        Step back = StreamCustom.withSize(fourK, StreamCustom.TV_SIZES[0]);
        assertEquals(1080, back.height);
        assertEquals(30, back.fps);
        assertEquals(60, StreamCustom.withFps(back, 60).fps);
    }

    @Test
    public void fortyFiveFpsIsASavedStepLikeAnyOther() {
        Step s = StreamCustom.withFps(BASE, 45);
        assertEquals(new Step(720, 45, 3_500), s);
        assertEquals(s, Step.parse(s.serialize()));
    }

    @Test
    public void theTvOffersSixteenByNineSizesOnly() {
        List<StreamCustom.Size> tv = StreamCustom.tvSizes();
        String[] expected = {"1080p", "720p", "540p", "480p", "360p"};
        assertEquals(expected.length, tv.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], tv.get(i).label());
            assertEquals(Shape.STANDARD, tv.get(i).shape);
        }
    }

    @Test
    public void aSizeChipMatchesTheTvsStandardStepsNotNativeOnes() {
        assertTrue(StreamCustom.TV_SIZES[0].matches(new Step(1080, 60, 20_000, Shape.STANDARD)));
        assertTrue(!StreamCustom.TV_SIZES[0].matches(new Step(1080, 60, 20_000)));
    }

    @Test
    public void theRemoteNudgesTheBitrateOneSliderPositionAndStopsAtTheEnds() {
        assertEquals(1_200, StreamCustom.nudgeKbps(1_000, 1));
        assertEquals(1_500, StreamCustom.nudgeKbps(1_200, 1));
        assertEquals(11_500, StreamCustom.nudgeKbps(11_000, 1));
        assertEquals(10_500, StreamCustom.nudgeKbps(11_000, -1));
        assertEquals(StreamCustom.MAX_KBPS, StreamCustom.nudgeKbps(StreamCustom.MAX_KBPS, 1));
        assertEquals(StreamQuality.MIN_KBPS, StreamCustom.nudgeKbps(StreamQuality.MIN_KBPS, -1));
        assertEquals(11_000, StreamCustom.nudgeKbps(11_000, 0));
    }

    @Test
    public void theSliderStillTopsOutAtFortyMegabits() {
        assertEquals(40_000, StreamCustom.MAX_KBPS);
    }

    @Test
    public void sizesTallerThanTheScreenAreNotOffered() {
        assertEquals(5, StreamCustom.sizes(1080).size());
        assertEquals(6, StreamCustom.sizes(1440).size());
        assertEquals(6, StreamCustom.sizes(0).size()); // no limit
        List<StreamCustom.Size> small = StreamCustom.sizes(720); // Note 20 override, 720-wide phones
        assertEquals(4, small.size());
        assertEquals("Native 720p", small.get(0).label());
        assertEquals("480p", small.get(2).label());
        assertEquals("360p", small.get(3).label());
        assertEquals("360p", StreamCustom.sizes(100).get(0).label()); // the smallest always stays
    }

    @Test
    public void aChipMatchesAStepBySizeAndShape() {
        assertTrue(StreamCustom.SIZES[2].matches(new Step(720, 60, 8_000)));
        assertTrue(!StreamCustom.SIZES[2].matches(new Step(720, 60, 8_000, Shape.STANDARD)));
        assertTrue(StreamCustom.TV_SIZES[1].matches(new Step(720, 60, 8_000, Shape.STANDARD)));
    }

    @Test
    public void theBitrateStaysInsideTheSliderRange() {
        assertEquals(StreamQuality.MIN_KBPS, StreamCustom.clampKbps(100));
        assertEquals(StreamCustom.MAX_KBPS, StreamCustom.clampKbps(900_000));
        assertEquals(StreamQuality.MIN_KBPS, StreamCustom.withKbps(BASE, 0).kbps);
    }

    @Test
    public void theSliderMapsPositionsToHalfMegabitSteps() {
        assertEquals(StreamQuality.MIN_KBPS, StreamCustom.progressToKbps(0));
        assertEquals(StreamCustom.MAX_KBPS, StreamCustom.progressToKbps(StreamCustom.sliderMax()));
        assertEquals(3_500, StreamCustom.progressToKbps(6));
        assertEquals(6, StreamCustom.kbpsToProgress(3_500));
        for (int p = 0; p <= StreamCustom.sliderMax(); p++) {
            assertEquals(p, StreamCustom.kbpsToProgress(StreamCustom.progressToKbps(p)));
        }
    }

    @Test
    public void theThreeSixtyPRungShowsItsExactLabelOnTheSlider() {
        // 360p is 1.2 Mb/s: the slider has a position for it, so the label is "1.2" and a touch keeps 1200.
        int at = StreamCustom.kbpsToProgress(1_200);
        assertEquals(1_200, StreamCustom.progressToKbps(at));
        assertEquals("1.2", StreamQualityText.mbps(StreamCustom.progressToKbps(at)));
        assertEquals(1_200, StreamCustom.withKbps(new Step(360, 30, 1_200), StreamCustom.progressToKbps(at)).kbps);
    }

    @Test
    public void everySliderLabelIsExactForItsPosition() {
        int previous = 0;
        for (int p = 0; p <= StreamCustom.sliderMax(); p++) {
            int kbps = StreamCustom.progressToKbps(p);
            assertTrue(kbps > previous);
            previous = kbps;
        }
        assertEquals(1_000, StreamCustom.progressToKbps(0));
        assertEquals(1_500, StreamCustom.progressToKbps(2));
    }

    @Test
    public void backReturnsToThePresetOrTheNetworksDefault() {
        assertEquals(Preset.POOR, StreamCustom.backTo(Preset.POOR, Network.MOBILE));
        assertEquals(Preset.GOOD, StreamCustom.backTo(null, Network.HOME));
        assertEquals(Preset.OK, StreamCustom.backTo(null, Network.OTHER_WIFI));
    }
}
