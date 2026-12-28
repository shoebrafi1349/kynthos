package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

import java.util.List;

public class StreamPlanTest {
    private static final List<Step> PHONE = StreamPlan.ladder(false);
    private static final List<Step> TV = StreamPlan.ladder(true);

    private static Step start(List<Step> ladder, Step cap, Step learned, Step locked, int downlink) {
        return StreamPlan.startStep(ladder, cap, learned, locked, downlink);
    }

    // ------------------------------------------------------------ ladders and presets

    @Test
    public void thePhoneLadderRunsFromBestToLeanest() {
        assertEquals(8, PHONE.size());
        assertEquals(new Step(1080, 60, 15_000), PHONE.get(0));
        assertEquals(new Step(1080, 30, 8_000), PHONE.get(1));
        assertEquals(new Step(720, 60, 8_000), PHONE.get(2));
        assertEquals(new Step(720, 60, 5_000), PHONE.get(3));
        assertEquals(new Step(720, 45, 4_000), PHONE.get(4));
        assertEquals(new Step(720, 30, 3_500), PHONE.get(5));
        assertEquals(new Step(540, 30, 2_500), PHONE.get(6));
        assertEquals(new Step(360, 30, 1_200), PHONE.get(7));
        assertEquals("360p · 30", PHONE.get(7).label());
    }

    @Test
    public void thePhoneGainsTheThirtyAndFortyFiveFrameRateSteps() {
        assertTrue(PHONE.contains(new Step(1080, 30, 8_000)));
        assertTrue(PHONE.contains(new Step(720, 45, 4_000)));
    }

    @Test
    public void thePresetsKeepTheirStepsWhenTheLadderGainsARung() {
        assertEquals(new Step(1080, 60, 25_000), StreamPlan.presetStep(Preset.GOOD, false, null));
        assertEquals(new Step(900, 60, 12_000), StreamPlan.presetStep(Preset.OK, false, null));
        assertEquals(new Step(720, 30, 5_000), StreamPlan.presetStep(Preset.POOR, false, null));
        assertEquals(new Step(360, 30, 800), StreamPlan.presetStep(Preset.VERY_POOR, false, null));
    }

    @Test
    public void aVeryWeakLinkStartsAtThreeSixty() {
        // 70 % of 1.8 Mb/s is 1.26: only 360p30 1.2 fits.
        assertEquals(PHONE.get(7), StreamPlan.linkStep(PHONE, 1_800));
        assertEquals(PHONE.get(7), StreamPlan.startStep(PHONE, PHONE.get(0), null, null, 1_800));
        // 70 % of 3.7 Mb/s is 2.59: 540p30 2.5 still fits and is richer.
        assertEquals(PHONE.get(6), StreamPlan.linkStep(PHONE, 3_700));
    }

    @Test
    public void theTvLadderRunsFromBestToLeanest() {
        assertEquals(11, TV.size());
        assertEquals(new Step(1080, 60, 20_000, Shape.STANDARD), TV.get(0));
        assertEquals(new Step(1080, 60, 15_000, Shape.STANDARD), TV.get(1));
        assertEquals(new Step(1080, 60, 8_000, Shape.STANDARD), TV.get(2));
        assertEquals(new Step(1080, 45, 11_000, Shape.STANDARD), TV.get(3));
        assertEquals(new Step(1080, 30, 11_000, Shape.STANDARD), TV.get(4));
        assertEquals(new Step(1080, 30, 6_000, Shape.STANDARD), TV.get(5));
        assertEquals(new Step(720, 60, 5_000, Shape.STANDARD), TV.get(6));
        assertEquals(new Step(720, 45, 4_000, Shape.STANDARD), TV.get(7));
        assertEquals(new Step(720, 30, 3_500, Shape.STANDARD), TV.get(8));
        assertEquals(new Step(540, 30, 2_500, Shape.STANDARD), TV.get(9));
        assertEquals(new Step(360, 30, 1_200, Shape.STANDARD), TV.get(10));
    }

