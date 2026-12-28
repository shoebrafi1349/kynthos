package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class StreamQualityTest {
    private static StreamStats.Snapshot snap(float fps, float loss) {
        return new StreamStats.Snapshot(fps, fps, fps, 6, 3f, -1f, loss, 0, 20f, 2340, 1080, "HEVC", 60f);
    }

    private static StreamStats.Snapshot snapFrames(float total, float received, float rendered, float loss) {
        return new StreamStats.Snapshot(total, received, rendered, 6, 3f, -1f, loss, 0, 20f, 2340, 1080, "HEVC", 60f);
    }

    private static final java.util.List<StreamPlan.Step> PHONE = StreamPlan.ladder(false);

    @Test
    public void strugglingLearnsOneRungLeanerAlongTheLadder() {
        assertEquals(PHONE.get(2), StreamQuality.learnDown(PHONE, PHONE.get(0)));
        assertEquals(PHONE.get(6), StreamQuality.learnDown(PHONE, PHONE.get(5)));
    }

    @Test
    public void strugglingAtTheLeanestRungStaysThere() {
        assertEquals(PHONE.get(7), StreamQuality.learnDown(PHONE, PHONE.get(7)));
    }

    @Test
    public void autoGoesDownOneRungAtATimeAndReachesThreeSixtyThenStops() {
        // 1080p30 8 is a choice on the ladder, not a rung of the walk down from 1080p60: the walk keeps the frame rate.
        int[] walk = {2, 3, 4, 5, 6, 7};
        StreamPlan.Step s = PHONE.get(0);
        for (int index : walk) {
            s = StreamQuality.learnDown(PHONE, s);
            assertEquals(PHONE.get(index), s);
        }
        assertEquals(new StreamPlan.Step(360, 30, 1_200), s);
        assertEquals(s, StreamQuality.learnDown(PHONE, s));
    }

    @Test
    public void aCleanStreamLearnsUpOffThreeSixtyOneRungAtATime() {
        assertEquals(PHONE.get(6), StreamQuality.learnUp(PHONE, PHONE.get(7), PHONE.get(2)));
    }

    @Test
    public void aCleanStreamLearnsOneRungBackUpAndNeverAboveTheCap() {
        StreamPlan.Step cap = PHONE.get(2);
        assertEquals(PHONE.get(5), StreamQuality.learnUp(PHONE, PHONE.get(6), cap));
        assertEquals(PHONE.get(4), StreamQuality.learnUp(PHONE, PHONE.get(5), cap));
        assertEquals(PHONE.get(3), StreamQuality.learnUp(PHONE, PHONE.get(4), cap));
        // One rung under the cap goes back to the cap: nothing is left to learn (null).
        assertNull(StreamQuality.learnUp(PHONE, PHONE.get(3), cap));
    }

    @Test
    public void learningUpFromACustomCapStopsAtTheCap() {
        StreamPlan.Step cap = new StreamPlan.Step(720, 60, 6_000);
        assertNull(StreamQuality.learnUp(PHONE, PHONE.get(3), cap));
    }

    @Test
    public void aTvStepAtThirtyFpsLearnsDownKeepingItsFrameRate() {
        java.util.List<StreamPlan.Step> tv = StreamPlan.ladder(true);
        StreamPlan.Step s = tv.get(4); // 1080p30 11
        for (int i = 0; i < 3; i++) {
            s = StreamQuality.learnDown(tv, s);
            assertEquals(30, s.fps);
            assertTrue(StreamPlan.isLeaner(s, tv.get(4)));
        }
    }

    @Test
    public void lossOrFramesTheTvDropsCountAsStruggling() {
        assertFalse(StreamQuality.isStruggling(snap(60, 0.5f)));
        // A lower bitrate answers loss by itself, but not a device that cannot keep up.
        assertFalse(StreamQuality.needsHelp(snap(60, 5f), true));
        assertTrue(StreamQuality.needsHelp(snap(60, 5f), false));
        assertTrue(StreamQuality.needsHelp(snapFrames(60, 60, 40, 0f), true));
        assertTrue(StreamQuality.isStruggling(snap(60, 2f)));
        // 60 frames arrived but the TV only showed 40: it is falling behind.
        assertTrue(StreamQuality.isStruggling(snapFrames(60, 60, 40, 0f)));
        assertFalse(StreamQuality.isStruggling(snapFrames(60, 60, 50, 0f)));
    }

    @Test
    public void aHostSendingFewerFramesThanAskedIsNotStruggling() {
        // The TV asks for 60 fps and the host limiter caps the stream at 30: every frame the host
        // sent arrived and was shown, so a lower bitrate could not help and the badge stays away.
        assertFalse(StreamQuality.isStruggling(snapFrames(30, 30, 30, 0f)));
        assertFalse(StreamQuality.isStruggling(snapFrames(12, 12, 12, 0f)));
    }

    @Test
    public void nothingArrivingCountsAsStruggling() {
        assertTrue(StreamQuality.isStruggling(snapFrames(0, 0, 0, 0f)));
    }

    @Test
    public void aWindowOfTroubleStepsDownAndAQuietWindowDoesNot() {
        StreamQuality.Tracker t = new StreamQuality.Tracker(0);
        StreamQuality.Verdict last = StreamQuality.Verdict.HOLD;
        for (int i = 0; i < StreamQuality.WINDOW; i++) {
            last = t.record(i < StreamQuality.DOWN_AT);
        }
        assertEquals(StreamQuality.Verdict.DOWN, last);

        StreamQuality.Tracker quiet = new StreamQuality.Tracker(0);
        for (int i = 0; i < StreamQuality.WINDOW; i++) {
            last = quiet.record(i < StreamQuality.DOWN_AT - 1);
        }
        assertEquals(StreamQuality.Verdict.HOLD, last);
    }

    @Test
    public void theFirstSecondsOfAStreamAreNotJudged() {
        StreamQuality.Tracker t = new StreamQuality.Tracker();
        StreamQuality.Verdict last = StreamQuality.Verdict.HOLD;
        // A rough start-up (every one of the warm-up seconds struggling) on an otherwise clean stream.
        for (int i = 0; i < StreamQuality.WINDOW; i++) {
            last = t.record(i < StreamQuality.WARMUP_SECONDS);
        }
        assertEquals(StreamQuality.Verdict.HOLD, last);
        // Trouble after the warm-up still steps down.
        StreamQuality.Tracker bad = new StreamQuality.Tracker();
        for (int i = 0; i < StreamQuality.WARMUP_SECONDS; i++) bad.record(false);
        for (int i = 0; i < StreamQuality.WINDOW - StreamQuality.WARMUP_SECONDS; i++) {
            last = bad.record(true);
        }
        assertEquals(StreamQuality.Verdict.DOWN, last);
    }

    @Test
    public void noVerdictUntilTheWindowIsFull() {
        StreamQuality.Tracker t = new StreamQuality.Tracker(0);
        for (int i = 0; i < StreamQuality.WINDOW - 1; i++) {
            assertEquals(StreamQuality.Verdict.HOLD, t.record(true));
        }
    }

    @Test
    public void onlyALongCleanStreamStepsUpAtTheEnd() {
        StreamQuality.Tracker clean = new StreamQuality.Tracker(0);
        for (int i = 0; i < StreamQuality.UP_AFTER; i++) clean.record(false);
        assertEquals(StreamQuality.Verdict.UP, clean.finish());

        StreamQuality.Tracker shortRun = new StreamQuality.Tracker(0);
        for (int i = 0; i < StreamQuality.UP_AFTER - 1; i++) shortRun.record(false);
        assertEquals(StreamQuality.Verdict.HOLD, shortRun.finish());

        StreamQuality.Tracker blip = new StreamQuality.Tracker(0);
        blip.record(true);
        for (int i = 0; i < StreamQuality.UP_AFTER; i++) blip.record(false);
        assertEquals(StreamQuality.Verdict.HOLD, blip.finish());
    }

    @Test
    public void aNewAppVersionForgetsTheLearnedCaps() {
        assertTrue(StreamQuality.versionChanged(null, "20.2.6/5700123"));
        assertTrue(StreamQuality.versionChanged("20.2.6/5700123", "20.2.6/5700456"));
        assertFalse(StreamQuality.versionChanged("20.2.6/5700123", "20.2.6/5700123"));
    }

    @Test
    public void threeCleanStreamsInARowStepTheLearnedStepUp() {
        int streak = 0;
        streak = StreamQuality.cleanStreak(streak, true);
        streak = StreamQuality.cleanStreak(streak, true);
        assertFalse(StreamQuality.shouldStepUp(streak));
        streak = StreamQuality.cleanStreak(streak, true);
        assertTrue(StreamQuality.shouldStepUp(streak));
    }

    @Test
    public void aStrugglingStreamRestartsTheCleanCount() {
        int streak = StreamQuality.cleanStreak(2, false);
        assertEquals(0, streak);
        assertFalse(StreamQuality.shouldStepUp(StreamQuality.cleanStreak(streak, true)));
    }

    @Test
    public void aStreamIsCleanOnlyWhenLongEnoughAndNeverStruggling() {
        StreamQuality.Tracker t = new StreamQuality.Tracker(0);
        for (int i = 0; i < StreamQuality.CLEAN_STREAM_SECONDS - 1; i++) t.record(false);
        assertFalse(t.isClean());
        t.record(false);
        assertTrue(t.isClean());
        t.record(true);
        assertFalse(t.isClean());
    }

    @Test
    public void aLongCleanStreamOnTheThirdCleanStreamStepsUpOnlyOnce() {
        StreamQuality.End end = StreamQuality.endOfStream(StreamQuality.Verdict.UP, 2, true, true);
        assertTrue(end.stepUp);
        assertEquals("one rung, and the count starts over", 0, end.streak);
    }

    @Test
    public void aLongCleanStreamAloneStepsUpOnceAndRestartsTheCount() {
        StreamQuality.End end = StreamQuality.endOfStream(StreamQuality.Verdict.UP, 0, true, true);
        assertTrue(end.stepUp);
        assertEquals(0, end.streak);
    }

    @Test
    public void theThirdShortCleanStreamStepsUpAndTheSecondDoesNot() {
        assertFalse(StreamQuality.endOfStream(StreamQuality.Verdict.HOLD, 1, true, true).stepUp);
        StreamQuality.End third = StreamQuality.endOfStream(StreamQuality.Verdict.HOLD, 2, true, true);
        assertTrue(third.stepUp);
        assertEquals(0, third.streak);
    }

    @Test
    public void withNothingLearnedThereIsNothingToStepUpButTheCountGrows() {
        StreamQuality.End end = StreamQuality.endOfStream(StreamQuality.Verdict.UP, 4, true, false);
        assertFalse(end.stepUp);
        assertEquals(5, end.streak);
    }

    @Test
    public void aStrugglingStreamResetsTheCountAndNeverStepsUp() {
        StreamQuality.End end = StreamQuality.endOfStream(StreamQuality.Verdict.HOLD, 2, false, true);
        assertFalse(end.stepUp);
        assertEquals(0, end.streak);
    }

    @Test
    public void autoQualityDoesNotLearnWhileAStepIsLocked() {
        StreamPlan.Step locked = PHONE.get(3);
        assertTrue(StreamQuality.canLearn(true, null));
        assertFalse(StreamQuality.canLearn(true, locked));
        assertFalse(StreamQuality.canLearn(false, null));
        assertFalse(StreamQuality.canLearn(false, locked));
    }

    @Test
    public void clampKeepsTheSliderRange() {
        // The floor is low enough to show the leanest rungs (2.5 and 3.5 Mb/s) as they are.
        assertTrue(StreamQuality.MIN_KBPS <= 2_500);
        assertEquals(StreamQuality.MIN_KBPS, StreamQuality.clamp(100));
        assertEquals(StreamQuality.MAX_KBPS, StreamQuality.clamp(900_000));
    }

    @Test
    public void anExternalDisplayReplacesSizeAndRateButKeepsBitrateAndShape() {
        StreamPlan.Step sent = new StreamPlan.Step(1080, 60, 25_000, StreamPlan.Shape.NATIVE);
        StreamPlan.Step real = StreamQuality.withActualSize(sent, 2160, 120);
        assertEquals(2160, real.height);
        assertEquals(120, real.fps);
        assertEquals(25_000, real.kbps);
        assertEquals(StreamPlan.Shape.NATIVE, real.shape);
    }

    @Test
    public void anUnrealSizeLeavesTheStepAlone() {
        StreamPlan.Step sent = new StreamPlan.Step(1080, 60, 25_000);
        assertEquals(sent, StreamQuality.withActualSize(sent, 0, 60));
        assertEquals(sent, StreamQuality.withActualSize(sent, 1080, 0));
    }

    @Test
    public void rememberingTheActualSizeWithNothingSentLeavesItUnset() {
        StreamPlan.Step step = PHONE.get(0);
        StreamQuality.remember(step, step, null);
        StreamQuality.rememberActualSize(1080, 60);
        assertNull(StreamQuality.sentStep());
        assertEquals(step, StreamQuality.runningStep());
    }

    @Test
    public void rememberingTheActualSizeChangesOnlyHeightAndFps() {
        StreamPlan.Step step = PHONE.get(0);
        StreamQuality.remember(step, step, step);
        StreamQuality.rememberActualSize(1440, 120);
        StreamPlan.Step sent = StreamQuality.sentStep();
        assertEquals(1440, sent.height);
        assertEquals(120, sent.fps);
        assertEquals(step.kbps, sent.kbps);
        assertEquals(step, StreamQuality.runningStep());
    }

    @Test
    public void anUnrealActualSizeIsIgnored() {
        StreamPlan.Step step = PHONE.get(0);
        assertEquals(step, StreamQuality.withActualSize(step, 0, 60));
        assertEquals(step, StreamQuality.withActualSize(step, 1080, -1));
    }
}
