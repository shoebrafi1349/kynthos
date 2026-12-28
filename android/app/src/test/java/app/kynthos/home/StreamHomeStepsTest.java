package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class StreamHomeStepsTest {
    @Test
    public void aTallScreenGets1440pFirstThen1080p() {
        List<StreamPlan.Step> s = StreamPlan.homeSteps(1440);
        assertEquals(4, s.size());
        assertEquals(1440, s.get(0).height);
        assertEquals(60, s.get(0).fps);
        assertEquals(40_000, s.get(0).kbps);
        assertEquals(1080, s.get(s.size() - 1).height);
        for (StreamPlan.Step step : s) assertEquals(StreamPlan.Shape.NATIVE, step.shape);
    }

    @Test
    public void a1080ScreenGetsOnlyThe1080pHomeSteps() {
        List<StreamPlan.Step> s = StreamPlan.homeSteps(1080);
        assertEquals(2, s.size());
        for (StreamPlan.Step step : s) assertEquals(1080, step.height);
    }

    @Test
    public void aSmallScreenGetsNoHomeSteps() {
        assertEquals(0, StreamPlan.homeSteps(720).size());
    }

    @Test
    public void autoStartsAtHomeOn1080p60At20() {
        StreamPlan.Step first = StreamPlan.homeAutoStart(1440);
        assertEquals(1080, first.height);
        assertEquals(60, first.fps);
        assertEquals(20_000, first.kbps);
    }

    @Test
    public void thePhoneOffersItsOwnShapeOnly() {
        for (StreamCustom.Size size : StreamCustom.SIZES) {
            assertEquals(StreamPlan.Shape.NATIVE, size.shape);
        }
        List<StreamCustom.Size> s24 = StreamCustom.sizes(1440);
        assertEquals(1440, s24.get(0).height);
        assertTrue(StreamCustom.sizes(1080).get(0).height <= 1080);
    }
}
