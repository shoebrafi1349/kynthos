package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

import java.util.List;

public class StreamRungsTest {
    private static final List<Step> PHONE = StreamPlan.ladder(false);
    private static final List<Step> TV = StreamPlan.ladder(true);

    private static Step start(Step cap, int downlink) {
        return StreamPlan.startStep(PHONE, cap, null, null, downlink);
    }

    // ------------------------------------------------------------ link limit for custom caps

    @Test
    public void aCustomCapOnATwelveMegabitLinkIsLimitedToTheLinkNotStartedAtTwenty() {
        Step custom = new Step(1080, 30, 20_000);
        // 70 % of 12 Mb/s is 8.4: the same size, eased down to 8 Mb/s.
        assertEquals(new Step(1080, 30, 8_000), start(custom, 12_000));
    }

    @Test
    public void aCustomCapOnASlowLinkFallsDownTheLadder() {
        Step custom = new Step(1080, 30, 20_000);
        assertEquals(PHONE.get(5), start(custom, 5_400)); // 3.78 allowed: 720p30 3.5
        assertEquals(PHONE.get(7), start(custom, 1_000)); // nothing fits: the leanest, 360p30 1.2
    }

    @Test
    public void aCustomCapThatFitsTheLinkIsKept() {
        Step custom = new Step(1080, 30, 20_000);
        assertEquals(custom, start(custom, 40_000));
        assertEquals(custom, start(custom, 0));
    }

    @Test
    public void aCustomCapWithALowerRateThanTheLadderStepIsStillLimited() {
        // The ladder's 1080p60 15 is not leaner than a 1080p30 cap (fps beats), but the link must still count.
        Step custom = new Step(1080, 30, 12_000);
        Step s = start(custom, 12_000);
        assertTrue(s.toString(), StreamPlan.fitsLink(s, 12_000));
        assertTrue(StreamPlan.isNoBetter(s, custom));
    }

    @Test
    public void aCustomFourEightyCapCanBeLimitedByTheLink() {
        Step cap = new Step(480, 30, 8_000);
        assertEquals(new Step(480, 30, 4_000), start(cap, 6_000)); // 4.2 allowed
        assertEquals(new Step(480, 30, 2_500), start(cap, 3_700));
    }

    @Test
    public void everyStartIsNoBetterThanItsCapForCustomCapsToo() {
        Step[] caps = {new Step(1080, 30, 20_000), new Step(900, 45, 6_500), new Step(480, 60, 4_000),
                new Step(1080, 60, 10_000, Shape.STANDARD), new Step(540, 30, 9_000)};
        for (Step cap : caps) {
            for (int link : new int[]{0, 1_000, 3_700, 5_400, 12_000, 1_000_000}) {
                Step s = start(cap, link);
                assertTrue(cap + " " + link + " " + s, StreamPlan.isNoBetter(s, cap));
            }
        }
    }

    @Test
    public void theLadderStillBehavesAsBefore() {
        assertEquals(PHONE.get(5), start(PHONE.get(0), 5_400));
        assertEquals(PHONE.get(7), start(PHONE.get(0), 1_000));
        assertEquals(TV.get(10), StreamPlan.startStep(TV, TV.get(0), null, null, 1_000));
    }

    // ------------------------------------------------------------ lowerStep

    @Test
    public void aCustomFourEightyStepCanStepDown() {
        Step cap = new Step(480, 30, 8_000);
        Step down = StreamPlan.lowerStep(PHONE, cap);
        assertEquals(new Step(480, 30, 5_000), down);
        assertEquals(new Step(480, 30, 4_000), StreamPlan.lowerStep(PHONE, down));
        assertEquals(new Step(480, 30, 3_500), StreamPlan.lowerStep(PHONE, new Step(480, 30, 4_000)));
        assertEquals(new Step(480, 30, 2_500), StreamPlan.lowerStep(PHONE, new Step(480, 30, 3_500)));
    }

    @Test
    public void lowerStepAlwaysFindsALeanerStepWhenOneExists() {
        Step[] steps = {new Step(480, 30, 20_000), new Step(480, 60, 3_000), new Step(1080, 30, 10_000),
                new Step(300, 30, 9_000), new Step(900, 45, 6_500), new Step(720, 60, 8_000, Shape.STANDARD)};
        for (Step start : steps) {
            Step s = start;
            for (int i = 0; i < 20; i++) {
                Step next = StreamPlan.lowerStep(PHONE, s);
                if (next.equals(s)) break;
                assertTrue(s + " to " + next, StreamPlan.isLeaner(next, s));
                s = next;
            }
            assertEquals(start + " ends at the floor", 1_200, s.kbps);
        }
    }

