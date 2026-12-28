package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

public class TvStateTest {
    private static final long NOW = TvState.parseAt("2026-11-13T09:30:00+00:00");

    private static JsonObject answer(String at, String state) {
        return JsonParser.parseString("{\"state\":" + state + ",\"at\":" + (at == null ? "null" : "\"" + at + "\"") + "}")
                .getAsJsonObject();
    }

    @Test
    public void buildCarriesVolumeTrackAndScreen() {
        JsonObject d = TvState.build(new int[]{18, 30}, "Daisy", "Ashnikko", "Family home");
        assertEquals(18, d.get("volume").getAsInt());
        assertEquals(30, d.get("volume_max").getAsInt());
        assertEquals("Daisy", d.get("title").getAsString());
        assertEquals("Ashnikko", d.get("artist").getAsString());
        assertEquals("Family home", d.get("screen").getAsString());
    }

    @Test
    public void buildLeavesOutWhatTheTvDoesNotKnow() {
        JsonObject d = TvState.build(null, "", "", "");
        assertFalse(d.has("volume"));
        assertFalse(d.has("title"));
        assertFalse(d.has("screen"));
    }

    @Test
    public void buildCutsLongTexts() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 200; i++) b.append('x');
        JsonObject d = TvState.build(null, b.toString(), "", b.toString());
        assertEquals(TvPlaying.NOW_TEXT_MAX, d.get("title").getAsString().length());
        assertEquals(TvState.SCREEN_MAX, d.get("screen").getAsString().length());
    }

    @Test
    public void nowReadsAFreshAnswerFromThePc() {
        JsonObject a = answer("2026-11-13T09:29:30.123456+00:00",
                "{\"state\":\"on\",\"volume\":18,\"volume_max\":30,\"title\":\"Daisy\",\"artist\":\"Ashnikko\",\"screen\":\"Family home\"}");
        TvPlaying now = TvState.now(a, NOW);
        assertEquals(18, now.volume[0]);
        assertEquals(30, now.volume[1]);
        assertEquals("Daisy", now.title);
        assertEquals("Ashnikko", now.artist);
        assertEquals("Family home", TvState.screen(a, NOW));
    }

    @Test
    public void nowIsNothingWhenThePcHasNoStateOrItIsStale() {
        assertNull(TvState.now(answer("2026-11-13T09:29:30+00:00", "null"), NOW));
        assertNull(TvState.now(answer(null, "{\"state\":\"on\"}"), NOW));
        assertNull(TvState.now(answer("2026-11-13T09:20:00+00:00", "{\"state\":\"on\",\"volume\":3,\"volume_max\":30}"), NOW));
        assertNull(TvState.now(null, NOW));
        assertEquals("", TvState.screen(answer("2026-11-13T09:20:00+00:00", "{\"screen\":\"Netflix\"}"), NOW));
    }

    @Test
    public void parseAtReadsThePcTimeAndRefusesJunk() {
        assertEquals(1_794_562_200_000L, TvState.parseAt("2026-11-13T09:30:00+00:00"));
        assertEquals(0, TvState.parseAt("yesterday"));
        assertEquals(0, TvState.parseAt(null));
    }

    @Test
    public void sendsOnChangeOrWhenTheLastSendIsOld() {
        assertTrue(TvState.shouldSend(null, 0, "{}", 1000));
        assertFalse(TvState.shouldSend("{}", 1000, "{}", 1000 + TvState.KEEPALIVE_MS - 1));
        assertTrue(TvState.shouldSend("{}", 1000, "{}", 1000 + TvState.KEEPALIVE_MS));
        assertTrue(TvState.shouldSend("{\"a\":1}", 1000, "{\"a\":2}", 1001));
    }

    @Test
    public void buildCarriesTheInputAndHdmi1NameAndRefusesOtherInputs() {
        JsonObject d = TvState.build(null, "", "", "Family home", "hdmi1", "Set-top box");
        assertEquals("hdmi1", d.get("input").getAsString());
        assertEquals("Set-top box", d.get("hdmi1Name").getAsString());
        JsonObject plain = TvState.build(null, "", "", "", "kynthos", "HDMI 1");
        assertEquals("kynthos", plain.get("input").getAsString());
        assertFalse(plain.has("hdmi1Name"));
        assertFalse(TvState.build(null, "", "", "", "hdmi9", "").has("input"));
    }

    @Test
    public void theInputAndNameAreReadBackWhileFresh() {
        JsonObject fresh = answer("2026-11-13T09:29:30+00:00", "{\"input\":\"hdmi1\",\"hdmi1Name\":\"PlayStation\"}");
        assertEquals("hdmi1", TvState.input(fresh, NOW));
        assertEquals("PlayStation", TvState.hdmi1Name(fresh, NOW));
        JsonObject stale = answer("2026-11-13T09:20:00+00:00", "{\"input\":\"hdmi1\"}");
        assertEquals("", TvState.input(stale, NOW));
        assertEquals("", TvState.input(answer("2026-11-13T09:29:30+00:00", "{\"input\":\"junk\"}"), NOW));
        assertEquals("", TvState.hdmi1Name(null, NOW));
    }
}
