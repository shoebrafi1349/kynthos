package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** The phone-to-TV event channel's pure rules on the TV: parsing, cursor, caps, policy, back-off, strokes. */
public class TvEventsLogicTest {
    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    public void parsesEventsAndSkipsMalformedItems() {
        List<TvEventsLogic.Event> e = TvEventsLogic.parseEvents(
                "[{\"id\":3,\"kind\":\"message.show\",\"data\":{\"text\":\"hi\"}},"
                        + "{\"id\":\"x\",\"kind\":\"message.show\"},"
                        + "{\"kind\":\"board.clear\"},"
                        + "{\"id\":0,\"kind\":\"board.clear\"},"
                        + "5,"
                        + "{\"id\":4,\"kind\":\"board.clear\",\"data\":null}]");
        assertEquals(2, e.size());
        assertEquals(3, e.get(0).id);
        assertEquals("hi", e.get(0).data.get("text").getAsString());
        assertEquals(4, e.get(1).id);
        assertTrue(e.get(1).data.entrySet().isEmpty());
    }

    @Test
    public void unreadableAnswersGiveNoEvents() {
        assertTrue(TvEventsLogic.parseEvents(null).isEmpty());
        assertTrue(TvEventsLogic.parseEvents("").isEmpty());
        assertTrue(TvEventsLogic.parseEvents("{not json").isEmpty());
        assertTrue(TvEventsLogic.parseEvents("{\"id\":1}").isEmpty());
    }

    @Test
    public void cursorIsTheHighestIdSeenAndNeverGoesBack() {
        List<TvEventsLogic.Event> e = TvEventsLogic.parseEvents(
                "[{\"id\":7,\"kind\":\"a\"},{\"id\":9,\"kind\":\"a\"},{\"id\":8,\"kind\":\"a\"}]");
        assertEquals(9, TvEventsLogic.nextCursor(4, e));
        assertEquals(20, TvEventsLogic.nextCursor(20, e));
        assertEquals(5, TvEventsLogic.nextCursor(5, TvEventsLogic.parseEvents("[]")));
    }

    @Test
    public void textIsCappedStrippedAndNeverEmpty() {
        assertEquals("abc", TvEventsLogic.capText("  abc  ", 200));
        assertEquals("abcde", TvEventsLogic.capText("abcdefgh", 5));
        assertEquals("ab", TvEventsLogic.capText("a\nb\u001B", 200));
        assertNull(TvEventsLogic.capText("   ", 200));
        assertNull(TvEventsLogic.capText(null, 200));
        StringBuilder long700 = new StringBuilder();
        for (int i = 0; i < 700; i++) long700.append('x');
        assertEquals(TvEventsLogic.MESSAGE_MAX, TvEventsLogic.capText(long700.toString(), TvEventsLogic.MESSAGE_MAX).length());
        assertEquals(TvEventsLogic.ANSWER_MAX, TvEventsLogic.capText(long700.toString(), TvEventsLogic.ANSWER_MAX).length());
    }

    @Test
    public void capCountsWholeCharactersNotHalfEmoji() {
        String s = "😀😀😀";
        assertEquals("😀😀", TvEventsLogic.capText(s, 2));
    }

    @Test
    public void textOfNeedsAStringTextField() {
        assertEquals("hi", TvEventsLogic.textOf(obj("{\"text\":\"hi\"}"), 200));
        assertNull(TvEventsLogic.textOf(obj("{\"text\":5}"), 200));
        assertNull(TvEventsLogic.textOf(obj("{}"), 200));
        assertNull(TvEventsLogic.textOf(null, 200));
    }

    @Test
    public void photoIdsKeepPositiveNumbersOnceUpToTwenty() {
        assertEquals(Arrays.asList(3L, 5L), TvEventsLogic.photoIds(obj("{\"ids\":[3,\"x\",-1,5,3,0]}")));
        StringBuilder b = new StringBuilder("{\"ids\":[");
        for (int i = 1; i <= 30; i++) b.append(i).append(i < 30 ? "," : "");
        b.append("]}");
        assertEquals(20, TvEventsLogic.photoIds(obj(b.toString())).size());
        assertTrue(TvEventsLogic.photoIds(obj("{\"ids\":\"nope\"}")).isEmpty());
    }