    @Test
    public void theTvCanPickThirtyAndFortyFiveAtElevenMegabits() {
        // It was not possible to pick 1080p at 30 or 45 fps with 11 Mb/s on the TV (finding 19).
        assertTrue(TV.contains(new Step(1080, 45, 11_000, Shape.STANDARD)));
        assertTrue(TV.contains(new Step(1080, 30, 11_000, Shape.STANDARD)));
    }

    @Test
    public void everyTvStepIsOneOfThirtyFortyFiveOrSixtyFps() {
        for (Step s : TV) assertTrue(s.toString(), s.fps == 30 || s.fps == 45 || s.fps == 60);
        for (Step s : PHONE) assertTrue(s.toString(), s.fps == 30 || s.fps == 45 || s.fps == 60);
    }

    @Test
    public void phoneStepsAreNativeAndTvStepsAreSixteenByNine() {
        for (Step s : PHONE) assertEquals(s.toString(), Shape.NATIVE, s.shape);
        for (Step s : TV) assertEquals(s.toString(), Shape.STANDARD, s.shape);
    }

    @Test
    public void theLadderRowsNeverGetTallerOrFasterAndNeverRepeat() {
        for (List<Step> ladder : java.util.Arrays.asList(PHONE, TV)) {
            for (int i = 1; i < ladder.size(); i++) {
                Step before = ladder.get(i - 1), now = ladder.get(i);
                assertTrue(now.toString(), now.height <= before.height);
                if (now.height == before.height) {
                    assertTrue(now.toString(), now.fps <= before.fps);
                    if (now.fps == before.fps) assertTrue(now.toString(), now.kbps < before.kbps);
                }
                assertFalse(now.toString(), ladder.subList(0, i).contains(now));
            }
        }
    }

    @Test
    public void phonePresetsPickTheirDefaultSteps() {
        assertEquals(new Step(1080, 60, 25_000), StreamPlan.presetStep(Preset.GOOD, false, null));
        assertEquals(new Step(900, 60, 12_000), StreamPlan.presetStep(Preset.OK, false, null));
        assertEquals(new Step(720, 30, 5_000), StreamPlan.presetStep(Preset.POOR, false, null));
        assertEquals(new Step(360, 30, 800), StreamPlan.presetStep(Preset.VERY_POOR, false, null));
    }

    @Test
    public void tvPresetsPickTheirDefaultSteps() {
        assertEquals(new Step(2160, 60, 55_000, Shape.STANDARD), StreamPlan.presetStep(Preset.GOOD, true, null));
        assertEquals(new Step(1080, 60, 24_000, Shape.STANDARD), StreamPlan.presetStep(Preset.OK, true, null));
        assertEquals(new Step(720, 30, 10_000, Shape.STANDARD), StreamPlan.presetStep(Preset.POOR, true, null));
        assertEquals(new Step(480, 30, 1_200, Shape.STANDARD), StreamPlan.presetStep(Preset.VERY_POOR, true, null));
    }

    @Test
    public void overrideStepReplacesDefaultWhenProvided() {
        Step mine = new Step(900, 45, 6_500);
        assertEquals(mine, StreamPlan.presetStep(Preset.GOOD, false, mine));
        assertEquals(new Step(1080, 60, 25_000), StreamPlan.presetStep(Preset.GOOD, false, null));
    }

