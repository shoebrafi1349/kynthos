package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

public class GamesHomeTextTest {
    private static final StreamPlan.Step STEP = new StreamPlan.Step(1080, 45, 11000, StreamPlan.Shape.STANDARD);

    @Test
    public void dateLineIsUpperCaseWithWeather() {
        TimeZone ist = TimeZone.getTimeZone("Asia/Kolkata");
        Calendar c = Calendar.getInstance(ist);
        c.clear();
        c.set(2026, Calendar.NOVEMBER, 1, 17, 19);
        assertEquals("SUNDAY 1 NOVEMBER · 32° MUMBAI",
                HomeText.dateLine(c.getTime(), ist, "☀ 32° Mumbai"));
        assertEquals("SUNDAY 1 NOVEMBER · 32° MUMBAI",
                HomeText.dateLine(c.getTime(), ist, "32° Mumbai"));
    }

    @Test
    public void dateLineWithoutAReadingHasNoWeather() {
        TimeZone ist = TimeZone.getTimeZone("Asia/Kolkata");
        Calendar c = Calendar.getInstance(ist);
        c.clear();
        c.set(2026, Calendar.NOVEMBER, 1, 17, 19);
        assertEquals("SUNDAY 1 NOVEMBER", HomeText.dateLine(c.getTime(), ist, ""));
        assertEquals("SUNDAY 1 NOVEMBER", HomeText.dateLine(c.getTime(), ist, null));
    }

    @Test
    public void clockPartsSplitTheSuffix() {
        assertArrayEquals(new String[]{"5:19", "PM"}, HomeText.clockParts("5:19 PM"));
        assertArrayEquals(new String[]{"20:51", ""}, HomeText.clockParts("20:51"));
        assertArrayEquals(new String[]{"", ""}, HomeText.clockParts(null));
    }

    @Test
    public void networkTextShowsMegabitsOrJustTheName() {
        assertEquals("Wi-Fi · 15 Mb/s", HomeText.networkText("Wi-Fi", 15000));
        assertEquals("Wi-Fi · 1 Mb/s", HomeText.networkText("Wi-Fi", 200));
        assertEquals("Wi-Fi", HomeText.networkText("Wi-Fi", 0));
    }

    @Test
    public void gamesPillsAreThree() {
        List<HomeText.GamePill> p = HomeText.gamesPills(true, "Example-PC", STEP);
        assertEquals(3, p.size());
        assertEquals("PC online", p.get(0).text);
        assertEquals(HomeText.GamePill.Kind.ONLINE, p.get(0).kind);
        assertEquals("1080p · 45 fps · 11 Mbps", p.get(1).text);
        assertEquals(HomeText.GamePill.Kind.STREAM, p.get(1).kind);
        assertEquals("Example-PC", p.get(2).text);
    }

    @Test
    public void gamesPillsLeaveOutWhatIsUnknown() {
        List<HomeText.GamePill> p = HomeText.gamesPills(false, " ", null);
        assertEquals(1, p.size());
        assertEquals("PC asleep", p.get(0).text);
    }

    @Test
    public void kickerNamesThisTvOrAnotherDevice() {
        assertEquals("LAST PLAYED TODAY · ON THIS TV", HomeText.kickerText(false, "today", "Sharp Go", "sharp go"));
        assertEquals("LAST PLAYED YESTERDAY · ON S24", HomeText.kickerText(false, "yesterday", "S24", "Sharp Go"));
        assertEquals("LAST PLAYED TODAY", HomeText.kickerText(false, "today", null, "Sharp Go"));
        assertEquals("INSTALLED", HomeText.kickerText(false, null, null, "x"));
        assertEquals("UPDATE AVAILABLE", HomeText.kickerText(true, "today", "x", "x"));
    }

    @Test
    public void gamesLegendIsMoveOkAndHoldOk() {
        String[][] e = KeyLegend.entries(KeyLegend.Mode.GAMES, PadHints.REMOTE);
        assertEquals(5, e.length);
        assertEquals("move", e[0][1]);
        assertEquals("OK", e[1][0]);
        assertEquals("play", e[1][1]);
        assertEquals("hold OK", e[2][0]);
        assertEquals("options", e[2][1]);
    }

    @Test
    public void gamesLegendKeepsControllerGlyphs() {
        String[][] ps = KeyLegend.entries(KeyLegend.Mode.GAMES, PadHints.PLAYSTATION);
        assertEquals("✕", ps[1][0]);
        assertEquals("hold ✕", ps[2][0]);
        String[][] xbox = KeyLegend.entries(KeyLegend.Mode.GAMES, "xbox");
        assertEquals("A", xbox[1][0]);
        for (String[] pair : xbox) assertFalse(pair[1].contains(String.valueOf((char) 0x2014)));
    }
}
