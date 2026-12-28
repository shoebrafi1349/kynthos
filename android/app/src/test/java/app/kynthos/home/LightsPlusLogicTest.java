package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unit tests for Lights phase 1 pure logic, DTO Gson parsing (new PC and older PC),
 * client error/unsupported parsing, and library merging of light fields.
 */
public class LightsPlusLogicTest {
    private static final String SAMPLE_STATE_JSON = "{"
            + "\"available\":true,"
            + "\"owner\":\"kynthos\","
            + "\"openrgb_installed\":true,"
            + "\"on\":true,"
            + "\"source\":\"schedule\","
            + "\"source_label\":\"Schedule: Evening\","
            + "\"unknown_future_field\":42,"
            + "\"now\":{\"effect\":\"gradient\",\"brightness\":75,\"speed\":50,\"wave_style\":null,"
            + "\"parts\":{\"abc:ARGB_V2_1\":{\"on\":true,\"colors\":[\"#FF6B35\",\"#F7C59F\"]}}},"
            + "\"effects\":["
            + "{\"id\":\"still\",\"name\":\"Still\",\"slots_min\":1,\"slots_max\":1,\"has_speed\":false,\"styles\":[]},"
            + "{\"id\":\"breathe\",\"name\":\"Breathe\",\"slots_min\":1,\"slots_max\":2,\"has_speed\":true,\"styles\":[]},"
            + "{\"id\":\"wave\",\"name\":\"Wave\",\"slots_min\":0,\"slots_max\":0,\"has_speed\":true,\"styles\":[\"1\",\"2\",\"3\",\"4\"]}"
            + "],"
            + "\"parts\":["
            + "{\"id\":\"abc:ARGB_V2_1\",\"name\":\"CPU cooler\",\"default_name\":\"ARGB_V2_1\",\"kind\":\"header\",\"hidden\":false},"
            + "{\"id\":\"def:all\",\"name\":\"Unused strip\",\"default_name\":\"RGB Strip\",\"kind\":\"device\",\"hidden\":true}"
            + "],"
            + "\"profiles\":["
            + "{\"id\":\"chill\",\"name\":\"Chill blue\",\"built_in\":true,"
            + "\"look\":{\"effect\":\"still\",\"brightness\":80,\"speed\":50,\"wave_style\":null,"
            + "\"parts\":{\"abc:ARGB_V2_1\":{\"on\":true,\"colors\":[\"#3B82F6\"]}}}},"
            + "{\"id\":\"off\",\"name\":\"Off\",\"built_in\":true,"
            + "\"look\":{\"effect\":\"still\",\"brightness\":0,\"speed\":0,\"wave_style\":null,"
            + "\"parts\":{\"abc:ARGB_V2_1\":{\"on\":false,\"colors\":[\"#000000\"]}}}}"
            + "],"
            + "\"default_profile_id\":\"chill\","
            + "\"manual\":null,"
            + "\"schedules\":["
            + "{\"id\":\"sch1\",\"name\":\"Evening\",\"days\":[0,1,2,3,4],\"start\":\"sunset\",\"end\":\"23:00\",\"profile_id\":\"chill\"},"
            + "{\"id\":\"sch2\",\"name\":\"Night\",\"days\":[0,1,2,3,4,5,6],\"start\":\"23:00\",\"end\":\"sunrise\",\"profile_id\":null}"
            + "],"
            + "\"schedules_paused\":false,"
            + "\"daylight\":{\"city_id\":\"mumbai\",\"city_name\":\"Mumbai\",\"sunrise\":\"06:45\",\"sunset\":\"18:15\"},"
            + "\"games_auto\":true,"
            + "\"signals\":["
            + "{\"id\":\"download_done\",\"name\":\"Download finished\",\"color\":\"#4CD6A0\",\"enabled\":true},"
            + "{\"id\":\"stream_joined\",\"name\":\"Someone joined your stream\",\"color\":\"#38BDF8\",\"enabled\":false}"
            + "],"
            + "\"screen_match\":false"
            + "}";