    @Test
    public void batterySaverReducesTo30FpsAndHalfBitrateWith1500FloorAndSameResolution() {
        Step phoneGood = StreamPlan.defaultStep(ScreenType.Type.PHONE, Preset.GOOD);
        Step reduced = StreamPlan.applyBatterySaver(phoneGood);
        assertEquals(1080, reduced.height);
        assertEquals(30, reduced.fps);
        assertEquals(12_500, reduced.kbps);

        Step low = new Step(720, 30, 2_000);
        Step floored = StreamPlan.applyBatterySaver(low);
        assertEquals(720, floored.height);
        assertEquals(30, floored.fps);
        assertEquals(1_500, floored.kbps);

        Step veryPoorPhone = StreamPlan.defaultStep(ScreenType.Type.PHONE, Preset.VERY_POOR);
        assertEquals(veryPoorPhone, StreamPlan.applyBatterySaver(veryPoorPhone));
        Step veryPoorTablet = StreamPlan.defaultStep(ScreenType.Type.TABLET, Preset.VERY_POOR);
        assertEquals(veryPoorTablet, StreamPlan.applyBatterySaver(veryPoorTablet));
        Step veryPoorTv = StreamPlan.defaultStep(ScreenType.Type.TV, Preset.VERY_POOR);
        assertEquals(veryPoorTv, StreamPlan.applyBatterySaver(veryPoorTv));
    }

    @Test
    public void theTvLadderTopStepStaysTwentyMegabits() {
        assertEquals(1080, TV.get(0).height);
        assertEquals(60, TV.get(0).fps);
        assertEquals(20_000, TV.get(0).kbps);
    }

    @Test
    public void defaultsPerNetwork() {
        assertEquals(Preset.GOOD, StreamPlan.defaultPreset(Network.HOME));
        assertEquals(Preset.OK, StreamPlan.defaultPreset(Network.OTHER_WIFI));
        assertEquals(Preset.POOR, StreamPlan.defaultPreset(Network.MOBILE));
        assertEquals(Preset.GOOD, StreamPlan.defaultPreset(Network.TV));
    }

    @Test
    public void networkKeysRoundTrip() {
        assertEquals("home", Network.HOME.key);
        assertEquals("other", Network.OTHER_WIFI.key);
        assertEquals("mobile", Network.MOBILE.key);
        assertEquals("tv", Network.TV.key);
        for (Network n : Network.values()) assertEquals(n, Network.fromKey(n.key));
        assertNull(Network.fromKey("away"));
    }

    @Test
    public void aStepHasALabelAndSurvivesSaving() {
        assertEquals("Native 720p · 30", PHONE.get(5).label());
        assertEquals("Native 720p · 30 · 3.5 Mbps", PHONE.get(5).summary());
        assertEquals("Native 1080p · 60 · 15 Mbps", PHONE.get(0).summary());
        assertEquals("540p · 30", PHONE.get(6).label());
        assertEquals("1080p · 60", TV.get(0).label());
        assertEquals("720p · 30 · 3.5 Mbps", TV.get(8).summary());
        assertEquals("1080p · 45 · 11 Mbps", TV.get(3).summary());
        assertEquals(PHONE.get(5), Step.parse(PHONE.get(5).serialize()));
        assertNull(Step.parse(null));
        assertNull(Step.parse("720/30"));
        assertNull(Step.parse("a/b/c"));
        assertNull(Step.parse("0/30/3500"));
        assertNull(Step.parse("720/30/3500/x"));
    }

    @Test
    public void everyStepSurvivesSavingWithItsShape() {
        for (Step s : PHONE) assertEquals(s, Step.parse(s.serialize()));
        for (Step s : TV) assertEquals(s, Step.parse(s.serialize()));
        Step wide = new Step(720, 60, 8_000, Shape.STANDARD);
        assertEquals("720/60/8000/s", wide.serialize());
        assertEquals(wide, Step.parse(wide.serialize()));
        assertEquals("720/60/8000/n", new Step(720, 60, 8_000).serialize());
    }

    @Test
    public void aStepSavedBeforeShapesExistedParsesAsNativeOnAPhone() {
        assertEquals(new Step(720, 30, 3_500), Step.parse("720/30/3500"));
        assertEquals(Shape.NATIVE, Step.parse("720/30/3500").shape);
        // The TV's old saves meant 16:9.
        assertEquals(new Step(1080, 60, 8_000, Shape.STANDARD), Step.parse("1080/60/8000", Shape.STANDARD));
        // A shape written in the text beats the legacy default.
        assertEquals(Shape.NATIVE, Step.parse("1080/60/8000/n", Shape.STANDARD).shape);
    }

