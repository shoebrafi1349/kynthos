package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Test;

public class StreamHandoffTest {
    @After
    public void clearState() {
        PlayOnTv.clear();
    }

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void startDataCarriesTheGameTheReasonAndThePhone() {
        String json = StreamHandoff.startData("abc-1", "Elden Ring", "move", "Sam's phone");
        JsonObject d = obj(json);
        assertEquals("abc-1", d.get("app_uuid").getAsString());
        assertEquals("Elden Ring", d.get("name").getAsString());
        assertEquals("move", d.get("reason").getAsString());
        assertEquals("Sam's phone", d.get("from").getAsString());
    }

    @Test
    public void startDataLeavesOutAnEmptyPhoneName() {
        JsonObject d = obj(StreamHandoff.startData("abc-1", "Elden Ring", "play", "  "));
        assertFalse(d.has("from"));
    }

    @Test
    public void startDataIsNullWhenTheGameOrReasonIsMissing() {
        assertNull(StreamHandoff.startData(null, "G", "play", "x"));
        assertNull(StreamHandoff.startData("a", " ", "play", "x"));
        assertNull(StreamHandoff.startData("a", "G", "later", "x"));
        assertNull(StreamHandoff.startData("a", "G", null, "x"));
    }

    @Test
    public void startDataCutsLongNamesToWhatThePcAccepts() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500; i++) sb.append('a');
        JsonObject d = obj(StreamHandoff.startData("a", sb.toString(), "play", "x"));
        assertEquals(StreamHandoff.MAX_NAME_CHARS, d.get("name").getAsString().length());
    }

    @Test
    public void parseReadsWhatStartDataWrote() {
        StreamHandoff.Request r = StreamHandoff.parse(
                obj(StreamHandoff.startData("abc-1", "Elden Ring", "move", "Sam's phone")));
        assertNotNull(r);
        assertEquals("abc-1", r.appUuid);
        assertEquals("Elden Ring", r.name);
        assertTrue(r.isMove());
        assertEquals("Sam's phone", r.from);
    }

    @Test
    public void parseRefusesWhatCannotBeActedOn() {
        assertNull(StreamHandoff.parse(null));
        assertNull(StreamHandoff.parse(obj("{}")));
        assertNull(StreamHandoff.parse(obj("{\"app_uuid\":\"a\",\"name\":\"G\"}")));
        assertNull(StreamHandoff.parse(obj("{\"app_uuid\":\"a\",\"name\":\"G\",\"reason\":\"quit\"}")));
        assertNull(StreamHandoff.parse(obj("{\"app_uuid\":1,\"name\":\"G\",\"reason\":\"play\"}")));
    }

    @Test
    public void startLineSaysWhatIsHappeningOnTheTv() {
        StreamHandoff.Request play = new StreamHandoff.Request("a", "G", "play", "");
        StreamHandoff.Request move = new StreamHandoff.Request("a", "G", "move", "Sam's phone");
        StreamHandoff.Request anon = new StreamHandoff.Request("a", "G", "move", "");
        assertEquals("Starting on the PC", StreamHandoff.startLine(play));
        assertEquals("Taking over from Sam's phone", StreamHandoff.startLine(move));
        assertEquals("Taking over from a phone", StreamHandoff.startLine(anon));
        assertEquals("Starting", StreamHandoff.caption(play));
        assertEquals("Picking up the stream", StreamHandoff.caption(move));
    }

    @Test
    public void streamEventsBelongToTheirOwnLayer() {
        assertEquals(TvEventsLogic.Layer.STREAM, TvEventsLogic.layerOf("stream.start"));
        assertEquals(TvEventsLogic.Layer.STREAM, TvEventsLogic.layerOf("stream.stop"));
        assertEquals(TvEventsLogic.Layer.NONE, TvEventsLogic.layerOf("stream.other"));
    }

    @Test
    public void thePlayOnTvMarkIsKeptUntilCleared() {
        assertFalse(PlayOnTv.isOnTv("abc-1"));
        PlayOnTv.mark("abc-1", "Elden Ring");
        assertTrue(PlayOnTv.isOnTv("abc-1"));
        assertFalse(PlayOnTv.isOnTv("other"));
        assertEquals("Elden Ring", PlayOnTv.gameName());
        PlayOnTv.clear();
        assertNull(PlayOnTv.appUuid());
        assertFalse(PlayOnTv.isOnTv(null));
    }
}
