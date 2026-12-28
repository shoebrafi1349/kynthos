package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonParser;

import org.junit.Test;

public class TvNowLogicTest {
    private static StudioSnapshot snap(String json) {
        return StudioSnapshot.parse(JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    public void familyHomeShowsTheHomeWithMediaKeysAndNoSubLine() {
        TvNowLogic.Card c = TvNowLogic.card(true, "Family home", null, "");
        assertEquals(TvNowLogic.Kind.HOME, c.kind);
        assertEquals("Family home", c.title);
        assertEquals("", c.sub);
        assertTrue(c.media);
        assertFalse(c.idle);
        assertEquals(TvNowLogic.Kind.HOME, TvNowLogic.card(true, "", null, "").kind);
    }

    @Test
    public void screensaverIsIdleWithItsOwnWords() {
        TvNowLogic.Card c = TvNowLogic.card(true, "Screensaver", null, "");
        assertEquals(TvNowLogic.Kind.SAVER, c.kind);
        assertEquals("Screensaver", c.title);
        assertEquals("the wall is up \u00B7 any key on the remote wakes it", c.sub);
        assertEquals("SCREENSAVER", c.tag);
        assertTrue(c.idle);
        assertTrue(c.media);
        assertEquals("On the TV now \u00B7 idle", TvNowLogic.onLine(c));
    }

    @Test
    public void anAppShowsItsNameAndAnAppOnTheTv() {
        TvNowLogic.Card c = TvNowLogic.card(true, "YouTube", null, "");
        assertEquals(TvNowLogic.Kind.APP, c.kind);
        assertEquals("YouTube", c.title);
        assertEquals("an app on the TV", c.sub);
        assertTrue(c.media);
        assertEquals("On the TV now", TvNowLogic.onLine(c));
    }

    @Test
    public void hdmiShowsItsNameAndHidesTheMediaKeys() {
        TvNowLogic.Card plain = TvNowLogic.card(true, "Family home", "HDMI 1", "");
        assertEquals(TvNowLogic.Kind.HDMI, plain.kind);
        assertEquals("HDMI 1", plain.title);
        assertEquals("HDMI 1", plain.tag);
        assertEquals("HDMI input", plain.sub);
        assertFalse(plain.media);
        assertEquals("PlayStation \u00B7 HDMI input", TvNowLogic.card(true, "", "HDMI 1", "PlayStation").sub);
        assertEquals("HDMI input", TvNowLogic.card(true, "", "HDMI 1", "HDMI 1").sub);
        TvNowLogic.Card two = TvNowLogic.card(true, "", "HDMI 2", "PlayStation");
        assertEquals("HDMI 2", two.title);
        assertEquals("HDMI input", two.sub);
    }

    @Test
    public void aTvThatIsOffIsDarkWithNoMediaKeys() {
        TvNowLogic.Card c = TvNowLogic.card(false, "YouTube", "HDMI 1", "x");
        assertEquals(TvNowLogic.Kind.OFF, c.kind);
        assertEquals("TV is off", c.title);
        assertFalse(c.media);
        assertFalse(c.idle);
    }

    @Test
    public void sameLookIgnoresTheSubLine() {
        TvNowLogic.Card a = TvNowLogic.card(true, "", "HDMI 1", "Laptop");
        TvNowLogic.Card b = TvNowLogic.card(true, "", "HDMI 1", "");
        assertTrue(a.sameLook(b));
        assertFalse(a.sameLook(TvNowLogic.card(true, "", "HDMI 2", "")));
        assertFalse(a.sameLook(null));
    }

    @Test
    public void hdmiLabelFollowsTheInputTheTvReportsOrThePressInFlight() {
        StudioSnapshot onKynthos = snap("{\"tv\":{\"screen\":\"Netflix\",\"input\":{\"id\":\"kynthos\"}}}");
        assertNull(TvNowLogic.hdmiLabel(onKynthos, null));
        assertEquals("HDMI 1", TvNowLogic.hdmiLabel(onKynthos, "hdmi1"));
        StudioSnapshot onHdmi = snap("{\"tv\":{\"hdmi1Name\":\"Laptop\",\"input\":{\"id\":\"hdmi1\",\"isHdmi1\":true}}}");
        assertEquals("HDMI 1", TvNowLogic.hdmiLabel(onHdmi, null));
        assertNull(TvNowLogic.hdmiLabel(onHdmi, "kynthos"));
        StudioSnapshot two = snap("{\"tv\":{\"input\":{\"id\":\"hdmi2\",\"label\":\"HDMI 2\"},\"inputs\":["
                + "{\"id\":\"hdmi1\",\"label\":\"HDMI 1\",\"type\":\"hdmi\"},{\"id\":\"hdmi2\",\"label\":\"HDMI 2\",\"type\":\"hdmi\"}]}}");
        assertEquals("HDMI 2", TvNowLogic.hdmiLabel(two, null));
        assertNull(TvNowLogic.hdmiLabel(StudioSnapshot.empty(), null));
    }

    @Test
    public void theTileLetterIsTheNamesFirstLetterInCapitals() {
        assertEquals("Y", TvNowLogic.initial("youTube"));
        assertEquals("?", TvNowLogic.initial("  "));
        assertEquals("?", TvNowLogic.initial(null));
    }
}