    @Test
    public void nativeAndStandardStepsAreNotEqualAndLabelDifferently() {
        Step n = new Step(1080, 60, 15_000);
        Step w = new Step(1080, 60, 15_000, Shape.STANDARD);
        assertFalse(n.equals(w));
        assertFalse(n.hashCode() == w.hashCode());
        assertEquals("Native 1080p · 60", n.label());
        assertEquals("1080p · 60", w.label());
        assertEquals("Native 720p", StreamPlan.sizeLabel(720, Shape.NATIVE));
        assertEquals("720p", StreamPlan.sizeLabel(720, Shape.STANDARD));
        // 540 and 480 have no standard form: plain names.
        assertEquals("540p", StreamPlan.sizeLabel(540, Shape.NATIVE));
        assertEquals("480p", StreamPlan.sizeLabel(480, Shape.NATIVE));
    }

    @Test
    public void nothingPrintsABare720pForANativeStep() {
        for (Step s : PHONE) {
            if (s.height >= 720) assertTrue(s.label(), s.label().startsWith("Native "));
        }
    }

    @Test
    public void tvWidthIsSixteenByNine() {
        assertEquals(1920, StreamPlan.wideWidth(1080));
        assertEquals(1280, StreamPlan.wideWidth(720));
        assertEquals(960, StreamPlan.wideWidth(540));
    }

    // ------------------------------------------------------------ link

    @Test
    public void aStepFitsTheLinkUpToSeventyPercentOfIt() {
        assertEquals(0.7f, StreamPlan.LINK_SHARE, 0f);
        assertTrue(StreamPlan.fitsLink(new Step(720, 60, 7_000), 10_000));
        assertFalse(StreamPlan.fitsLink(new Step(720, 60, 7_001), 10_000));
    }

    @Test
    public void anUnknownDownlinkAlwaysFits() {
        assertTrue(StreamPlan.fitsLink(PHONE.get(0), 0));
        assertNull(StreamPlan.linkStep(PHONE, 0));
        assertNull(StreamPlan.linkStep(PHONE, -1));
    }

    @Test
    public void theLinkStepIsTheFirstLadderStepThatFits() {
        assertEquals(PHONE.get(0), StreamPlan.linkStep(PHONE, 40_000));
        assertEquals(PHONE.get(1), StreamPlan.linkStep(PHONE, 12_000)); // 8.4 Mb/s allowed: 1080p30 8 comes first
        assertEquals(PHONE.get(5), StreamPlan.linkStep(PHONE, 5_400)); // 3.78 Mb/s allowed
    }

    @Test
    public void theLastLadderStepIsAlwaysAllowed() {
        assertEquals(PHONE.get(7), StreamPlan.linkStep(PHONE, 1_000));
        assertEquals(TV.get(10), StreamPlan.linkStep(TV, 1_000));
    }

    // ------------------------------------------------------------ start step

    @Test
    public void withNothingElseTheStartIsTheCap() {
        assertEquals(PHONE.get(0), start(PHONE, PHONE.get(0), null, null, 0));
        assertEquals(TV.get(0), start(TV, TV.get(0), null, null, 0));
    }

    @Test
    public void aSlowFiveToSixMegabitLinkStartsAtSevenTwentyThirtyAtThreePointFive() {
        for (int downlink : new int[]{5_400, 5_000}) {
            Step s = start(PHONE, PHONE.get(0), null, null, downlink);
            assertEquals("downlink " + downlink, new Step(720, 30, 3_500), s);
        }
        // 6 Mb/s allows 4.2: the new 720p45 4 fits and is richer than 720p30 3.5.
        assertEquals(PHONE.get(4), start(PHONE, PHONE.get(0), null, null, 6_000));
        // Balanced and Smooth caps land there too; Smooth is already that step.
        assertEquals(PHONE.get(5), start(PHONE, PHONE.get(2), null, null, 5_400));
        assertEquals(PHONE.get(5), start(PHONE, PHONE.get(5), null, null, 5_400));
    }

