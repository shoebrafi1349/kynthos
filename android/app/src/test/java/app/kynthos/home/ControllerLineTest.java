package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class ControllerLineTest {
    @Test
    public void chipNamesTheFirstController() {
        assertEquals("Controller: Lumoro connected", ControllerLine.chip(Arrays.asList("Lumoro", "Kreo Mirage")));
    }

    @Test
    public void chipIsNullWithoutAController() {
        assertNull(ControllerLine.chip(Collections.<String>emptyList()));
        assertNull(ControllerLine.chip(null));
        assertNull(ControllerLine.chip(Collections.singletonList("   ")));
    }

    @Test
    public void longNamesAreCutAndSpacesTidied() {
        assertEquals("Kreo Mirage", ControllerLine.clean("  Kreo   Mirage "));
        assertTrue(ControllerLine.clean("A very long controller name that goes on").length() <= 24);
    }

    @Test
    public void launchWindowIsNinetySeconds() {
        assertTrue(ControllerLine.isRecentLaunch(100_000L, 50_000L));
        assertFalse(ControllerLine.isRecentLaunch(200_000L, 50_000L));
        assertFalse(ControllerLine.isRecentLaunch(100_000L, 0L));
        assertFalse(ControllerLine.isRecentLaunch(10_000L, 50_000L));
    }

    @Test
    public void phoneLineMatchesTheMockUp() {
        assertEquals("Use the controller on the TV.", ControllerLine.PHONE_LEAD);
        assertTrue(ControllerLine.PHONE_REST.contains("the TV tab still works"));
    }
}
