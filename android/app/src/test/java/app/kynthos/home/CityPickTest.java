package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class CityPickTest {
    @Test
    public void publicBuildsAskOnlyWhenNoCityIsSaved() {
        assertTrue(CityPick.needsAsking(false, null, null, null));
        assertTrue(CityPick.needsAsking(false, "Pune", "abc", "73"));
        assertFalse(CityPick.needsAsking(false, "Pune", "18.5204", "73.8567"));
    }

    @Test
    public void privateBuildsNeverAsk() {
        assertFalse(CityPick.needsAsking(true, null, null, null));
    }

    @Test
    public void defaultCityOnlyInPrivateBuilds() {
        assertNull(StatusBar.placeFrom(null, null, null, false));
        assertNull(StatusBar.placeFrom("", "1", "2", false));
        assertEquals(StatusBar.CITY, StatusBar.placeFrom(null, null, null, true).name);
        assertEquals("Pune", StatusBar.placeFrom("Pune", "18.5", "73.8", false).name);
    }

    @Test
    public void resultsBecomeLabelledPlaces() {
        String json = "{\"results\":[{\"name\":\"Pune\",\"latitude\":18.5196,\"longitude\":73.8554,"
                + "\"admin1\":\"Maharashtra\",\"country\":\"India\"},"
                + "{\"name\":\"Singapore\",\"latitude\":1.28967,\"longitude\":103.85007,\"admin1\":\"Singapore\","
                + "\"country\":\"Singapore\"},{\"name\":\"\",\"latitude\":1,\"longitude\":2},{\"name\":\"NoCoords\"}]}";
        List<StatusBar.Place> p = CityPick.parse(json);
        assertEquals(2, p.size());
        assertEquals("Pune, Maharashtra, India", p.get(0).name);
        assertEquals(18.5196, p.get(0).lat, 1e-9);
        assertEquals("Singapore", p.get(1).name);
    }

    @Test
    public void noResultsOrBadJsonIsEmpty() {
        assertTrue(CityPick.parse("{\"generationtime_ms\":0.5}").isEmpty());
        assertTrue(CityPick.parse("not json").isEmpty());
        assertTrue(CityPick.parse("[]").isEmpty());
    }

    @Test
    public void atMostFourResults() {
        StringBuilder sb = new StringBuilder("{\"results\":[");
        for (int i = 0; i < 7; i++) sb.append(i > 0 ? "," : "").append("{\"name\":\"C").append(i).append("\",\"latitude\":1,\"longitude\":2}");
        assertEquals(4, CityPick.parse(sb.append("]}").toString()).size());
    }

    @Test
    public void theStatusBarShowsJustTheCity() {
        assertEquals("Pune", CityPick.shortName("Pune, Maharashtra, India"));
        assertEquals("Pune", CityPick.shortName("Pune"));
    }
}
