package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** Unit tests for {@link PlaytimeFormat} duration formatting, ordering, and weekday labels. */
public class PlaytimeFormatTest {
    @Test
    public void formatHoursCoversZeroMinutesHourAndLargeTotals() {
        assertEquals("0 h", PlaytimeFormat.formatHours(0));
        assertEquals("0 h", PlaytimeFormat.formatHours(-15));
        assertEquals("1 min", PlaytimeFormat.formatHours(1));
        assertEquals("59 min", PlaytimeFormat.formatHours(59));
        assertEquals("1 h", PlaytimeFormat.formatHours(60));
        assertEquals("1.5 h", PlaytimeFormat.formatHours(90));
        assertEquals("12 h", PlaytimeFormat.formatHours(720));
        assertEquals("12.5 h", PlaytimeFormat.formatHours(750));
        assertEquals("50 h", PlaytimeFormat.formatHours(3000));
    }

    @Test
    public void homeRowAndGameLineFormatAndHideZero() {
        assertEquals("-", PlaytimeFormat.homeRowValue(null));

        PlaytimeModels.Summary summary = new PlaytimeModels.Summary();
        summary.total_minutes = 720;
        summary.total_stream_minutes = 480;
        assertEquals("12 h this month", PlaytimeFormat.homeRowValue(summary));
        assertEquals("Streams and desk play (8 h streamed, 4 h at desk)",
                PlaytimeFormat.breakdownLine(summary));

        assertNull(PlaytimeFormat.gameMonthLine(null));
        PlaytimeModels.GameInfo zero = new PlaytimeModels.GameInfo();
        zero.minutes_month = 0;
        assertNull(PlaytimeFormat.gameMonthLine(zero));

        PlaytimeModels.GameInfo active = new PlaytimeModels.GameInfo();
        active.minutes_month = 90;
        assertEquals("1.5 h this month", PlaytimeFormat.gameMonthLine(active));
    }

    @Test
    public void playedGamesKeepsPcOrderAndFiltersZeroMinutes() {
        PlaytimeModels.Summary summary = PlaytimeModels.parseSummary("{"
                + "\"per_game\":["
                + "{\"game_key\":\"g1\",\"name\":\"First Game\",\"minutes\":120,\"stream_minutes\":60},"
                + "{\"game_key\":\"g2\",\"name\":\"Second Game\",\"minutes\":240,\"stream_minutes\":120},"
                + "{\"game_key\":\"g3\",\"name\":\"Zero Game\",\"minutes\":0,\"stream_minutes\":0}"
                + "]}");
        List<PlaytimeModels.GameEntry> played = PlaytimeFormat.playedGames(summary);
        assertEquals(2, played.size());
        assertEquals("g1", played.get(0).game_key);
        assertEquals("g2", played.get(1).game_key);

        Map<String, Long> byGame = PlaytimeFormat.minutesByGame(summary);
        assertEquals(Long.valueOf(120L), byGame.get("g1"));
        assertEquals(Long.valueOf(240L), byGame.get("g2"));
        assertEquals(Long.valueOf(0L), byGame.get("g3"));
    }

    @Test
    public void weekdayLabelsStayExactAcrossTimeZonesAndKeepOrder() {
        TimeZone ny = TimeZone.getTimeZone("America/New_York");
        TimeZone utc = TimeZone.getTimeZone("UTC");
        TimeZone tokyo = TimeZone.getTimeZone("Asia/Tokyo");

        assertEquals("Thu", PlaytimeFormat.weekdayLabel("2026-12-17", ny));
        assertEquals("Thu", PlaytimeFormat.weekdayLabel("2026-12-17", utc));
        assertEquals("Thu", PlaytimeFormat.weekdayLabel("2026-12-17", tokyo));
        assertEquals("T", PlaytimeFormat.weekdayInitial("2026-12-17", ny));
        assertEquals("17 Dec", PlaytimeFormat.shortDayMonth("2026-12-17", ny));

        PlaytimeModels.DayEntry mon = new PlaytimeModels.DayEntry();
        mon.date = "2026-12-14";
        mon.minutes = 0;
        PlaytimeModels.DayEntry tue = new PlaytimeModels.DayEntry();
        tue.date = "2026-12-15";
        tue.minutes = 90;
        PlaytimeModels.DayEntry wed = new PlaytimeModels.DayEntry();
        wed.date = "2026-12-16";
        wed.minutes = 60;

        assertEquals(Arrays.asList("Mon", "Tue", "Wed"),
                PlaytimeFormat.weekdayLabels(Arrays.asList(mon, tue, wed), ny));
        assertEquals("Mon, 14 Dec: no play", PlaytimeFormat.dayDetailLine(mon, ny));
        assertEquals("Tue, 15 Dec: 1.5 h", PlaytimeFormat.dayDetailLine(tue, ny));

        assertEquals("", PlaytimeFormat.weekdayLabel("bad-date", utc));
        assertEquals("", PlaytimeFormat.weekdayLabel("2026-02-30", utc));
        assertTrue(PlaytimeFormat.weekdayLabels(Collections.<PlaytimeModels.DayEntry>emptyList(), utc).isEmpty());
    }

    @Test
    public void libraryKeyAndMonthHelpersWork() {
        assertTrue(PlaytimeFormat.isLibraryGameKey("steam-100"));
        assertFalse(PlaytimeFormat.isLibraryGameKey("apollo:uuid-1"));
        assertFalse(PlaytimeFormat.isLibraryGameKey(""));
        assertFalse(PlaytimeFormat.isLibraryGameKey(null));

        assertEquals("Unknown game", PlaytimeFormat.displayGameName(null));
        assertEquals("Space Quest", PlaytimeFormat.displayGameName("Space Quest v1.2 + 4 DLCs"));

        // 2026-12-17T12:00:00Z
        long dec17Ms = 1797508800000L;
        TimeZone utc = TimeZone.getTimeZone("UTC");
        assertEquals("Dec", PlaytimeFormat.monthShortName(0, utc, dec17Ms));
        assertEquals("Nov", PlaytimeFormat.monthShortName(-1, utc, dec17Ms));
        assertEquals("December 2026", PlaytimeFormat.monthTitle(0, utc, dec17Ms));
        assertEquals("November 2026", PlaytimeFormat.monthTitle(-1, utc, dec17Ms));
    }
}
