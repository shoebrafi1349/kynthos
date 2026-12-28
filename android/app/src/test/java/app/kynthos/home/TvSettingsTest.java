package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class TvSettingsTest {
    @Test
    public void everyColourPairAndIconDesignCanBeChosen() {
        assertEquals(KynthosPalettes.PALETTES.length, TvSettings.THEME_KEYS.length);
        for (KynthosPalettes.Palette p : KynthosPalettes.PALETTES) assertEquals(p.key, TvSettings.clean("iconColour", p.key));
        for (String d : new String[]{"pad", "blocks", "valley", "world"}) assertEquals(d, TvSettings.clean("icon", d));
        assertEquals("follow", TvSettings.clean("iconColour", "follow"));
        assertNull(TvSettings.clean("icon", "eye"));
    }

    @Test
    public void theMountainIsAWallpaperOfItsOwn() {
        assertEquals("mountain", TvSettings.clean("wp", "mountain"));
        WallpaperStore.Choice c = new WallpaperStore.Choice("mountain", "hour", 0.45f, 0.3f);
        assertTrue(c.isMountain());
        assertFalse(c.isHourLamp() || c.isPhoto() || c.isGameArt() || c.isRandomWash() || c.isFixedWash());
    }

    @Test
    public void theLampTakesItsColoursFromThePair() {
        KynthosPalettes.Palette p = KynthosPalettes.find("ice");
        assertEquals(p.day[2], HourLook.at(20).lamp(p)[0]);
        assertEquals(p.night[2], HourLook.at(1).lamp(p)[0]);
        for (int h = 0; h < 24; h++) assertEquals(3, HourLook.at(h).lamp(p).length);
    }

    @Test
    public void thereAreEightSectionsAndEveryKeyIsUnique() {
        assertEquals(8, TvSettings.SECTIONS.size());
        Set<String> keys = new HashSet<>();
        for (TvSettings.Section s : TvSettings.SECTIONS) {
            assertFalse(s.rows.isEmpty());
            for (TvSettings.Row r : s.rows) assertTrue(r.key, keys.add(r.key));
        }
    }

    @Test
    public void theSchemaHasEveryPrototypeRowExceptRestart() {
        String[] expected = {"on", "layout", "tpl", "after", "dim", "night", "off", "music", "theme", "icon", "iconColour", "pair", "clockSize",
                "corners", "ring", "homeKind", "h24", "wp", "wpDim", "wpBlur", "hints", "protect", "motion", "margins",
                "sounds", "rows", "hidden", "backup", "restore", "quality", "autoq", "stats", "warn", "pergame", "guard",
                "sleep", "adb", "android", "update", "paired", "support", "about"};
        for (String k : expected) assertNotNull(k, TvSettings.row(k));
    }

    @Test
    public void oneTwentyFourHourSwitchAndOneWallpaperRow() {
        int h24 = 0, wallpaper = 0, margins = 0, protect = 0;
        for (TvSettings.Section s : TvSettings.SECTIONS) {
            for (TvSettings.Row r : s.rows) {
                if (r.key.equals("h24")) h24++;
                if (r.key.equals("wp")) wallpaper++;
                if (r.key.equals("margins")) margins++;
                if (r.key.equals("protect")) protect++;
            }
        }
        assertEquals(1, h24);
        assertEquals(1, wallpaper);
        assertEquals(1, margins);
        assertEquals(1, protect);
    }

    @Test
    public void cleanAcceptsOnlyWhatTheRowOffers() {
        assertEquals("true", TvSettings.clean("h24", "true"));
        assertNull(TvSettings.clean("h24", "yes"));
        assertEquals("20", TvSettings.clean("after", "20"));
        assertNull(TvSettings.clean("after", "7"));
        assertEquals("add", TvSettings.clean("music", "add"));
        assertNull(TvSettings.clean("music", "loud"));
        assertEquals("E3", TvSettings.clean("theme", "E3"));
        assertNull(TvSettings.clean("theme", "E9"));
        assertEquals("hand", TvSettings.clean("pair", "hand"));
        assertNull(TvSettings.clean("pair", "gothic"));
        assertNull(TvSettings.clean("nothing", "1"));
        assertNull(TvSettings.clean("on", null));
    }

    @Test
    public void rangesAreClampedAndRoundedToTheirStep() {
        assertEquals("80", TvSettings.clean("dim", "500"));
        assertEquals("0", TvSettings.clean("dim", "-4"));
        assertEquals("30", TvSettings.clean("dim", "33"));
        assertEquals("100", TvSettings.clean("wpBlur", "100.4"));
        assertNull(TvSettings.clean("dim", "lots"));
    }

    @Test
    public void fontElementKeysTakeAFamilyOrThePair() {
        assertEquals("Outfit", TvSettings.clean("fo_clock", "Outfit"));
        assertEquals("pair", TvSettings.clean("fo_body", "pair"));
        assertNull(TvSettings.clean("fo_body", "Zapfino"));
        assertNull(TvSettings.clean("fo_wheel", "Outfit"));
    }

    @Test
    public void theHdmiNameIsCleanedAndAnEmptyOneResetsIt() {
        assertEquals("Console", TvSettings.clean("hdmi1Name", "  Console  "));
        assertEquals("", TvSettings.clean("hdmi1Name", "   "));
        assertNull(TvSettings.clean("hdmi1Name", null));
    }

    @Test
    public void jsonValuesReadBackAsText() {
        assertEquals("true", TvSettings.text(JsonParser.parseString("true")));
        assertEquals("10", TvSettings.text(JsonParser.parseString("10.0")));
        assertEquals("1.3", TvSettings.text(JsonParser.parseString("1.3")));
        assertEquals("x", TvSettings.text(JsonParser.parseString("\"x\"")));
        assertNull(TvSettings.text(JsonParser.parseString("[1]")));
    }

    @Test
    public void choicesAndRangesStepWithLeftAndRight() {
        TvSettings.Row after = TvSettings.row("after");
        assertEquals("20", TvSettings.step(after, "10", 1));
        assertEquals("5", TvSettings.step(after, "10", -1));
        assertEquals("5", TvSettings.step(after, "5", -1));
        assertEquals("30", TvSettings.step(after, "30", 1));
        TvSettings.Row dim = TvSettings.row("dim");
        assertEquals("40", TvSettings.step(dim, "30", 1));
        assertEquals("80", TvSettings.step(dim, "80", 1));
        assertEquals("E2", TvSettings.step(TvSettings.row("theme"), "E1", 1));
        assertEquals("E8", TvSettings.step(TvSettings.row("theme"), "E1", -1));
        assertEquals("editorial", TvSettings.step(TvSettings.row("pair"), "kynthos", 1));
    }

    @Test
    public void searchFindsByLabelSubTextOrSection() {
        assertEquals(1, TvSettings.search("24-hour").size());
        assertTrue(TvSettings.search("wallpaper").size() >= 3);
        assertTrue(TvSettings.search("streaming").size() >= 5);
        assertEquals(0, TvSettings.search("zzzz").size());
        int all = 0;
        for (TvSettings.Section s : TvSettings.SECTIONS) all += s.rows.size();
        assertEquals(all, TvSettings.search("").size());
    }

    @Test
    public void numericChoicesTravelAsNumbers() {
        assertTrue(TvSettings.json(TvSettings.row("after"), "10").getAsJsonPrimitive().isNumber());
        assertTrue(TvSettings.json(TvSettings.row("night"), "true").getAsJsonPrimitive().isBoolean());
        assertTrue(TvSettings.json(TvSettings.row("music"), "add").getAsJsonPrimitive().isString());
        assertEquals("1.3", TvSettings.json(TvSettings.row("clockSize"), "1.3").getAsString());
    }

    @Test
    public void aBoxTakesEveryArrowAndBackKey() {
        assertEquals(TvSettingsScreen.BoxKey.BACK, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_BACK));
        assertEquals(TvSettingsScreen.BoxKey.LEFT, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_DPAD_LEFT));
        assertEquals(TvSettingsScreen.BoxKey.RIGHT, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_DPAD_RIGHT));
        assertEquals(TvSettingsScreen.BoxKey.OK, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER));
        assertEquals(TvSettingsScreen.BoxKey.EAT, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_DPAD_UP));
        assertEquals(TvSettingsScreen.BoxKey.EAT, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_DPAD_DOWN));
        assertEquals(TvSettingsScreen.BoxKey.PASS, TvSettingsScreen.boxKey(android.view.KeyEvent.KEYCODE_VOLUME_UP));
    }

    @Test
    public void confirmFocusOnlyMovesBetweenItsTwoButtons() {
        assertEquals(0, TvSettingsScreen.confirmFocusAfter(1, -1));
        assertEquals(0, TvSettingsScreen.confirmFocusAfter(0, -1));
        assertEquals(1, TvSettingsScreen.confirmFocusAfter(0, 1));
        assertEquals(1, TvSettingsScreen.confirmFocusAfter(1, 1));
        assertEquals(0, TvSettingsScreen.confirmFocusAfter(0, 0));
    }

    @Test
    public void aPhoneWithoutThePairKeyFallsBackToTheKynthosPair() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        m.put("fo_clock", "pair");
        TvSettingsState st = new TvSettingsState(m, KynthosWall.empty(), true);
        assertEquals("kynthos", st.fonts().pair);
        assertEquals("Bai Jamjuree", st.fonts().family("clock"));
    }

    @Test
    public void theClockTrackingMatchesThePrototype() {
        assertEquals(-0.02f, LayoutPainter.CLOCK_TRACKING, 0f);
    }

    @Test
    public void theTvTabReadsWirelessDebuggingFromTheTvsState() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        assertNull(TvTab.adbFromTv(new TvSettingsState(m, KynthosWall.empty(), true)));
        m.put("adb", "true");
        assertEquals(Boolean.TRUE, TvTab.adbFromTv(new TvSettingsState(m, KynthosWall.empty(), true)));
        m.put("adb", "false");
        assertEquals(Boolean.FALSE, TvTab.adbFromTv(new TvSettingsState(m, KynthosWall.empty(), true)));
        assertNull(TvTab.adbFromTv(TvSettingsState.unknown()));
    }

    @Test
    public void streamQualityIncludesVeryPoorInOrder() {
        TvSettings.Row q = TvSettings.row("quality");
        assertNotNull(q);
        assertEquals(4, q.opts.length);
        assertEquals("VERY_POOR", q.opts[0][0]);
        assertEquals("Very poor", q.opts[0][1]);
        assertEquals("POOR", q.opts[1][0]);
        assertEquals("OK", q.opts[2][0]);
        assertEquals("GOOD", q.opts[3][0]);
        assertEquals("VERY_POOR", TvSettings.clean("quality", "VERY_POOR"));
        assertEquals("VERY_POOR", TvSettings.step(q, "POOR", -1));
        assertEquals("POOR", TvSettings.step(q, "VERY_POOR", 1));
    }
}