    @Test
    public void aLeanerCapThanTheLinkLimitIsNeverRaisedByTheLink() {
        assertEquals(PHONE.get(6), start(PHONE, PHONE.get(6), null, null, 5_400));
        assertEquals(PHONE.get(6), start(PHONE, PHONE.get(6), null, null, 100_000));
    }

    @Test
    public void aFastLinkNeverGoesAboveTheCap() {
        assertEquals(PHONE.get(2), start(PHONE, PHONE.get(2), null, null, 500_000));
        assertEquals(TV.get(2), start(TV, TV.get(2), null, null, 500_000));
    }

    @Test
    public void aLearnedStepLeanerThanTheCapIsUsed() {
        assertEquals(PHONE.get(3), start(PHONE, PHONE.get(0), PHONE.get(3), null, 0));
    }

    @Test
    public void aLearnedStepAtOrAboveTheCapIsIgnored() {
        assertEquals(PHONE.get(2), start(PHONE, PHONE.get(2), PHONE.get(0), null, 0));
        assertEquals(PHONE.get(2), start(PHONE, PHONE.get(2), PHONE.get(2), null, 0));
    }

    @Test
    public void theLeanerOfLearnedAndLinkWins() {
        assertEquals(PHONE.get(5), start(PHONE, PHONE.get(0), PHONE.get(3), null, 5_400));
        assertEquals(PHONE.get(3), start(PHONE, PHONE.get(0), PHONE.get(3), null, 40_000));
        assertEquals(PHONE.get(5), start(PHONE, PHONE.get(0), PHONE.get(5), null, 40_000));
    }

    @Test
    public void aLockedStepBeatsLearnedAndLink() {
        // Locked at 720p60 8 even though Auto learned leaner and the link is slow.
        assertEquals(PHONE.get(2), start(PHONE, PHONE.get(0), PHONE.get(6), PHONE.get(2), 1_000));
    }

    @Test
    public void aLockedStepCanBeLeanerThanTheCapButNeverBetter() {
        assertEquals(PHONE.get(5), start(PHONE, PHONE.get(2), null, PHONE.get(5), 0));
        assertEquals(PHONE.get(2), start(PHONE, PHONE.get(2), null, PHONE.get(0), 0));
        assertEquals(PHONE.get(2), start(PHONE, PHONE.get(2), null, PHONE.get(2), 0));
    }

    @Test
    public void aLockedThirtyFpsStepStartsAtThirtyFps() {
        Step locked = TV.get(4); // 1080p30 11
        assertEquals(locked, start(TV, TV.get(0), null, locked, 0));
        assertEquals(30, start(TV, TV.get(0), null, locked, 0).fps);
    }

    @Test
    public void sessionLockResetVerification() {
        Step cap = PHONE.get(0);
        Step locked = PHONE.get(1);
        assertEquals(locked, StreamPlan.startStep(PHONE, cap, null, locked, 0));
        assertEquals(cap, StreamPlan.startStep(PHONE, cap, null, null, 0));
    }

    @Test
    public void theStartNeverExceedsTheCapInAnyWay() {
        for (Step cap : PHONE) {
            for (Step learned : new Step[]{null, PHONE.get(0), PHONE.get(2), PHONE.get(4)}) {
                for (Step locked : new Step[]{null, PHONE.get(0), PHONE.get(3)}) {
                    for (int link : new int[]{0, 1_000, 5_400, 12_000, 1_000_000}) {
                        Step s = start(PHONE, cap, learned, locked, link);
                        assertTrue(cap + " " + learned + " " + locked + " " + link, StreamPlan.isNoBetter(s, cap));
                    }
                }
            }
        }
    }