    @Test
    public void layersByKind() {
        assertEquals(TvEventsLogic.Layer.CARD, TvEventsLogic.layerOf("message.show"));
        assertEquals(TvEventsLogic.Layer.CARD, TvEventsLogic.layerOf("answer.show"));
        assertEquals(TvEventsLogic.Layer.SKETCH, TvEventsLogic.layerOf("board.stroke"));
        assertEquals(TvEventsLogic.Layer.SKETCH, TvEventsLogic.layerOf("board.clear"));
        assertEquals(TvEventsLogic.Layer.SKETCH, TvEventsLogic.layerOf("board.close"));
        assertEquals(TvEventsLogic.Layer.FULL, TvEventsLogic.layerOf("photos.show"));
        assertEquals(TvEventsLogic.Layer.TYPE, TvEventsLogic.layerOf("type.text"));
        assertEquals(TvEventsLogic.Layer.NONE, TvEventsLogic.layerOf("rm -rf"));
        assertEquals(TvEventsLogic.Layer.NONE, TvEventsLogic.layerOf(null));
    }

    @Test
    public void backoffDoublesFromTwoSecondsToAMinute() {
        assertEquals(0, TvEventsLogic.backoffMs(0));
        assertEquals(2_000, TvEventsLogic.backoffMs(1));
        assertEquals(4_000, TvEventsLogic.backoffMs(2));
        assertEquals(8_000, TvEventsLogic.backoffMs(3));
        assertEquals(60_000, TvEventsLogic.backoffMs(6));
        assertEquals(60_000, TvEventsLogic.backoffMs(500));
    }

    @Test
    public void tooManyReadsWaitsAtLeastFifteenSeconds() {
        assertEquals(15_000, TvEventsLogic.tooManyBackoffMs(1));
        assertEquals(32_000, TvEventsLogic.tooManyBackoffMs(5));
    }

    @Test
    public void aQuickEmptyAnswerIsNotAllowedToSpin() {
        assertEquals(0, TvEventsLogic.gapAfterSuccessMs(20_000, 0));
        assertEquals(0, TvEventsLogic.gapAfterSuccessMs(10, 3));
        assertEquals(740, TvEventsLogic.gapAfterSuccessMs(10, 0));
        assertEquals(750, TvEventsLogic.gapAfterSuccessMs(-5, 0));
    }

    @Test
    public void parsesAStrokeBatch() {
        TvEventsLogic.Stroke s = TvEventsLogic.parseStroke(
                obj("{\"s\":7,\"c\":\"#FF2D55\",\"w\":0.012,\"p\":[0,0.5,1,1.5,-2,0.25]}"));
        assertNotNull(s);
        assertEquals(7, s.strokeId);
        assertEquals(0xFFFF2D55, s.color);
        assertEquals(0.012f, s.width, 1e-6f);
        assertFalse(s.erase);
        assertEquals(6, s.points.length);
        assertEquals(1f, s.points[3], 0f); // 1.5 clamped
        assertEquals(0f, s.points[4], 0f); // -2 clamped
    }

    @Test
    public void strokeFallsBackToSafeValuesAndRejectsBadPoints() {
        TvEventsLogic.Stroke s = TvEventsLogic.parseStroke(obj("{\"c\":\"red\",\"w\":9,\"e\":true,\"p\":[0.1,0.2,0.3]}"));
        assertNotNull(s);
        assertEquals(TvEventsLogic.STROKE_DEFAULT_COLOR, s.color);
        assertEquals(TvEventsLogic.STROKE_MAX_WIDTH, s.width, 0f);
        assertTrue(s.erase);
        assertEquals(2, s.points.length); // the odd last number is dropped
        assertNull(TvEventsLogic.parseStroke(obj("{\"p\":[0.1]}")));
        assertNull(TvEventsLogic.parseStroke(obj("{\"p\":[\"a\",\"b\"]}")));
        assertNull(TvEventsLogic.parseStroke(obj("{\"p\":5}")));
        assertNull(TvEventsLogic.parseStroke(obj("{}")));
        assertNull(TvEventsLogic.parseStroke(null));
    }

