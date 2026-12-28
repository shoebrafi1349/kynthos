package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The PC hotspot rule and the 1440p 120 fps offer. */
public class HotspotTest {
    private static final Endpoint HOME = Endpoint.of("192.168.1.101", 47110, "home", 24, true);
    private static final Endpoint HOTSPOT = Endpoint.of("192.168.137.1", 47110, "hotspot", 24, true);

    private static List<HomeRoute.Link> link(String ip) {
        return Collections.singletonList(new HomeRoute.Link(ip, 24));
    }

    @Test
    public void aPhoneInTheHotspotSubnetIsOnThePcHotspot() {
        assertTrue(Hotspot.onHotspot(Arrays.asList(HOME, HOTSPOT), link("192.168.137.23")));
    }

    @Test
    public void aPhoneOnTheRouterWifiIsNotOnTheHotspot() {
        assertFalse(Hotspot.onHotspot(Arrays.asList(HOME, HOTSPOT), link("192.168.1.30")));
        assertFalse(Hotspot.onHotspot(Collections.singletonList(HOME), link("192.168.137.23")));
        assertFalse(Hotspot.onHotspot(Arrays.asList(HOME, HOTSPOT), Collections.<HomeRoute.Link>emptyList()));
    }

    @Test
    public void onlyA120HzModeAtQhdCounts() {
        assertTrue(Hotspot.supports120At1440(Arrays.asList(
                new Hotspot.Mode(1440, 3120, 60f), new Hotspot.Mode(1440, 3120, 120f))));
        assertFalse(Hotspot.supports120At1440(Arrays.asList(
                new Hotspot.Mode(1080, 2340, 120f), new Hotspot.Mode(1440, 3120, 60f))));
        assertFalse(Hotspot.supports120At1440(Collections.<Hotspot.Mode>emptyList()));
    }

    @Test
    public void the120StepIsOfferedOnlyOnTheHotspotWithACapableScreen() {
        assertTrue(Hotspot.offers120(true, true));
        assertFalse(Hotspot.offers120(true, false));
        assertFalse(Hotspot.offers120(false, true));
    }

    @Test
    public void the120StepComesFirstOnlyWhenOfferedAndTheScreenIsTallEnough() {
        assertEquals(StreamPlan.HOTSPOT_TOP, StreamPlan.homeSteps(1440, true).get(0));
        assertEquals(1440, StreamPlan.homeSteps(1440, false).get(0).height);
        assertEquals(60, StreamPlan.homeSteps(1440, false).get(0).fps);
        // A phone set to 1080 never gets 1440 steps.
        assertEquals(1080, StreamPlan.homeSteps(1080, true).get(0).height);
    }

    @Test
    public void autoStillStartsAt1080p60EvenWhen120IsOffered() {
        StreamPlan.Step start = StreamPlan.homeAutoStart(1440);
        assertEquals(1080, start.height);
        assertEquals(60, start.fps);
        assertEquals(20_000, start.kbps);
    }

    @Test
    public void autoCanClimbToThe120StepAndStepsDownFromIt() {
        List<StreamPlan.Step> ladder = StreamPlan.withHomeSteps(StreamPlan.ladder(false), 1440, true);
        StreamPlan.Step top = StreamPlan.HOTSPOT_TOP;
        StreamPlan.Step below = StreamPlan.lowerStep(ladder, top);
        assertTrue(StreamPlan.isLeaner(below, top));
        assertEquals(top, StreamPlan.higherStep(ladder, below, top));
    }
}