    @Test
    public void aCustomCapIsHonouredAndOnlyLeaned() {
        Step custom = new Step(900, 45, 6_500);
        assertEquals(custom, start(PHONE, custom, null, null, 0));
        assertEquals(custom, start(PHONE, custom, null, null, 100_000));
        assertEquals(PHONE.get(5), start(PHONE, custom, null, null, 5_400));
    }

    // ------------------------------------------------------------ lower and higher

    /** The phone's walk down from its best step: 1080p30 8 is a choice, not a rung of the walk. */
    private static List<Step> phoneWalk() {
        return java.util.Arrays.asList(PHONE.get(0), PHONE.get(2), PHONE.get(3), PHONE.get(4), PHONE.get(5),
                PHONE.get(6), PHONE.get(7));
    }

    /** The TV's walk down from Sharp: the same size and rate eases down through the ladder's own bitrates. */
    private static List<Step> tvWalk() {
        return java.util.Arrays.asList(TV.get(0), TV.get(1), new Step(1080, 60, 11_000, Shape.STANDARD), TV.get(2),
                new Step(1080, 60, 6_000, Shape.STANDARD), TV.get(6), TV.get(7), TV.get(8), TV.get(9), TV.get(10));
    }

    @Test
    public void lowerStepMovesOneRungDownTheWalk() {
        List<Step> phone = phoneWalk(), tv = tvWalk();
        for (int i = 0; i < phone.size() - 1; i++) {
            assertEquals(phone.get(i + 1), StreamPlan.lowerStep(PHONE, phone.get(i)));
        }
        for (int i = 0; i < tv.size() - 1; i++) {
            assertEquals(tv.get(i + 1), StreamPlan.lowerStep(TV, tv.get(i)));
        }
        assertEquals(phone, StreamRungs.path(PHONE, PHONE.get(0)));
        assertEquals(tv, StreamRungs.path(TV, TV.get(0)));
    }

    @Test
    public void lowerStepAtTheBottomStaysPut() {
        assertEquals(PHONE.get(7), StreamPlan.lowerStep(PHONE, PHONE.get(7)));
        assertEquals(PHONE.get(7), StreamPlan.lowerStep(PHONE, PHONE.get(6)));
        assertEquals(TV.get(10), StreamPlan.lowerStep(TV, TV.get(10)));
    }

    @Test
    public void lowerStepFromAThirtyFpsStepKeepsItsFrameRateWhenItCan() {
        // 1080p30 eases down at the same size and rate (through the ladder's own bitrates) before the size drops.
        Step down = StreamPlan.lowerStep(TV, TV.get(4));
        assertEquals(new Step(1080, 30, 8_000, Shape.STANDARD), down);
        assertEquals(TV.get(5), StreamPlan.lowerStep(TV, down));
        assertEquals(30, StreamPlan.lowerStep(TV, TV.get(5)).fps);
    }

    @Test
    public void lowerStepFromACustomStepIsTheFirstLeanerLadderStep() {
        // 720p60 at 6 Mb/s sits between ladder steps 2 (8) and 3 (5).
        assertEquals(PHONE.get(3), StreamPlan.lowerStep(PHONE, new Step(720, 60, 6_000)));
        // Taller than the whole ladder: the top step is leaner and no better.
        assertEquals(PHONE.get(0), StreamPlan.lowerStep(PHONE, new Step(1440, 60, 30_000)));
        // A custom 1080p30 at 10 Mb/s: 1080p60 15 is not leaner, 720p60 is not (60 fps beats 30).
        // Same size at a lower ladder bitrate comes before dropping the size: 1080p30 at 8 Mb/s.
        assertEquals(new Step(1080, 30, 8_000), StreamPlan.lowerStep(PHONE, new Step(1080, 30, 10_000)));
    }

    @Test
    public void lowerStepFromAStepLeanerThanTheLadderStaysPut() {
        Step tiny = new Step(360, 30, 1_000);
        assertEquals(tiny, StreamPlan.lowerStep(PHONE, tiny));
    }

