package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class RouteChipTest {
    @Test
    public void routesGetFamilyWords() {
        assertEquals("Cable route", RouteChip.label("Cable"));
        assertEquals("Wi-Fi", RouteChip.label("Wi-Fi"));
        assertEquals("Private link", RouteChip.label("Away"));
    }

    @Test
    public void unknownRouteGivesNoPill() {
        assertEquals("", RouteChip.label(""));
        assertEquals("", RouteChip.label(null));
        assertEquals("", RouteChip.label("Other"));
    }
}
