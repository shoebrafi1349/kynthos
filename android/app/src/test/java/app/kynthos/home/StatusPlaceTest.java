package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StatusPlaceTest {
    private static void assertHome(StatusBar.Place p) {
        assertEquals(StatusBar.CITY, p.name);
        assertEquals(StatusBar.DEFAULT_LAT, p.lat, 1e-9);
        assertEquals(StatusBar.DEFAULT_LON, p.lon, 1e-9);
    }

    @Test
    public void nothingSavedMeansTheDefault() {
        assertHome(StatusBar.placeFrom(null, null, null, true));
        assertHome(StatusBar.placeFrom("", "1", "2", true));
    }

    @Test
    public void aSavedPlaceIsUsed() {
        StatusBar.Place p = StatusBar.placeFrom("Pune", "18.5204", "73.8567", true);
        assertEquals("Pune", p.name);
        assertEquals(18.5204, p.lat, 1e-9);
        assertEquals(73.8567, p.lon, 1e-9);
    }

    @Test
    public void unusableCoordinatesFallBackToTheDefault() {
        assertHome(StatusBar.placeFrom("Pune", "abc", "73", true));
        assertHome(StatusBar.placeFrom("Pune", "95", "73", true));
        assertHome(StatusBar.placeFrom("Pune", "18", "190", true));
        assertHome(StatusBar.placeFrom("Pune", "NaN", "73", true));
    }
}
