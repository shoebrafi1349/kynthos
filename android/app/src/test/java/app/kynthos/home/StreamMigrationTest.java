package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Preset;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public class StreamMigrationTest {
    @Test
    public void theOldTvPinsMapToTheNearestTvPreset() {
        assertEquals(Preset.POOR, StreamMigration.presetForOldPin(10_000));
        assertEquals(Preset.OK, StreamMigration.presetForOldPin(24_000));
        assertEquals(Preset.GOOD, StreamMigration.presetForOldPin(55_000));
    }

    @Test
    public void aPinBetweenTwoPresetsGoesToTheNearerOne() {
        assertEquals(Preset.POOR, StreamMigration.presetForOldPin(12_000));
        assertEquals(Preset.OK, StreamMigration.presetForOldPin(20_000));
        assertEquals(Preset.OK, StreamMigration.presetForOldPin(35_000));
        assertEquals(Preset.GOOD, StreamMigration.presetForOldPin(45_000));
    }

    @Test
    public void aPinExactlyHalfwayGoesToTheLeanerPreset() {
        assertEquals(Preset.POOR, StreamMigration.presetForOldPin(17_000));
        assertEquals(Preset.OK, StreamMigration.presetForOldPin(39_500));
    }

    @Test
    public void pinsOutsideTheRangeGoToTheEnds() {
        assertEquals(Preset.POOR, StreamMigration.presetForOldPin(2_500));
        assertEquals(Preset.GOOD, StreamMigration.presetForOldPin(80_000));
    }

    @Test
    public void legacyPresetsMigrateToGoodOkPoor() {
        assertEquals(Preset.GOOD, StreamMigration.migratePreset("SHARP", true));
        assertEquals(Preset.GOOD, StreamMigration.migratePreset("SHARP", false));
        assertEquals(Preset.GOOD, StreamMigration.migratePreset("AUTO", true));
        assertEquals(Preset.OK, StreamMigration.migratePreset("AUTO", false));
        assertEquals(Preset.OK, StreamMigration.migratePreset("BALANCED", true));
        assertEquals(Preset.POOR, StreamMigration.migratePreset("SMOOTH", true));
        assertEquals(Preset.GOOD, StreamMigration.migratePreset("CUSTOM", true));
        assertEquals(Preset.GOOD, StreamMigration.migratePreset("GOOD", false));
        assertEquals(Preset.OK, StreamMigration.migratePreset("ok", false));
        assertEquals(Preset.POOR, StreamMigration.migratePreset("poor", false));
        assertEquals(Preset.VERY_POOR, StreamMigration.migratePreset("very_poor", false));
        assertEquals(Preset.VERY_POOR, StreamMigration.migratePreset("VERY_POOR", true));
        assertNull(StreamMigration.migratePreset("unknown", true));
    }

    @Test
    public void legacyQualityValuesPreservePerGameNetChoiceAndVeryPoor() {
        assertEquals("net", StreamMigration.migrateQualityValue("net", true, true));
        assertNull(StreamMigration.migrateQualityValue("net", true, false));
        assertEquals("good", StreamMigration.migrateQualityValue("sharp", true, true));
        assertEquals("ok", StreamMigration.migrateQualityValue("balanced", false, true));
        assertEquals("poor", StreamMigration.migrateQualityValue("smooth", true, true));
        assertEquals("good", StreamMigration.migrateQualityValue("custom", true, false));
        assertEquals("very_poor", StreamMigration.migrateQualityValue("VERY_POOR", true, false));
        assertEquals("very_poor", StreamMigration.migrateQualityValue("very_poor", false, true));
    }

    @Test
    public void haloMigrationMovesChoiceToHomeOnlyWhenHomeMissingAndIsIdempotent() {
        assertEquals("quality_net_home", StreamMigration.haloTargetKey("quality_net_halo"));
        assertEquals("preset_home", StreamMigration.haloTargetKey("preset_halo"));
        assertEquals("quality_net_home_phone", StreamMigration.haloTargetKey("quality_net_halo_phone"));
        assertEquals("preset_home_tablet", StreamMigration.haloTargetKey("preset_halo_tablet"));
        assertNull(StreamMigration.haloTargetKey("quality_net_away"));

        Map<String, Object> noHome = new LinkedHashMap<>();
        noHome.put("quality_net_halo", "very_poor");
        noHome.put("preset_halo", "VERY_POOR");
        noHome.put("quality_net_halo_phone", "poor");
        noHome.put("quality_net_away", "ok");

        Map<String, Object> first = StreamMigration.migrateHaloMap(noHome);
        assertEquals("very_poor", first.get("quality_net_home"));
        assertEquals("VERY_POOR", first.get("preset_home"));
        assertEquals("poor", first.get("quality_net_home_phone"));
        assertEquals("ok", first.get("quality_net_away"));
        assertFalse(first.containsKey("quality_net_halo"));
        assertFalse(first.containsKey("preset_halo"));
        assertFalse(first.containsKey("quality_net_halo_phone"));
        assertTrue(Boolean.TRUE.equals(first.get(StreamMigration.KEY_HALO_MIGRATED)));

        // Idempotent when called again.
        assertEquals(first, StreamMigration.migrateHaloMap(first));

        // Never overwrites existing home choice, still deletes halo keys.
        Map<String, Object> withHome = new LinkedHashMap<>();
        withHome.put("quality_net_home", "good");
        withHome.put("quality_net_halo", "poor");
        withHome.put("preset_home_phone", "GOOD");
        withHome.put("preset_halo_phone", "OK");
        Map<String, Object> kept = StreamMigration.migrateHaloMap(withHome);
        assertEquals("good", kept.get("quality_net_home"));
        assertEquals("GOOD", kept.get("preset_home_phone"));
        assertFalse(kept.containsKey("quality_net_halo"));
        assertFalse(kept.containsKey("preset_halo_phone"));
    }
}
