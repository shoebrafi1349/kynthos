package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import app.kynthos.home.StreamPlan.Preset;

import org.junit.Test;

/** Tests per-game stream_profile override in StreamResolver and StreamPicker preselection. */
public class StreamResolverOverrideTest {
    @Test
    public void serverStreamProfileOverridesPhoneGameNetworkGlobalAndDefaults() {
        assertEquals(Preset.POOR, StreamResolver.resolvePreset("poor", true, "good", true, "good", "good", "home"));
        assertEquals(Preset.OK, StreamResolver.resolvePreset("ok", true, "good", true, "good", "good", "home"));
        assertEquals(Preset.GOOD, StreamResolver.resolvePreset("good", true, "poor", true, "poor", "poor", "mobile"));
        assertEquals(Preset.OK, StreamResolver.resolvePreset(" OK ", true, "poor", true, "poor", "poor", "mobile"));
    }

    @Test
    public void absentOrUnknownServerProfileFallsBackToPhoneHierarchy() {
        assertEquals(Preset.GOOD, StreamResolver.resolvePreset(null, true, "good", true, "poor", "poor", "mobile"));
        assertEquals(Preset.OK, StreamResolver.resolvePreset("", false, "good", true, "ok", "poor", "mobile"));
        assertEquals(Preset.GOOD, StreamResolver.resolvePreset("phone", false, null, false, null, null, "home"));
        assertEquals(Preset.POOR, StreamResolver.resolvePreset("unknown", false, null, false, null, null, "mobile"));
    }

    @Test
    public void pickerPreselectsServerProfileOverProbeSuggestion() {
        NetProbe.Result goodProbe = new NetProbe.Result(Preset.GOOD, 4, 0, 0, true);
        assertEquals(Preset.POOR, StreamPicker.initialPreset("poor", goodProbe));
        assertEquals(Preset.OK, StreamPicker.initialPreset("ok", goodProbe));
        assertEquals(Preset.GOOD, StreamPicker.initialPreset(null, goodProbe));
        assertEquals(Preset.OK, StreamPicker.initialPreset(null, null));
    }
}
