package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

public class StreamTvCustomTest {
    @Test
    public void theSummaryNamesSizeRateAndBitrateAsTheMockUpDoes() {
        assertEquals("1080p · 45 fps · 11 Mb/s", StreamTvCustom.summary(new Step(1080, 45, 11_000, Shape.STANDARD)));
        assertEquals("720p · 30 fps · 3.5 Mb/s", StreamTvCustom.summary(new Step(720, 30, 3_500, Shape.STANDARD)));
        assertEquals("4K · 30 fps · 26 Mb/s", StreamTvCustom.summary(new Step(2160, 30, 26_000, Shape.STANDARD)));
    }

    @Test
    public void theSummaryHasNoEmDash() {
        for (Step s : StreamPlan.ladder(true)) {
            assertFalse(StreamTvCustom.summary(s).contains(String.valueOf((char) 0x2014)));
        }
    }

    @Test
    public void everyTvLadderStepIsReachableFromTheTvCustomChoices() {
        // A step on the ladder can be rebuilt on the Custom screen from its size, rate and bitrate.
        for (Step s : StreamPlan.ladder(true)) {
            boolean sizeOffered = false;
            for (StreamCustom.Size size : StreamCustom.tvSizes()) sizeOffered |= size.matches(s);
            boolean rateOffered = false;
            for (int fps : StreamCustom.fpsChoices(s.height)) rateOffered |= fps == s.fps;
            assertEquals(s.toString(), true, sizeOffered && rateOffered);
        }
    }
}