    @Test
    public void defaultEffectsHaveAllTenInContractOrder() {
        List<LightsModels.EffectInfo> fx = LightsPlusLogic.defaultEffects();
        assertEquals(10, fx.size());
        String[] ids = {"still", "breathe", "flash", "double_flash", "colour_cycle",
                "wave", "random", "gradient", "colour_shift", "dazzle"};
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], fx.get(i).id);
        }
        assertEquals(1, fx.get(0).slots_min);
        assertEquals(1, fx.get(0).slots_max);
        assertFalse(fx.get(0).has_speed);

        assertEquals(1, fx.get(1).slots_min);
        assertEquals(2, fx.get(1).slots_max);
        assertTrue(fx.get(1).has_speed);

        assertEquals(0, fx.get(5).slots_min);
        assertEquals(0, fx.get(5).slots_max);
        assertEquals(4, fx.get(5).styles.size());

        assertEquals(2, fx.get(7).slots_min);
        assertEquals(4, fx.get(7).slots_max);
        assertFalse(fx.get(7).has_speed);

        assertEquals(2, fx.get(8).slots_min);
        assertEquals(8, fx.get(8).slots_max);
        assertEquals(2, fx.get(9).slots_min);
        assertEquals(8, fx.get(9).slots_max);
    }

    @Test
    public void slotCountsAndLabels() {
        List<LightsModels.EffectInfo> fx = LightsPlusLogic.defaultEffects();
        LightsModels.EffectInfo still = LightsPlusLogic.findEffect(fx, "still");
        LightsModels.EffectInfo wave = LightsPlusLogic.findEffect(fx, "wave");
        LightsModels.EffectInfo gradient = LightsPlusLogic.findEffect(fx, "gradient");

        assertEquals(1, LightsPlusLogic.clampSlotCount(still, 5));
        assertEquals(2, LightsPlusLogic.clampSlotCount(gradient, 1));
        assertEquals(4, LightsPlusLogic.clampSlotCount(gradient, 8));
        assertEquals(0, LightsPlusLogic.clampSlotCount(wave, 3));

        assertEquals("1 colour", LightsPlusLogic.slotLabel(still));
        assertEquals("Its own colours", LightsPlusLogic.slotLabel(wave));
        assertEquals("2 to 4 colours", LightsPlusLogic.slotLabel(gradient));
        assertTrue(LightsPlusLogic.hasStyles(wave));
        assertFalse(LightsPlusLogic.hasStyles(still));
    }

    @Test
    public void normalizeLookAdjustsColorsAndWaveStyle() {
        List<LightsModels.EffectInfo> fx = LightsPlusLogic.defaultEffects();
        LightsModels.LightsPartInfo p1 = new LightsModels.LightsPartInfo();
        p1.id = "gpu:all";
        p1.kind = "gpu";
        List<LightsModels.LightsPartInfo> parts = Collections.singletonList(p1);

        LightsModels.Look start = LightsPlusLogic.defaultLook(parts);
        assertEquals("still", start.effect);
        assertEquals(1, start.parts.get("gpu:all").colors.size());

        LightsModels.Look grad = LightsPlusLogic.normalizeLookForEffect(
                start, LightsPlusLogic.findEffect(fx, "gradient"), parts);
        assertEquals("gradient", grad.effect);
        assertNull(grad.wave_style);
        assertEquals(2, grad.parts.get("gpu:all").colors.size());

        grad.parts.get("gpu:all").colors = Arrays.asList("#111111", "#222222", "#333333", "#444444");
        LightsModels.Look breathe = LightsPlusLogic.normalizeLookForEffect(
                grad, LightsPlusLogic.findEffect(fx, "breathe"), parts);
        assertEquals(2, breathe.parts.get("gpu:all").colors.size());
        assertEquals("#111111", breathe.parts.get("gpu:all").colors.get(0));

        LightsModels.Look wave = LightsPlusLogic.normalizeLookForEffect(
                breathe, LightsPlusLogic.findEffect(fx, "wave"), parts);
        assertEquals("1", wave.wave_style);
        assertTrue(wave.parts.get("gpu:all").colors.isEmpty());

        LightsModels.Look shift = LightsPlusLogic.normalizeLookForEffect(
                wave, LightsPlusLogic.findEffect(fx, "colour_shift"), parts);
        assertNull(shift.wave_style);
        assertEquals(2, shift.parts.get("gpu:all").colors.size());
    }

    @Test
    public void partLookFallbackAndSummaries() {
        LightsModels.Look look = new LightsModels.Look();
        look.effect = "still";
        look.brightness = 65;
        look.parts = new LinkedHashMap<>();
        LightsModels.PartLook pl = new LightsModels.PartLook();
        pl.on = true;
        pl.colors = Collections.singletonList("#3b82f6");
        look.parts.put("first", pl);

        assertEquals("#3B82F6", LightsPlusLogic.firstColorOf(look, "#FFFFFF"));
        assertEquals(pl, LightsPlusLogic.partLookFor(look, "missing_id"));
        assertEquals("Still · 65%", LightsPlusLogic.lookSummary(look, null));
        assertFalse(LightsPlusLogic.isAllPartsOff(look));

        pl.on = false;
        assertTrue(LightsPlusLogic.isAllPartsOff(look));
        assertEquals("All lights off", LightsPlusLogic.lookSummary(look, null));
        assertEquals("Off", LightsPlusLogic.lookSummary(null, null));

        LightsModels.Profile off = new LightsModels.Profile();
        off.id = "off";
        off.name = "Off";
        off.built_in = true;
        assertTrue(LightsPlusLogic.isBuiltInOff(off));

        LightsModels.Profile chill = new LightsModels.Profile();
        chill.id = "chill";
        chill.name = "Chill blue";
        chill.built_in = true;
        assertFalse(LightsPlusLogic.isBuiltInOff(chill));

        assertEquals("1234567890123456789012345678",
                LightsPlusLogic.truncateName("123456789012345678901234567890"));
    }

    @Test
    public void dayChipsAndScheduleSummaries() {
        assertEquals("No days", LightsPlusLogic.dayChipsText(Collections.<Integer>emptyList()));
        assertEquals("Every day", LightsPlusLogic.dayChipsText(Arrays.asList(6, 5, 4, 3, 2, 1, 0)));
        assertEquals("Weekdays", LightsPlusLogic.dayChipsText(Arrays.asList(0, 1, 2, 3, 4)));
        assertEquals("Weekends", LightsPlusLogic.dayChipsText(Arrays.asList(5, 6)));
        assertEquals("Mon, Wed, Fri", LightsPlusLogic.dayChipsText(Arrays.asList(4, 0, 2)));

        LightsModels.Daylight daylight = new LightsModels.Daylight();
        daylight.sunrise = "06:45";
        daylight.sunset = "18:15";
        assertEquals("At sunset (6:15 pm)", LightsPlusLogic.scheduleTimeEndpointText("sunset", daylight));
        assertEquals("At sunrise (6:45 am)", LightsPlusLogic.scheduleTimeEndpointText("sunrise", daylight));
        assertEquals("At sunset", LightsPlusLogic.scheduleTimeEndpointText("sunset", null));
        assertEquals("11:00 pm", LightsPlusLogic.scheduleTimeEndpointText("23:00", daylight));

        LightsModels.Schedule s = new LightsModels.Schedule();
        s.id = "s1";
        s.days = Arrays.asList(0, 1, 2, 3, 4);
        s.start = "sunset";
        s.end = "23:00";
        s.profile_id = null;
        assertEquals("Weekdays · At sunset (6:15 pm) to 11:00 pm · Lights off",
                LightsPlusLogic.scheduleSummaryText(s, null, daylight));
    }

    @Test
    public void timelineSegmentsHandleMidnightWrapAndOrdering() {
        LightsModels.Daylight daylight = new LightsModels.Daylight();
        daylight.sunrise = "06:00";
        daylight.sunset = "18:00";

        LightsModels.Schedule night = new LightsModels.Schedule();
        night.id = "n";
        night.days = Collections.singletonList(0); // Monday night
        night.start = "22:00";
        night.end = "sunrise";

        float[] single = LightsPlusLogic.scheduleSegments(night, daylight);
        assertEquals(4, single.length);
        assertEquals(22f / 24f, single[0], 0.001f);
        assertEquals(1f, single[1], 0.001f);
        assertEquals(0f, single[2], 0.001f);
        assertEquals(6f / 24f, single[3], 0.001f);

        // Monday sees 22:00..24:00; Tuesday sees 00:00..06:00 from Monday's schedule
        float[] mon = LightsPlusLogic.timelineSegmentsForDay(Collections.singletonList(night), 0, daylight);
        assertArrayEquals(new float[] {22f / 24f, 1f}, mon, 0.001f);

        float[] tue = LightsPlusLogic.timelineSegmentsForDay(Collections.singletonList(night), 1, daylight);
        assertArrayEquals(new float[] {0f, 6f / 24f}, tue, 0.001f);

        LightsModels.Schedule s1 = new LightsModels.Schedule();
        s1.id = "a";
        LightsModels.Schedule s2 = new LightsModels.Schedule();
        s2.id = "b";
        List<String> reordered = LightsPlusLogic.reorderScheduleIds(Arrays.asList(s1, s2), 0, 1);
        assertEquals(Arrays.asList("b", "a"), reordered);
        assertTrue(LightsPlusLogic.reorderScheduleIds(Arrays.asList(s1, s2), 0, 5).isEmpty());
    }

    @Test
    public void gameModesAndPartSignalLabels() {
        assertEquals("Graphics card", LightsPlusLogic.partKindLabel("gpu"));
        assertEquals("Motherboard header", LightsPlusLogic.partKindLabel("header"));
        assertEquals("Onboard lights", LightsPlusLogic.partKindLabel("onboard"));
        assertEquals("Light device", LightsPlusLogic.partKindLabel("device"));

        KynthosApi.LibraryEntry legacyOn = new KynthosApi.LibraryEntry();
        legacyOn.lights_enabled = true;
        assertEquals("auto", LightsPlusLogic.effectiveGameMode(legacyOn));
        assertEquals("From art", LightsPlusLogic.gameModeLabel("auto"));

        KynthosApi.LibraryEntry legacyOff = new KynthosApi.LibraryEntry();
        legacyOff.lights_enabled = false;
        assertEquals("off", LightsPlusLogic.effectiveGameMode(legacyOff));
        assertEquals("Lights stay off", LightsPlusLogic.gameModeSubtitle(legacyOff, null));

        KynthosApi.LibraryEntry custom = new KynthosApi.LibraryEntry();
        custom.light_mode = "custom";
        custom.light_color = "#ff6b35";
        assertEquals("custom", LightsPlusLogic.effectiveGameMode(custom));
        assertEquals("My colour · #FF6B35", LightsPlusLogic.gameModeSubtitle(custom, null));

        assertTrue(LightsPlusLogic.signalDescription("pc_hot").contains("hot"));
    }

    @Test
    public void requestBodiesAndClientErrorHelpers() {
        LightsModels.Schedule s = new LightsModels.Schedule();
        s.id = "should_omit";
        s.name = "Evening";
        s.days = Arrays.asList(0, 1);
        s.start = "sunset";
        s.end = "23:00";
        s.profile_id = "chill";
        Map<String, Object> body = LightsPlusLogic.scheduleBody(s);
        assertFalse(body.containsKey("id"));
        assertEquals("Evening", body.get("name"));
        assertEquals("sunset", body.get("start"));

        Map<String, Object> gameBody = LightsPlusLogic.gameLightsBody("profile", null, "party");
        assertEquals("profile", gameBody.get("mode"));
        assertEquals("party", gameBody.get("profile_id"));
        assertFalse(gameBody.containsKey("color"));

        assertEquals("/pc/lights/cities?q=New%20York", LightsPlusLogic.citySearchPath(" New York "));
        assertEquals("abc%3AZone%201", LightsPlusLogic.encodePathSegment("abc:Zone 1"));

        assertTrue(LightsClient.isUnsupported(404, ""));
        assertTrue(LightsClient.isUnsupported(501, ""));
        assertFalse(LightsClient.isUnsupported(404, "{\"error\":\"not_found\",\"message\":\"No such profile\"}"));
        assertEquals("No such profile",
                LightsClient.parseErrorMessage(404, "{\"error\":\"not_found\",\"message\":\"No such profile\"}", "fallback"));
        assertEquals("The lights program is not running on the PC yet.",
                LightsClient.parseErrorMessage(409, "{\"error\":\"no_openrgb\"}", "fallback"));
    }

    @Test
    public void mergedLibraryCopiesNewLightFields() {
        KynthosApi.LibraryEntry g = new KynthosApi.LibraryEntry();
        g.game_key = "elden";
        g.title = "Elden Ring";
        g.light_color = "#F2B84B";
        g.lights_enabled = true;
        g.light_mode = "profile";
        g.light_profile_id = "sunset";

        List<KynthosApi.LibraryEntry> merged = MergedLibrary.merge(
                Collections.singletonList(new MergedLibrary.PcGames("pc1", Collections.singletonList(g))));
        assertEquals(1, merged.size());
        assertEquals("profile", merged.get(0).light_mode);
        assertEquals("sunset", merged.get(0).light_profile_id);
        assertEquals("#F2B84B", merged.get(0).light_color);
        assertTrue(merged.get(0).lights_enabled);
    }

    @Test
    public void gsonParsesSampleLightsStateAndOlderPcResponse() {
        LightsModels.LightsState state = LightsModels.parseState(SAMPLE_STATE_JSON);
        assertNotNull(state);
        assertTrue(state.available);
        assertEquals("kynthos", state.owner);
        assertTrue(state.openrgb_installed);
        assertTrue(state.on);
        assertEquals("schedule", state.source);
        assertEquals("Schedule: Evening", state.source_label);
        assertNotNull(state.now);
        assertEquals("gradient", state.now.effect);
        assertEquals(75, state.now.brightness);
        assertEquals(3, state.effects.size());
        assertEquals(2, state.parts.size());
        assertEquals(1, LightsPlusLogic.visibleParts(state.parts).size());
        assertEquals(1, LightsPlusLogic.hiddenParts(state.parts).size());
        assertEquals(2, state.profiles.size());
        assertEquals("chill", state.default_profile_id);
        assertEquals(2, state.schedules.size());
        assertEquals("Mumbai", state.daylight.city_name);
        assertTrue(state.games_auto);
        assertEquals(2, state.signals.size());
        assertFalse(state.screen_match);

        assertNull(LightsModels.parseState("{}"));
        assertNull(LightsModels.parseState("{bad-json"));

        // Older PC hardware & library responses still parse cleanly with new fields null
        String olderHardwareJson = "{\"lights\":{\"available\":true,\"owner\":\"kynthos\",\"on\":true,"
                + "\"color\":\"#7dd3fc\",\"effect\":\"still\",\"brightness\":70,\"match_game\":true,\"off_at_night\":true}}";
        KynthosHardware.Hardware oldHw = new Gson().fromJson(olderHardwareJson, KynthosHardware.Hardware.class);
        assertNotNull(oldHw);
        assertTrue(oldHw.lights.available);
        assertEquals("#7dd3fc", oldHw.lights.color);

        String olderLibraryEntryJson = "{\"game_key\":\"hades\",\"title\":\"Hades\",\"exe_exists\":true,"
                + "\"light_color\":\"#e0463c\",\"lights_enabled\":true}";
        KynthosApi.LibraryEntry oldGame = new Gson().fromJson(olderLibraryEntryJson, KynthosApi.LibraryEntry.class);
        assertNotNull(oldGame);
        assertNull(oldGame.light_mode);
        assertNull(oldGame.light_profile_id);
        assertEquals("auto", LightsPlusLogic.effectiveGameMode(oldGame));
    }
}
