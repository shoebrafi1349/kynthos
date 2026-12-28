package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

import java.util.List;

public class StreamScreenTest {
    private static final List<Step> PHONE = StreamPlan.ladder(false);
    private static final List<Step> TV = StreamPlan.ladder(true);

    // Short edges of the display shapes that matter (real metrics, so an override counts).
    private static final int S24 = 1080, S24_ULTRA = 1440, NOTE20_OVERRIDE = 720, SMALL_PHONE = 720;
    private static final int TABLET_4_3 = 1600, FOLDABLE_INNER = 1812;

    private static Step p(Preset preset, int shortEdge) {
        return StreamScreen.presetStep(preset, false, null, shortEdge);
    }

    @Test
    public void screensAtLeastAsTallAsTheTopStepKeepTheWholeLadder() {
        for (int edge : new int[]{S24, S24_ULTRA, TABLET_4_3, FOLDABLE_INNER}) {
            assertEquals("short edge " + edge, PHONE, StreamScreen.clampLadder(PHONE, edge));
        }
    }

    @Test
    public void aSevenTwentyScreenDropsTheTwoTenEightyStepsOfThePhoneLadder() {
        for (int edge : new int[]{NOTE20_OVERRIDE, SMALL_PHONE}) {
            List<Step> l = StreamScreen.clampLadder(PHONE, edge);
            assertEquals(6, l.size());
            assertEquals(PHONE.get(2), l.get(0));
            assertEquals(PHONE.get(7), l.get(5)); // a small-screen phone keeps 360p
            assertEquals(PHONE.get(6), l.get(4));
        }
    }

    @Test
    public void theLeanestStepAlwaysStays() {
        List<Step> l = StreamScreen.clampLadder(PHONE, 400);
        assertEquals(1, l.size());
        assertEquals(PHONE.get(7), l.get(0));
    }

    @Test
    public void noLimitLeavesTheLadderAlone() {
        assertSame(TV, StreamScreen.clampLadder(TV, 0));
        assertSame(PHONE, StreamScreen.clampLadder(PHONE, -1));
    }

    @Test
    public void presetsOnBigScreensAreTheProfileSteps() {
        for (int edge : new int[]{S24, S24_ULTRA, TABLET_4_3, FOLDABLE_INNER}) {
            assertEquals(new Step(1080, 60, 25_000), p(Preset.GOOD, edge));
            assertEquals(new Step(900, 60, 12_000), p(Preset.OK, edge));
            assertEquals(new Step(720, 30, 5_000), p(Preset.POOR, edge));
        }
    }

    @Test
    public void theNote20OverrideGoodBecomesNativeSevenTwenty() {
        Step good = p(Preset.GOOD, NOTE20_OVERRIDE);
        assertEquals(new Step(720, 60, 8_000), good);
        assertEquals("Native 720p · 60", good.label());
        assertEquals(new Step(720, 60, 8_000), p(Preset.OK, NOTE20_OVERRIDE));
        assertEquals(new Step(720, 30, 5_000), p(Preset.POOR, SMALL_PHONE));
    }

    @Test
    public void aPresetIsNeverBetterThanItsPlanStepNorTallerThanTheScreen() {
        for (int edge : new int[]{S24, S24_ULTRA, NOTE20_OVERRIDE, SMALL_PHONE, TABLET_4_3, FOLDABLE_INNER, 500}) {
            for (Preset preset : Preset.values()) {
                Step s = p(preset, edge);
                Step plain = StreamPlan.presetStep(preset, false, null);
                assertTrue(edge + " " + preset, StreamPlan.isNoBetter(s, plain));
                assertTrue(edge + " " + preset + " " + s, s.height <= edge || s.equals(PHONE.get(6)));
            }
        }
    }

    @Test
    public void aTooTallOverrideStepMovesDownTheClampedLadder() {
        Step override = new Step(1080, 30, 20_000);
        assertEquals(override, StreamScreen.presetStep(Preset.GOOD, false, override, S24));
        // fps 30, kbps 20: the first remaining step with no more than 30 fps is 720p30.
        assertEquals(PHONE.get(5), StreamScreen.presetStep(Preset.GOOD, false, override, NOTE20_OVERRIDE));
    }

    @Test
    public void theTvIsNeverLimited() {
        for (Preset preset : Preset.values()) {
            assertEquals(StreamPlan.presetStep(preset, true, null), StreamScreen.presetStep(preset, true, null, 0));
        }
        assertEquals("4K · 60", StreamScreen.presetStep(Preset.GOOD, true, null, 0).label());
    }

    @Test
    public void nativeWidthFollowsEachScreensShapeAndStandardIsSixteenByNine() {
        assertEquals(2340, StreamScreen.nativeWidth(1080, 2340, 1080));   // S24
        assertEquals(1560, StreamScreen.nativeWidth(720, 1080, 2340));    // S24, portrait metrics
        assertEquals(3120, StreamScreen.nativeWidth(1440, 1440, 3120));   // S24 Ultra
        assertEquals(1544, StreamScreen.nativeWidth(720, 1544, 720));     // Note 20 override
        assertEquals(1440, StreamScreen.nativeWidth(1080, 2133, 1600));   // 4:3 tablet
        assertEquals(1298, StreamScreen.nativeWidth(1080, 2176, 1812));   // foldable inner
        assertEquals(1920, StreamPlan.wideWidth(1080));
        assertEquals(1280, StreamPlan.wideWidth(720));
        assertEquals(Shape.STANDARD, TV.get(0).shape);
    }
}