    @Test
    public void strokeBatchesAreCappedInPoints() {
        StringBuilder b = new StringBuilder("{\"p\":[");
        for (int i = 0; i < 1000; i++) b.append("0.5").append(i < 999 ? "," : "");
        b.append("]}");
        assertEquals(TvEventsLogic.STROKE_MAX_POINTS * 2, TvEventsLogic.parseStroke(obj(b.toString())).points.length);
    }

    @Test
    public void colourParsingIsStrict() {
        assertEquals(0xFF4CD6A0, TvEventsLogic.parseColor("#4CD6A0"));
        assertEquals(0xFFFFFFFF, TvEventsLogic.parseColor("#4CD6A"));
        assertEquals(0xFFFFFFFF, TvEventsLogic.parseColor("#GGGGGG"));
        assertEquals(0xFFFFFFFF, TvEventsLogic.parseColor(null));
    }

    @Test
    public void fractionsMapToScreenPixels() {
        assertEquals(0, TvEventsLogic.toPixel(0f, 1920));
        assertEquals(1919, TvEventsLogic.toPixel(1f, 1920));
        assertEquals(960, TvEventsLogic.toPixel(0.5f, 1920)); // 959.5 rounds up
        assertEquals(1079, TvEventsLogic.toPixel(7f, 1080));
        assertEquals(0, TvEventsLogic.toPixel(-3f, 1080));
        assertEquals(0, TvEventsLogic.toPixel(Float.NaN, 1080));
        assertEquals(0, TvEventsLogic.toPixel(0.5f, 1));
    }

    @Test
    public void pictureSampleSizeKeepsAtLeastScreenResolution() {
        assertEquals(1, TvEventsLogic.sampleSize(1920, 1080, 1920, 1080));
        assertEquals(1, TvEventsLogic.sampleSize(3000, 2000, 1920, 1080));
        assertEquals(2, TvEventsLogic.sampleSize(4000, 2200, 1920, 1080));
        assertEquals(4, TvEventsLogic.sampleSize(8000, 4400, 1920, 1080));
        assertEquals(1, TvEventsLogic.sampleSize(0, 0, 1920, 1080));
    }

    @Test
    public void aBoardClearCarriesTheBackdropTheNoneOrTheCappedKey() {
        assertEquals("apollo:abc", TvEventsLogic.backdropKey(obj("{\"bg\":\"apollo:abc\"}")));
        assertNull(TvEventsLogic.backdropKey(obj("{}")));
        assertNull(TvEventsLogic.backdropKey(null));
        assertNull(TvEventsLogic.backdropKey(obj("{\"bg\":5}")));
        String longKey = "k".repeat(500);
        assertEquals(TvEventsLogic.BACKDROP_KEY_MAX, TvEventsLogic.backdropKey(obj("{\"bg\":\"" + longKey + "\"}")).length());
    }

    @Test
    public void theHubsFromNameReplacesTheModelInBy() {
        com.google.gson.JsonObject d = new com.google.gson.JsonObject();
        d.addProperty("by", "SM-S928B");
        d.addProperty("text", "hi");
        com.google.gson.JsonObject named = TvEventsLogic.withFriendlyBy(d, "Example Phone");
        org.junit.Assert.assertEquals("Example Phone", named.get("by").getAsString());
        org.junit.Assert.assertEquals("SM-S928B", d.get("by").getAsString());
        org.junit.Assert.assertSame(d, TvEventsLogic.withFriendlyBy(d, ""));
        com.google.gson.JsonObject noBy = new com.google.gson.JsonObject();
        org.junit.Assert.assertSame(noBy, TvEventsLogic.withFriendlyBy(noBy, "Sam"));
    }
}