    @Test
    public void higherStepMovesOneRungUpTheWalkUnderTheCap() {
        List<Step> phone = phoneWalk(), tv = tvWalk();
        for (int i = phone.size() - 1; i > 0; i--) {
            assertEquals(phone.get(i - 1), StreamPlan.higherStep(PHONE, phone.get(i), phone.get(0)));
        }
        for (int i = tv.size() - 1; i > 0; i--) {
            assertEquals(tv.get(i - 1), StreamPlan.higherStep(TV, tv.get(i), tv.get(0)));
        }
    }

    @Test
    public void higherStepNeverGoesAboveTheCap() {
        Step cap = PHONE.get(2);
        assertEquals(PHONE.get(2), StreamPlan.higherStep(PHONE, PHONE.get(3), cap));
        assertEquals(cap, StreamPlan.higherStep(PHONE, cap, cap));
        // The cap is the best step it may take, however many times it is asked.
        Step s = PHONE.get(6);
        for (int i = 0; i < 10; i++) {
            s = StreamPlan.higherStep(PHONE, s, cap);
            assertTrue(StreamPlan.isNoBetter(s, cap));
        }
        assertEquals(cap, s);
    }

    @Test
    public void higherStepFromACustomStepIsTheNearestRicherLadderStepWithinTheCap() {
        Step custom = new Step(720, 60, 6_000);
        assertEquals(PHONE.get(2), StreamPlan.higherStep(PHONE, custom, PHONE.get(0)));
        // Its own cap is the custom step: the richer rung would exceed it, so it stays.
        assertEquals(custom, StreamPlan.higherStep(PHONE, custom, custom));
    }

    @Test
    public void higherStepAtTheTopStaysPut() {
        assertEquals(PHONE.get(0), StreamPlan.higherStep(PHONE, PHONE.get(0), PHONE.get(0)));
    }

    @Test
    public void fourKIsCalled4K() {
        assertEquals("4K", StreamPlan.sizeLabel(2160, Shape.STANDARD));
        assertEquals("4K · 30", new Step(2160, 30, 26_000, Shape.STANDARD).label());
        assertEquals("1440p", StreamPlan.sizeLabel(1440, Shape.STANDARD));
        assertEquals(3840, StreamPlan.wideWidth(2160));
        assertEquals(2560, StreamPlan.wideWidth(1440));
    }

    @Test
    public void leanerMeansNoBetterAndStrictlyLowerInBitrate() {
        assertTrue(StreamPlan.isLeaner(PHONE.get(1), PHONE.get(0)));
        assertFalse(StreamPlan.isLeaner(PHONE.get(1), PHONE.get(1)));
        assertFalse(StreamPlan.isLeaner(new Step(1080, 30, 4_000), new Step(720, 60, 8_000)));
    }

    @Test
    public void veryPoorIsNeverRaisedByStartStepOrClampsAndNeverSelectedAutomatically() {
        Step phoneVp = StreamPlan.defaultStep(ScreenType.Type.PHONE, Preset.VERY_POOR);
        Step tvVp = StreamPlan.defaultStep(ScreenType.Type.TV, Preset.VERY_POOR);
        assertEquals(phoneVp, start(PHONE, phoneVp, null, null, 100));
        assertEquals(tvVp, start(TV, tvVp, null, null, 100));
        assertEquals(phoneVp, StreamPlan.lowerStep(PHONE, phoneVp));
        assertEquals(tvVp, StreamPlan.lowerStep(TV, tvVp));
        assertEquals(phoneVp, StreamScreen.fit(phoneVp, PHONE, 1080));
        assertEquals(tvVp, StreamScreen.fit(tvVp, TV, 0));
        assertEquals(800, GameQuality.start(phoneVp.kbps, 8_000));

        for (Network n : Network.values()) {
            assertFalse(StreamPlan.defaultPreset(n) == Preset.VERY_POOR);
        }
        assertFalse(StreamPlan.defaultPreset(null) == Preset.VERY_POOR);
    }
}
