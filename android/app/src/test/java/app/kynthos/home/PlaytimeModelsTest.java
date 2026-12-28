package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Unit tests for {@link PlaytimeModels} JSON parsing and desk minute calculation. */
public class PlaytimeModelsTest {
    private static final String SAMPLE_SUMMARY_JSON = "{"
            + "\"range\":\"month\","
            + "\"total_minutes\":720,"
            + "\"total_stream_minutes\":480,"
            + "\"extra_top_field\":\"ignored\","
            + "\"per_game\":["
            + "{\"game_key\":\"steam-100\",\"name\":\"Quest Three\",\"minutes\":420,\"stream_minutes\":300,\"extra_game_field\":99},"
            + "{\"game_key\":\"apollo:app-200\",\"name\":\"Desktop App\",\"minutes\":180,\"stream_minutes\":120},"
            + "{\"game_key\":\"epic-300\",\"name\":\"Star Horizon\",\"minutes\":120,\"stream_minutes\":60}"
            + "],"
            + "\"per_day\":["
            + "{\"date\":\"2026-12-15\",\"minutes\":90,\"extra_day_field\":true},"
            + "{\"date\":\"2026-12-16\",\"minutes\":0},"
            + "{\"date\":\"2026-12-17\",\"minutes\":150}"
            + "]"
            + "}";

    private static final String SAMPLE_GAME_JSON = "{"
            + "\"game_key\":\"steam-100\","
            + "\"minutes_month\":420,"
            + "\"last_played\":\"2026-12-17\","
            + "\"unknown_flag\":true"
            + "}";

    @Test
    public void parseSummaryKeepsAllFieldsOrderAndIgnoresUnknownFields() {
        PlaytimeModels.Summary s = PlaytimeModels.parseSummary(SAMPLE_SUMMARY_JSON);
        assertNotNull(s);
        assertEquals("month", s.range);
        assertEquals(720L, s.total_minutes);
        assertEquals(480L, s.total_stream_minutes);
        assertEquals(240L, PlaytimeModels.deskMinutes(s));

        assertNotNull(s.per_game);
        assertEquals(3, s.per_game.size());
        assertEquals("steam-100", s.per_game.get(0).game_key);
        assertEquals("Quest Three", s.per_game.get(0).name);
        assertEquals(420L, s.per_game.get(0).minutes);
        assertEquals(300L, s.per_game.get(0).stream_minutes);
        assertEquals(120L, PlaytimeModels.deskMinutes(s.per_game.get(0)));

        // Order returned by PC is kept as-is.
        assertEquals("apollo:app-200", s.per_game.get(1).game_key);
        assertEquals("epic-300", s.per_game.get(2).game_key);

        assertNotNull(s.per_day);
        assertEquals(3, s.per_day.size());
        assertEquals("2026-12-15", s.per_day.get(0).date);
        assertEquals(90L, s.per_day.get(0).minutes);
        assertEquals("2026-12-16", s.per_day.get(1).date);
        assertEquals(0L, s.per_day.get(1).minutes);
        assertEquals("2026-12-17", s.per_day.get(2).date);
        assertEquals(150L, s.per_day.get(2).minutes);
    }

    @Test
    public void parseSummaryHandlesMissingOptionalFieldsAndEmptyPerGame() {
        PlaytimeModels.Summary emptyGames = PlaytimeModels.parseSummary(
                "{\"range\":\"week\",\"total_minutes\":0,\"total_stream_minutes\":0,\"per_game\":[],\"per_day\":[]}");
        assertNotNull(emptyGames);
        assertTrue(emptyGames.per_game.isEmpty());
        assertTrue(emptyGames.per_day.isEmpty());
        assertEquals(0L, PlaytimeModels.deskMinutes(emptyGames));

        PlaytimeModels.Summary minimal = PlaytimeModels.parseSummary("{\"total_minutes\":60}");
        assertNotNull(minimal);
        assertNull(minimal.range);
        assertEquals(60L, minimal.total_minutes);
        assertEquals(0L, minimal.total_stream_minutes);
        assertEquals(60L, PlaytimeModels.deskMinutes(minimal));
        assertNotNull(minimal.per_game);
        assertTrue(minimal.per_game.isEmpty());
        assertNotNull(minimal.per_day);
        assertTrue(minimal.per_day.isEmpty());
    }

    @Test
    public void parseGameInfoHandlesFullNullLastPlayedMissingFieldsAndUnknownFields() {
        PlaytimeModels.GameInfo g = PlaytimeModels.parseGameInfo(SAMPLE_GAME_JSON);
        assertNotNull(g);
        assertEquals("steam-100", g.game_key);
        assertEquals(420L, g.minutes_month);
        assertEquals("2026-12-17", g.last_played);

        PlaytimeModels.GameInfo nullLast = PlaytimeModels.parseGameInfo(
                "{\"game_key\":\"apollo:xyz\",\"minutes_month\":0,\"last_played\":null,\"extra\":123}");
        assertNotNull(nullLast);
        assertEquals("apollo:xyz", nullLast.game_key);
        assertEquals(0L, nullLast.minutes_month);
        assertNull(nullLast.last_played);

        PlaytimeModels.GameInfo missingOptional = PlaytimeModels.parseGameInfo("{\"minutes_month\":90}");
        assertNotNull(missingOptional);
        assertNull(missingOptional.game_key);
        assertEquals(90L, missingOptional.minutes_month);
        assertNull(missingOptional.last_played);
    }

    @Test
    public void parseReturnsNullForBlankOrMalformedJson() {
        assertNull(PlaytimeModels.parseSummary(null));
        assertNull(PlaytimeModels.parseSummary(""));
        assertNull(PlaytimeModels.parseSummary("[]"));
        assertNull(PlaytimeModels.parseSummary("{bad"));

        assertNull(PlaytimeModels.parseGameInfo(null));
        assertNull(PlaytimeModels.parseGameInfo("   "));
        assertNull(PlaytimeModels.parseGameInfo("[]"));
        assertNull(PlaytimeModels.parseGameInfo("{bad"));
    }

    @Test
    public void deskMinutesClampsNegativeValuesAndOverflows() {
        assertEquals(0L, PlaytimeModels.deskMinutes((PlaytimeModels.Summary) null));
        assertEquals(0L, PlaytimeModels.deskMinutes((PlaytimeModels.GameEntry) null));
        assertEquals(30L, PlaytimeModels.deskMinutes(90L, 60L));
        assertEquals(0L, PlaytimeModels.deskMinutes(60L, 90L));
        assertEquals(0L, PlaytimeModels.deskMinutes(-10L, 5L));
        assertEquals(45L, PlaytimeModels.deskMinutes(45L, -5L));
    }
}
