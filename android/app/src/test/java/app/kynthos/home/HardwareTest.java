package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/** The PC hardware answer: what Home shows, what it hides, and the pretend PC of debug builds. */
public class HardwareTest {
    private static final String DESKTOP_JSON = "{\"cpu\":{\"name\":\"R5\",\"celsius\":44.0,\"load_percent\":18},"
            + "\"gpu\":{\"name\":\"RX\",\"celsius\":51.0},"
            + "\"lights\":{\"available\":true,\"owner\":\"kynthos\",\"on\":true,\"color\":\"#7dd3fc\",\"effect\":\"still\","
            + "\"brightness\":70,\"match_game\":true,\"off_at_night\":true},"
            + "\"power\":{\"plan\":\"balanced\",\"plans\":[\"quiet\",\"balanced\",\"performance\"],\"stay_awake_streaming\":true},"
            + "\"is_laptop\":false}";

    private static final String LEGACY_DESKTOP_JSON = "{\"cpu\":{\"name\":\"R5\",\"celsius\":44.0,\"load_percent\":18},"
            + "\"gpu\":{\"name\":\"RX\",\"celsius\":51.0,\"fan_rpm\":1200},"
            + "\"fans\":{\"available\":true,\"controller\":\"gpu\",\"profile\":\"balanced\","
            + "\"profiles\":[\"quiet\",\"balanced\",\"cool\",\"default\"],\"cool_while_streaming\":true},"
            + "\"lights\":{\"available\":true,\"owner\":\"kynthos\",\"on\":true,\"color\":\"#7dd3fc\",\"effect\":\"still\","
            + "\"brightness\":70,\"match_game\":true,\"off_at_night\":true},"
            + "\"power\":{\"plan\":\"balanced\",\"plans\":[\"quiet\",\"balanced\",\"performance\"],\"stay_awake_streaming\":true},"
            + "\"is_laptop\":false}";

    private static KynthosHardware.Hardware desktop() {
        return new Gson().fromJson(DESKTOP_JSON, KynthosHardware.Hardware.class);
    }

    @Test
    public void theContractExampleReadsAndShowsTemperaturesAndLights() {
        KynthosHardware.Hardware h = desktop();
        assertEquals("CPU 44° · GPU 51°", KynthosHardware.tempsLine(h));
        assertEquals("CPU 44°, GPU 51°", KynthosHardware.tempsRowSmall(h));
        assertEquals("44°", KynthosHardware.cpuTempValue(h));
        assertEquals("Lights", KynthosHardware.lightsChip(h));
        assertEquals(KynthosHardware.BulbAction.TOGGLE, KynthosHardware.bulbAction(h));
    }

    @Test
    public void anOlderPcAnswerWithFansAndRpmStillParses() {
        KynthosHardware.Hardware h = new Gson().fromJson(LEGACY_DESKTOP_JSON, KynthosHardware.Hardware.class);
        assertEquals("R5", h.cpu.name);
        assertEquals(44.0, h.cpu.celsius, 0.001);
        assertEquals("RX", h.gpu.name);
        assertEquals(51.0, h.gpu.celsius, 0.001);
        assertTrue(h.lights.available);
        assertEquals("kynthos", h.lights.owner);
        assertEquals("balanced", h.power.plan);
        assertTrue(h.power.stay_awake_streaming);
        assertFalse(h.is_laptop);
        assertEquals("CPU 44° · GPU 51°", KynthosHardware.tempsLine(h));
        assertEquals("44°", KynthosHardware.cpuTempValue(h));
    }

    @Test
    public void aLaptopHidesLightsAndKeepsTemperatures() {
        KynthosHardware.Hardware h = HardwareStub.initial(true);
        assertEquals(KynthosHardware.BulbAction.HIDDEN, KynthosHardware.bulbAction(h));
        assertNull(KynthosHardware.lightsChip(h));
        assertTrue(KynthosHardware.hasTemps(h));
        assertEquals("61°", KynthosHardware.cpuTempValue(h));
    }

    @Test
    public void lightsOwnedByAnotherAppNeedTheOneTimeSetupFirst() {
        KynthosHardware.Hardware h = desktop();
        h.lights.owner = "vendor";
        assertEquals(KynthosHardware.BulbAction.SETUP, KynthosHardware.bulbAction(h));
        assertEquals("Lights: set up", KynthosHardware.lightsChip(h));
        assertEquals("one-time setup first", KynthosHardware.lightsRowSmall(h));
    }

    @Test
    public void offLightsAndMissingTemperaturesAreSaidPlainly() {
        KynthosHardware.Hardware h = desktop();
        h.lights.on = false;
        assertEquals("Lights off", KynthosHardware.lightsChip(h));
        h.cpu.celsius = null;
        assertEquals("GPU 51°", KynthosHardware.tempsLine(h));
        assertEquals("-", KynthosHardware.cpuTempValue(h));
        h.gpu.celsius = null;
        assertEquals("", KynthosHardware.tempsLine(h));
        assertEquals("needs the PC on", KynthosHardware.tempsRowSmall(h));
        assertFalse(KynthosHardware.hasTemps(h));
    }

    @Test
    public void aMissingAnswerHidesEverything() {
        assertEquals("", KynthosHardware.tempsLine(null));
        assertEquals("-", KynthosHardware.cpuTempValue(null));
        assertEquals(KynthosHardware.BulbAction.HIDDEN, KynthosHardware.bulbAction(null));
        assertTrue(KynthosHardware.planIds(null).isEmpty());
    }

    @Test
    public void colourParsingFallsBackToIce() {
        assertEquals(0xFFE0463C, KynthosHardware.colorOf("#e0463c"));
        assertEquals(0xFF7DD3FC, KynthosHardware.colorOf(null));
        assertEquals(0xFF7DD3FC, KynthosHardware.colorOf("red"));
    }

    @Test
    public void shutDownNeedsAHoldOfTwelveHundredMilliseconds() {
        assertFalse(KynthosHardware.holdDone(1000, 2199));
        assertTrue(KynthosHardware.holdDone(1000, 2200));
    }

    @Test
    public void brightnessStaysInTheSlidersRange() {
        assertEquals(10, KynthosHardware.clampBrightness(0));
        assertEquals(100, KynthosHardware.clampBrightness(250));
        assertEquals(70, KynthosHardware.clampBrightness(70));
    }

    @Test
    public void thePretendPcFollowsItsOwnPosts() {
        KynthosHardware.Hardware h = HardwareStub.initial(false);
        Map<String, Object> none = new HashMap<>();
        assertEquals("vendor", h.lights.owner);
        HardwareStub.answer(h, "POST", "/pc/lights/takeover", none);
        assertEquals("kynthos", h.lights.owner);
        Map<String, Object> plan = new HashMap<>();
        plan.put("plan", "quiet");
        HardwareStub.answer(h, "POST", "/pc/power/plan", plan);
        assertEquals("Quiet", KynthosHardware.planLabel(h.power.plan));
    }
}
