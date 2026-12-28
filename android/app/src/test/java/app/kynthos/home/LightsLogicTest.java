package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class LightsLogicTest {
    private static KynthosHardware.Part part(String id, String kind, boolean present) {
        KynthosHardware.Part p = new KynthosHardware.Part();
        p.id = id;
        p.kind = kind;
        p.name = id;
        p.present = present;
        p.enabled = true;
        return p;
    }

    private static KynthosHardware.Effect effect(String id, String name, boolean colour, String... parts) {
        KynthosHardware.Effect e = new KynthosHardware.Effect();
        e.id = id;
        e.name = name;
        e.uses_colour = colour;
        e.parts = Arrays.asList(parts);
        e.fallbacks = new HashMap<>();
        return e;
    }

    private static final List<KynthosHardware.Part> PARTS =
            Arrays.asList(part("gpu", "gpu", true), part("board", "board", true));

    @Test
    public void hexAndHsvRoundTrip() {
        assertEquals("#ff0000", LightsLogic.hsvToHex(0, 100, 100));
        assertEquals("#00ff00", LightsLogic.hsvToHex(120, 100, 100));
        assertEquals("#0000ff", LightsLogic.hsvToHex(240, 100, 100));
        assertEquals("#ffffff", LightsLogic.hsvToHex(300, 0, 100));
        assertEquals("#ff0000", LightsLogic.hsvToHex(360, 100, 100));
        assertArrayEquals(new int[] {0, 100, 100}, LightsLogic.hexToHsv("#ff0000"));
        assertArrayEquals(new int[] {240, 100, 100}, LightsLogic.hexToHsv("0000FF"));
        int[] ice = LightsLogic.hexToHsv("#7dd3fc");
        assertEquals(199, ice[0]);
        assertEquals(50, ice[1]);
        assertEquals(99, ice[2]);
    }

    @Test
    public void badHexIsNull() {
        assertNull(LightsLogic.hexToHsv("#12345"));
        assertNull(LightsLogic.hexToHsv("zzzzzz"));
        assertNull(LightsLogic.hexToHsv(null));
    }

    @Test
    public void colourNames() {
        assertEquals("white", LightsLogic.colourName(200, 5));
        assertEquals("light blue", LightsLogic.colourName(199, 60));
        assertEquals("soft pink", LightsLogic.colourName(300, 30));
        assertEquals("red", LightsLogic.colourName(355, 90));
    }

    @Test
    public void hsvComesFromNumbersThenHexThenDefault() {
        KynthosHardware.Lights l = new KynthosHardware.Lights();
        assertArrayEquals(new int[] {199, 50, 100}, LightsLogic.hsvOf(l));
        l.color = "#00ff00";
        assertArrayEquals(new int[] {120, 100, 100}, LightsLogic.hsvOf(l));
        l.hue = 10;
        l.saturation = 20;
        l.value = 30;
        assertArrayEquals(new int[] {10, 20, 30}, LightsLogic.hsvOf(l));
    }

    @Test
    public void olderPcGetsTheThreeLegacyEffects() {
        KynthosHardware.Lights l = new KynthosHardware.Lights();
        l.effect = "rainbow";
        assertEquals(3, LightsLogic.effectsOf(l).size());
        assertEquals("rainbow", LightsLogic.currentEffect(l).id);
        assertFalse(LightsLogic.currentEffect(l).uses_colour);
        l.effect = null;
        assertEquals("still", LightsLogic.currentEffect(l).id);
    }

    @Test
    public void currentEffectPrefersEffectId() {
        KynthosHardware.Lights l = new KynthosHardware.Lights();
        l.effects = Arrays.asList(effect("still", "Still", true, "gpu", "board"), effect("wave", "Wave", false, "gpu", "board"));
        l.effect = "still";
        l.effect_id = "wave";
        assertEquals("wave", LightsLogic.currentEffect(l).id);
    }

    @Test
    public void partsLabelSaysWhoRunsIt() {
        assertEquals("every part", LightsLogic.partsLabel(effect("a", "A", true, "gpu", "board"), PARTS));
        assertEquals("graphics card only", LightsLogic.partsLabel(effect("a", "A", true, "gpu"), PARTS));
        assertEquals("board and fans only", LightsLogic.partsLabel(effect("a", "A", true, "board"), PARTS));
        assertEquals("every part", LightsLogic.partsLabel(effect("a", "A", true, "gpu"),
                Arrays.asList(part("gpu", "gpu", true), part("board", "board", false))));
    }

    @Test
    public void fallbackNoteNamesTheStandIn() {
        KynthosHardware.Effect random = effect("random", "Random", false, "board");
        random.fallbacks.put("gpu", "dazzle");
        List<KynthosHardware.Effect> all = Arrays.asList(random, effect("dazzle", "Dazzle", false, "gpu"));
        List<String> notes = LightsLogic.fallbackNotes(random, all, PARTS);
        assertEquals(1, notes.size());
        assertEquals("The graphics card has no Random, so it uses Dazzle, the closest it has. "
                + "The board, fans and cooler run Random.", notes.get(0));
        assertTrue(LightsLogic.fallbackNotes(all.get(1), all, PARTS).isEmpty());
    }

    @Test
    public void speedAndWaveStyles() {
        KynthosHardware.Effect e = effect("wave", "Wave", false, "gpu");
        assertFalse(LightsLogic.hasSpeed(e));
        assertFalse(LightsLogic.hasWaveStyles(e));
        e.has_speed = true;
        e.styles = 4;
        assertTrue(LightsLogic.hasSpeed(e));
        assertTrue(LightsLogic.hasWaveStyles(e));
        assertFalse(LightsLogic.hasSpeed(null));
    }

    @Test
    public void timesAreReadAndShown() {
        assertEquals(1380, LightsLogic.minutes("23:00"));
        assertEquals(-1, LightsLogic.minutes("24:00"));
        assertEquals(-1, LightsLogic.minutes(null));
        assertEquals("07:05", LightsLogic.toHhmm(425));
        assertEquals("00:00", LightsLogic.toHhmm(1440));
        assertEquals("23:45", LightsLogic.toHhmm(-15));
        assertEquals("11:00 pm", LightsLogic.formatTime("23:00"));
        assertEquals("midnight", LightsLogic.formatTime("00:00"));
        assertEquals("12:00 pm", LightsLogic.formatTime("12:00"));
        assertEquals("12:30 am", LightsLogic.formatTime("00:30"));
        assertEquals("7:05 am", LightsLogic.formatTime("07:05"));
        assertEquals("", LightsLogic.formatTime("nope"));
        assertEquals(0, LightsLogic.stepMinutes(1425, 15));
        assertEquals(1425, LightsLogic.stepMinutes(0, -15));
    }

    @Test
    public void nightWindowRunsPastMidnight() {
        assertTrue(LightsLogic.isNightNow("22:00", "07:00", 23 * 60));
        assertTrue(LightsLogic.isNightNow("22:00", "07:00", 3 * 60));
        assertFalse(LightsLogic.isNightNow("22:00", "07:00", 7 * 60));
        assertTrue(LightsLogic.isNightNow("22:00", "07:00", 22 * 60));
        assertFalse(LightsLogic.isNightNow("22:00", "07:00", 12 * 60));
        assertTrue(LightsLogic.isNightNow("08:00", "17:00", 9 * 60));
        assertFalse(LightsLogic.isNightNow("08:00", "08:00", 8 * 60));
        assertFalse(LightsLogic.isNightNow("x", "08:00", 8 * 60));
    }

    @Test
    public void nightBarSegments() {
        assertEquals(4, LightsLogic.nightSegments("22:00", "07:00").length);
        assertEquals(2, LightsLogic.nightSegments("08:00", "17:00").length);
        assertEquals(0, LightsLogic.nightSegments("08:00", "08:00").length);
        assertEquals(0, LightsLogic.nightSegments(null, "08:00").length);
        assertEquals(22f / 24f, LightsLogic.nightSegments("22:00", "07:00")[0], 0.001f);
    }

    @Test
    public void nightSummaryWording() {
        assertEquals("Off from 11:00 pm, back at 7:00 am", LightsLogic.nightSummary(true, "23:00", "07:00"));
        assertEquals("Lights stay on all night", LightsLogic.nightSummary(false, "23:00", "07:00"));
        assertEquals("Lights go off at night", LightsLogic.nightSummary(true, null, null));
    }

    @Test
    public void heroLine() {
        KynthosHardware.Lights l = new KynthosHardware.Lights();
        l.on = true;
        l.brightness = 80;
        l.effects = Arrays.asList(effect("breathe", "Breathe", true, "gpu", "board"), effect("wave", "Wave", false, "gpu"));
        l.effect_id = "breathe";
        l.hue = 199;
        l.saturation = 60;
        l.value = 100;
        l.off_at_night = true;
        l.night_from = "23:00";
        assertEquals("Breathe · light blue · 80% · off at 11:00 pm", LightsLogic.heroLine(l));
        l.match_game = true;
        assertEquals("Breathe · game colour · 80% · off at 11:00 pm", LightsLogic.heroLine(l));
        l.effect_id = "wave";
        assertEquals("Wave · its own colours · 80% · off at 11:00 pm", LightsLogic.heroLine(l));
        l.on = false;
        assertEquals("Off · switched off", LightsLogic.heroLine(l));
    }

    @Test
    public void requestBodies() {
        assertEquals(Collections.singletonMap("on", true), LightsLogic.change("on", true));
        Map<String, Object> c = LightsLogic.colourChange(400, 120, -5);
        assertEquals(40, c.get("hue"));
        assertEquals(100, c.get("saturation"));
        assertEquals(0, c.get("value"));
        assertEquals(Collections.singletonMap("gpu_enabled", false), LightsLogic.partChange("gpu", false));
        assertEquals(Collections.singletonMap("night_from", "23:15"), LightsLogic.nightTimeChange(true, 23 * 60 + 15));
        assertEquals(Collections.singletonMap("night_to", "07:00"), LightsLogic.nightTimeChange(false, 420));
        assertEquals(100, LightsLogic.clampSpeed(150));
        assertEquals(0, LightsLogic.clampBrightness(-1));
        assertEquals(4, LightsLogic.clampWaveStyle(9, 4));
        assertEquals(1, LightsLogic.clampWaveStyle(0, 4));
    }
}