    @Test
    public void lowerStepAtTheKbpsFloorOfALowStepStaysPut() {
        Step floor = new Step(360, 30, 1_200);
        assertEquals(floor, StreamPlan.lowerStep(PHONE, floor));
        assertEquals(floor, StreamRungs.path(PHONE, floor).get(0));
    }

    @Test
    public void stepDownWalkAlongPhoneLadder() {
        assertEquals(new Step(720, 60, 8_000), StreamPlan.lowerStep(PHONE, new Step(1080, 60, 15_000)));
        assertEquals(new Step(720, 45, 4_000), StreamPlan.lowerStep(PHONE, new Step(720, 60, 5_000)));
        Step floor = new Step(360, 30, 1_200);
        assertEquals(floor, StreamPlan.lowerStep(PHONE, floor));
    }

    @Test
    public void aFourEightyStepAtTwoAndAHalfStepsDownToThreeSixty() {
        assertEquals(PHONE.get(7), StreamPlan.lowerStep(PHONE, new Step(480, 30, 2_500)));
    }

    @Test
    public void aWeakLinkStartsAtThreeSixtyForTheBestCapAndStaysNoBetterThanASmallerCap() {
        assertEquals(PHONE.get(7), start(PHONE.get(6), 1_500)); // cap 540p 2.5 on a 1.5 Mb/s link
        assertEquals(PHONE.get(7), start(PHONE.get(7), 50_000)); // already at the last rung
    }

    @Test
    public void aCustomTenEightyThirtyEasesDownBeforeDroppingTheSize() {
        Step s = new Step(1080, 30, 20_000);
        s = StreamPlan.lowerStep(PHONE, s);
        assertEquals(new Step(1080, 30, 15_000), s);
        s = StreamPlan.lowerStep(PHONE, s);
        assertEquals(new Step(1080, 30, 8_000), s);
        s = StreamPlan.lowerStep(PHONE, s);
        assertEquals(new Step(1080, 30, 5_000), s);
        s = StreamPlan.lowerStep(PHONE, s);
        assertEquals(new Step(1080, 30, 4_000), s);
        s = StreamPlan.lowerStep(PHONE, s);
        assertEquals(PHONE.get(5), s); // then the size drops: Native 720p 30 at 3.5
    }

    @Test
    public void aStepDownKeepsTheShapeAndTheRateWhenItCan() {
        Step wide = new Step(1080, 30, 20_000, Shape.STANDARD);
        Step next = StreamPlan.lowerStep(PHONE, wide);
        assertEquals(Shape.STANDARD, next.shape);
        assertEquals(30, next.fps);
        assertEquals(1080, next.height);
    }

    @Test
    public void aStandardStepDownBetweenNativeLadderStepsGoesToTheNearestOne() {
        assertEquals(PHONE.get(0), StreamPlan.lowerStep(PHONE, new Step(1080, 60, 20_000, Shape.STANDARD)));
    }

    // ------------------------------------------------------------ higherStep (the way back up)

    @Test
    public void learningBackUpRetracesTheWalkDownFromACustomCap() {
        Step cap = new Step(1080, 30, 20_000);
        List<Step> path = StreamRungs.path(PHONE, cap);
        assertEquals(cap, path.get(0));
        for (int i = path.size() - 1; i > 0; i--) {
            assertEquals(path.get(i - 1), StreamPlan.higherStep(PHONE, path.get(i), cap));
        }
        assertEquals(cap, StreamPlan.higherStep(PHONE, cap, cap));
    }

    @Test
    public void learningUpFromADerivedStepNeverReachesBeyondTheCap() {
        Step cap = new Step(480, 30, 8_000);
        Step learned = new Step(480, 30, 3_500);
        assertEquals(new Step(480, 30, 4_000), StreamQuality.learnUp(PHONE, learned, cap));
        assertNull(StreamQuality.learnUp(PHONE, new Step(480, 30, 5_000), cap));
        assertFalse(StreamPlan.isLeaner(cap, cap));
    }
}
