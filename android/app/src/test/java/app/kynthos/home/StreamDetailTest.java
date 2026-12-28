package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

public class StreamDetailTest {
    private static Step wide(int height, int fps, int kbps) {
        return new Step(height, fps, kbps, Shape.STANDARD);
    }

    @Test
    public void goodStartsAtOneTenthOfABitPerPixelAndOkAtSixHundredths() {
        assertEquals(0.10, StreamDetail.GOOD_BPP, 0.0);
        assertEquals(0.06, StreamDetail.OK_BPP, 0.0);
        assertEquals(StreamDetail.Level.GOOD, StreamDetail.level(0.10));
        assertEquals(StreamDetail.Level.GOOD, StreamDetail.level(0.25));
        assertEquals(StreamDetail.Level.OK, StreamDetail.level(0.0999));
        assertEquals(StreamDetail.Level.OK, StreamDetail.level(0.06));
        assertEquals(StreamDetail.Level.LOW, StreamDetail.level(0.0599));
        assertEquals(StreamDetail.Level.LOW, StreamDetail.level(0.0));
    }

    @Test
    public void bitsPerPixelIsBitrateOverPixelsTimesFrameRate() {
        // 11 Mb/s at 1080p45: 11,000,000 / (1920 x 1080 x 45) is 0.118.
        assertEquals(0.1179, StreamDetail.bitsPerPixel(wide(1080, 45, 11_000)), 0.0001);
        assertEquals("0.12", StreamDetail.bppText(wide(1080, 45, 11_000)));
        // 6 Mb/s at 1080p60: 0.048.
        assertEquals(0.0482, StreamDetail.bitsPerPixel(wide(1080, 60, 6_000)), 0.0001);
        assertEquals("0.05", StreamDetail.bppText(wide(1080, 60, 6_000)));
    }

    @Test
    public void theMockUpExamplesReadAsTheMockUpSays() {
        // "Try 1080p, 45 fps, 11 Mb/s: it reads Good. Then try 60 fps at 6 Mb/s."
        assertEquals(StreamDetail.Level.GOOD, StreamDetail.level(wide(1080, 45, 11_000)));
        assertEquals(StreamDetail.Level.LOW, StreamDetail.level(wide(1080, 60, 6_000)));
        assertEquals(StreamDetail.Level.OK, StreamDetail.level(wide(1080, 60, 10_000)));
    }

    @Test
    public void moreFramesNeedMoreBitrateForTheSameDetail() {
        assertTrue(StreamDetail.bitsPerPixel(wide(1080, 30, 8_000)) > StreamDetail.bitsPerPixel(wide(1080, 60, 8_000)));
        assertTrue(StreamDetail.bitsPerPixel(wide(720, 60, 8_000)) > StreamDetail.bitsPerPixel(wide(1080, 60, 8_000)));
    }

    @Test
    public void aPhonesNativeShapeCountsPixelsInTheSixteenByNineFrame() {
        assertEquals(StreamDetail.bitsPerPixel(wide(1080, 60, 15_000)),
                StreamDetail.bitsPerPixel(new Step(1080, 60, 15_000)), 0.0);
    }

    @Test
    public void thePhoneLineIsOneSentenceWithTheFigureAndTheRate() {
        assertEquals("About 0.12 bits per pixel: good detail at 45 fps.",
                StreamDetail.phoneLine(wide(1080, 45, 11_000)));
        assertEquals("About 0.08 bits per pixel: fair detail at 60 fps, soft in fast scenes.",
                StreamDetail.phoneLine(wide(1080, 60, 10_000)));
        assertEquals("About 0.05 bits per pixel: soft, blocky detail at 60 fps. Raise the bitrate or lower the frame rate.",
                StreamDetail.phoneLine(wide(1080, 60, 6_000)));
    }

    @Test
    public void theTvLineFollowsTheMockUpWords() {
        assertEquals("Detail per frame: 0.12 bits per pixel. Plenty for this frame rate.",
                StreamDetail.tvLine(wide(1080, 45, 11_000)));
        assertEquals("Detail per frame: 0.08 bits per pixel. Fine for most games, soft in fast scenes.",
                StreamDetail.tvLine(wide(1080, 60, 10_000)));
        assertEquals("Detail per frame: 0.05 bits per pixel. Expect blockiness in motion. "
                + "Raise the bitrate or lower the frame rate.", StreamDetail.tvLine(wide(1080, 60, 6_000)));
    }

    @Test
    public void theWordsAreGoodOkAndLow() {
        assertEquals("Good", StreamDetail.Level.GOOD.word);
        assertEquals("OK", StreamDetail.Level.OK.word);
        assertEquals("Low", StreamDetail.Level.LOW.word);
    }

    @Test
    public void theTvSharpStepReadsGoodAndTheLeanestOnesDoNotCrash() {
        assertEquals(StreamDetail.Level.GOOD, StreamDetail.level(StreamPlan.ladder(true).get(0)));
        for (Step s : StreamPlan.ladder(true)) assertTrue(s.toString(), StreamDetail.bitsPerPixel(s) > 0);
        for (Step s : StreamPlan.ladder(false)) assertTrue(s.toString(), StreamDetail.bitsPerPixel(s) > 0);
    }

    @Test
    public void noTextUsesAnEmDash() {
        String dash = String.valueOf((char) 0x2014);
        for (Step s : StreamPlan.ladder(true)) {
            assertFalse(StreamDetail.phoneLine(s).contains(dash));
            assertFalse(StreamDetail.tvLine(s).contains(dash));
        }
    }
}
