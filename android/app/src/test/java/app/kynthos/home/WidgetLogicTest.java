package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.TimeZone;

/** The round 102 widgets' decisions (round-102-widgets.html). */
public class WidgetLogicTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    private static PlaytimeModels.Summary summary(Object... datesAndMinutes) {
        PlaytimeModels.Summary s = new PlaytimeModels.Summary();
        s.per_day = new ArrayList<>();
        s.per_game = new ArrayList<>();
        for (int i = 0; i < datesAndMinutes.length; i += 2) {
            PlaytimeModels.DayEntry d = new PlaytimeModels.DayEntry();
            d.date = (String) datesAndMinutes[i];
            d.minutes = (Integer) datesAndMinutes[i + 1];
            s.per_day.add(d);
        }
        return s;
    }

    private static void game(PlaytimeModels.Summary s, String key, long minutes) {
        PlaytimeModels.GameEntry g = new PlaytimeModels.GameEntry();
        g.game_key = key;
        g.minutes = minutes;
        s.per_game.add(g);
    }

    @Test
    public void eachWidgetPicksItsMockUpSizeFromTheLaunchersSize() {
        assertEquals(WidgetLogic.Dims.S4X2, WidgetLogic.dashDims(358, 184));
        assertEquals(WidgetLogic.Dims.S4X3, WidgetLogic.dashDims(358, 284));
        assertEquals(WidgetLogic.Dims.S2X2, WidgetLogic.playDims(173, 173));
        assertEquals(WidgetLogic.Dims.S4X2, WidgetLogic.playDims(358, 184));
        assertEquals(WidgetLogic.Dims.S4X3, WidgetLogic.playDims(358, 284));
        assertEquals(WidgetLogic.Dims.S2X2, WidgetLogic.gameDims(173, 173));
        assertEquals(WidgetLogic.Dims.S2X3, WidgetLogic.gameDims(173, 272));
        assertEquals(WidgetLogic.Dims.S4X2, WidgetLogic.gameDims(358, 184));
    }

    @Test
    public void picturesShrinkToFitTheBudget() {
        assertEquals(3f, WidgetLogic.scaleFor(3f, 5_000_000, 173 * 173), 0.001f);
        float scale = WidgetLogic.scaleFor(3.5f, 5_000_000, 3 * 358 * 284);
        assertTrue(3 * 4 * 358 * 284 * scale * scale <= 5_000_001);
    }

    @Test
    public void inkStaysReadableOnAnyAccent() {
        assertEquals(0xFF06131B, WidgetLogic.inkOn(0xFF7DD3FC));
        assertEquals(0xFF06131B, WidgetLogic.inkOn(0xFFFFD23F));
        assertEquals(0xFFFFFFFF, WidgetLogic.inkOn(0xFF7E22CE));
        assertEquals(0xFFFFFFFF, WidgetLogic.inkOn(0xFF9A5B00));
    }

    @Test
    public void durationsReadLikeTheMockUp() {
        assertEquals("45 min", WidgetLogic.duration(45));
        assertEquals("2 h", WidgetLogic.duration(120));
        assertEquals("1 h 05 min", WidgetLogic.duration(65));
        assertEquals("7 h 05", WidgetLogic.shortHours(425));
        assertArrayEquals(new String[]{"12", "h", "40", "min"}, WidgetLogic.bigParts(760, true));
        assertArrayEquals(new String[]{"12", "h", "40"}, WidgetLogic.bigParts(760, false));
        assertArrayEquals(new String[]{"0", "min"}, WidgetLogic.bigParts(0, true));
    }

    @Test
    public void theWeekEndsTodayAndFindsItsTallestDay() {
        WidgetLogic.Week w = WidgetLogic.week(
                summary("2026-12-16", 70, "2026-12-21", 210, "2026-12-22", 80), "2026-12-22");
        assertEquals("Wed", w.days[0].name);
        assertEquals("Tue", w.days[6].name);
        assertEquals(70, w.days[0].minutes);
        assertEquals(0, w.days[1].minutes);
        assertEquals(360, w.total);
        assertEquals(210, w.tallest);
        assertEquals(1f, w.fraction(5), 0.001f);
    }

    @Test
    public void anOldSavedWeekIsLinedUpByDate() {
        PlaytimeModels.Summary s = summary("2026-12-16", 70, "2026-12-20", 30);
        s.total_minutes = 100;
        game(s, "a", 100);
        WidgetLogic.Week w = WidgetLogic.week(s, "2026-12-23");
        assertEquals(30, w.days[3].minutes);
        assertEquals(30, w.total);
        WidgetLogic.Week later = WidgetLogic.week(s, "2027-01-05");
        assertEquals(0, later.total);
        assertEquals(0f, later.fraction(0), 0f);
        assertTrue(WidgetLogic.topGames(s, later, 3).isEmpty());
    }

    @Test
    public void theTopGamesAreAtMostThree() {
        PlaytimeModels.Summary s = summary("2026-12-22", 100);
        for (String key : new String[]{"a", "b", "c", "d"}) game(s, key, 25);
        assertEquals(3, WidgetLogic.topGames(s, WidgetLogic.week(s, "2026-12-22"), 3).size());
        assertEquals(0, WidgetLogic.week(null, "2026-12-22").total);
    }

    @Test
    public void tappingADayShowsItAndTappingAgainReturnsToTheWeek() {
        assertEquals(2, WidgetLogic.toggleDay(-1, 2));
        assertEquals(4, WidgetLogic.toggleDay(2, 4));
        assertEquals(-1, WidgetLogic.toggleDay(4, 4));
        assertEquals(-1, WidgetLogic.toggleDay(4, 9));
    }

    @Test
    public void theShortLineNamesTheDayAndItsGameWhenKnown() {
        WidgetLogic.Week w = WidgetLogic.week(summary("2026-12-21", 210), "2026-12-22");
        assertEquals("Your last seven days", WidgetLogic.dayLine(w, -1, null, true));
        assertEquals("Mon, 3 h 30 min, mostly Wukong", WidgetLogic.dayLine(w, 5, "Wukong", true));
        assertEquals("Mon", WidgetLogic.dayLine(w, 5, null, false));
        assertEquals("Tue, 0 min", WidgetLogic.dayLine(w, 6, "Wukong", true));
        assertEquals("No play in the last seven days",
                WidgetLogic.dayLine(WidgetLogic.week(null, "2026-12-22"), -1, null, true));
    }

    @Test
    public void onlyASecondTapWithinThreeSecondsShutsDown() {
        assertFalse(WidgetLogic.armed(0, 1000));
        assertTrue(WidgetLogic.armed(10_000, 12_999));
        assertFalse(WidgetLogic.armed(10_000, 13_000));
        assertFalse(WidgetLogic.armed(10_000, 60_000));
        assertFalse(WidgetLogic.armed(10_000, 500));
    }

    @Test
    public void aWaitEndsAndDoesNotSurviveARestart() {
        assertTrue(WidgetLogic.within(100_000, 50_000, 90_000));
        assertFalse(WidgetLogic.within(100_000, 100_000, 90_000));
        assertFalse(WidgetLogic.within(900_000, 50_000, 90_000));
    }

    @Test
    public void theStateSaysWhereTheGameRuns() {
        assertEquals("Asleep", text(false, false, false, false, null, false));
        assertEquals("Waking up", text(false, true, false, false, null, false));
        assertEquals("Awake", text(true, true, false, false, null, false));
        assertEquals("Playing on the TV", text(true, false, true, true, "TV", false));
        assertEquals("Playing on the TV", text(true, false, true, true, "Sharp", true));
        assertEquals("Playing on this phone", text(true, false, true, true, "My Phone", true));
        assertEquals("Playing on Laptop", text(true, false, true, true, "Laptop", false));
        assertEquals("Game running on the PC", text(true, false, true, false, "TV", false));
        assertEquals("Game running on the PC", text(true, false, true, true, null, false));
        assertEquals("On this phone", WidgetLogic.badgeText(WidgetLogic.PcState.PHONE, "x"));
    }

    private static String text(boolean online, boolean waking, boolean session, boolean connected, String device, boolean sent) {
        return WidgetLogic.stateText(
                WidgetLogic.pcState(online, waking, session, connected, device, "my phone", sent), device);
    }

    @Test
    public void aRunningGameIsResumedAndOtherwiseTheChoiceApplies() {
        assertEquals("resume", WidgetLogic.tapAction("open", true));
        assertEquals("open", WidgetLogic.tapAction("open", false));
        assertEquals("tv", WidgetLogic.tapAction("tv", false));
        assertEquals("ask", WidgetLogic.tapAction("ask", false));
        assertEquals("launch", WidgetLogic.tapAction("launch", false));
        assertEquals("launch", WidgetLogic.tapAction(null, false));
    }

    @Test
    public void oldGameChoicesMapOntoTheNewOnes() {
        assertEquals("logo", WidgetLogic.title(null, null, "", true));
        assertEquals("none", WidgetLogic.title(null, "none", "", true));
        assertEquals("none", WidgetLogic.title(null, "stats", "auto", false));
        assertEquals("text", WidgetLogic.title("text", "none", "", true));
        assertTrue(WidgetLogic.info(null, null));
        assertFalse(WidgetLogic.info(null, "title"));
        assertTrue(WidgetLogic.info(true, "title"));
    }

    @Test
    public void hoursAndLastPlayedInPlainWords() {
        assertEquals("61 h played", WidgetLogic.hoursPlayed(61 * 3600 + 100));
        assertEquals("40 min played", WidgetLogic.hoursPlayed(2400));
        // 2026-12-22 10:00 IST.
        long now = 1797913800000L;
        assertEquals("Played today", WidgetLogic.lastPlayed("2026-12-21T20:00:00Z", now, IST));
        assertEquals("Yesterday", WidgetLogic.lastPlayed("2026-12-21T10:00:00Z", now, IST));
        assertEquals("3 days ago", WidgetLogic.lastPlayed("2026-12-19T10:00:00Z", now, IST));
        assertEquals("Last week", WidgetLogic.lastPlayed("2026-12-14T10:00:00Z", now, IST));
        assertEquals("1 Nov", WidgetLogic.lastPlayed("2026-11-01T10:00:00Z", now, IST));
        assertEquals("", WidgetLogic.lastPlayed("soon", now, IST));
    }

    @Test
    public void theNextLookSkipsOffAndWrapsAround() {
        boolean[] skip = {true, false, false};
        assertEquals(1, WidgetLogic.nextLook(-1, new boolean[]{false, false}) + 1);
        assertEquals(2, WidgetLogic.nextLook(1, skip));
        assertEquals(1, WidgetLogic.nextLook(2, skip));
        assertEquals(-1, WidgetLogic.nextLook(0, new boolean[]{true}));
        assertNull(WidgetLogic.week(null, "2026-12-22").days[0].topGame);
    }

    @Test
    public void aDayTakesItsGameFromThePcAndHasNoneOnAnOlderPc() {
        PlaytimeModels.Summary s = summary("2026-12-21", 210, "2026-12-22", 80);
        s.per_day.get(0).top_game = "wukong";
        WidgetLogic.Week w = WidgetLogic.week(s, "2026-12-22");
        org.junit.Assert.assertEquals("wukong", w.days[5].topGame);
        org.junit.Assert.assertNull(w.days[6].topGame);
    }

    @Test
    public void posterSizeFitsTwoByThreeWithoutCropping() {
        float[] tall = WidgetLogic.posterSize(173, 272);
        assertEquals(173f, tall[0], 0.01f);
        assertEquals(259.5f, tall[1], 0.01f);

        float[] wide = WidgetLogic.posterSize(358, 184);
        assertEquals(122.67f, wide[0], 0.02f);
        assertEquals(184f, wide[1], 0.01f);

        float[] narrow = WidgetLogic.posterSize(80, 173);
        assertEquals(80f, narrow[0], 0.01f);
        assertEquals(120f, narrow[1], 0.01f);

        assertArrayEquals(new float[]{0f, 0f}, WidgetLogic.posterSize(0, 100), 0f);
    }

    @Test
    public void posterCornerRadiusScalesToPicturePixels() {
        assertEquals(26f * (360f / 173f), WidgetLogic.posterRadiusPx(173, 272, 360, 540, true), 0.05f);
        assertEquals(6f * (360f / 173f), WidgetLogic.posterRadiusPx(173, 272, 360, 540, false), 0.05f);
        assertEquals(26f * (540f / 184f), WidgetLogic.posterRadiusPx(358, 184, 360, 540, true), 0.05f);
        assertEquals(180f, WidgetLogic.posterRadiusPx(40, 110, 360, 540, true), 0.01f);
        assertEquals(0f, WidgetLogic.posterRadiusPx(173, 272, 0, 540, true), 0f);
    }

    @Test
    public void posterCustomiseShowsOnlyGameChoiceAndCorners() {
        assertEquals(WidgetLogic.WidgetKind.POSTER, WidgetLogic.widgetKind("app.kynthos.home.PosterWidget"));
        assertEquals(WidgetLogic.WidgetKind.GAME, WidgetLogic.widgetKind("app.kynthos.home.GameWidget"));
        assertEquals(0, WidgetLogic.customiseTabs(WidgetLogic.WidgetKind.POSTER).length);
        assertEquals("", WidgetLogic.defaultTab(WidgetLogic.WidgetKind.POSTER));
        assertEquals(3, WidgetLogic.customiseTabs(WidgetLogic.WidgetKind.GAME).length);
        assertEquals("Shows", WidgetLogic.defaultTab(WidgetLogic.WidgetKind.GAME));
        assertEquals("Look", WidgetLogic.defaultTab(WidgetLogic.WidgetKind.PLAY_TIME));

        java.util.Set<WidgetLogic.CustomiseOption> poster = WidgetLogic.customiseOptions(WidgetLogic.WidgetKind.POSTER);
        assertEquals(2, poster.size());
        assertTrue(poster.contains(WidgetLogic.CustomiseOption.GAME_CHOICE));
        assertTrue(poster.contains(WidgetLogic.CustomiseOption.CORNERS));

        java.util.Set<WidgetLogic.CustomiseOption> game = WidgetLogic.customiseOptions(WidgetLogic.WidgetKind.GAME);
        assertTrue(game.contains(WidgetLogic.CustomiseOption.GAME_PLAY_BUTTON));
        assertTrue(game.contains(WidgetLogic.CustomiseOption.GAME_PICTURE));
        assertTrue(game.contains(WidgetLogic.CustomiseOption.GAME_TAPS));
    }
}
