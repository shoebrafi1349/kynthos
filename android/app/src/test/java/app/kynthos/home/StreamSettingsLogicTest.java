package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import org.junit.Test;

public class StreamSettingsLogicTest {
    @Test
    public void noteNamesTheChoice() {
        assertEquals("Poor is used from the next start.", StreamSettingsLogic.pendingNote(Preset.POOR));
        assertEquals("Very poor is used from the next start.", StreamSettingsLogic.pendingNote(Preset.VERY_POOR));
    }

    @Test
    public void noteShowsOnlyWhenTheChoiceDiffersAndLaterWasNotPressed() {
        assertFalse(StreamSettingsLogic.pendingShown(Preset.OK, Preset.OK, false));
        assertTrue(StreamSettingsLogic.pendingShown(Preset.OK, Preset.GOOD, false));
        assertFalse(StreamSettingsLogic.pendingShown(Preset.OK, Preset.GOOD, true));
        assertFalse(StreamSettingsLogic.pendingShown(null, Preset.GOOD, false));
    }

    @Test
    public void valuesLineShowsEachProfilesRealSteps() {
        assertEquals("1080p · 60 · 30 Mb/s",
                StreamSettingsLogic.valuesLine(Preset.GOOD, new Step(1080, 60, 30000)));
        assertEquals("900p · 60 · 12 Mb/s",
                StreamSettingsLogic.valuesLine(Preset.OK, new Step(900, 60, 12000)));
        assertEquals("360p · 30 · 0.8 Mb/s",
                StreamSettingsLogic.valuesLine(Preset.VERY_POOR, StreamPlan.defaultStep(ScreenType.Type.PHONE, Preset.VERY_POOR)));
    }

    @Test
    public void leaveMessageNamesTheGame() {
        assertEquals("Settings open outside the stream, so the stream ends. Elden Ring keeps running on the PC "
                + "and Resume brings you back.", StreamSettingsLogic.leaveMessage("Elden Ring"));
    }

    @Test
    public void controlOrderRunsFromVeryGoodToVeryPoor() {
        assertEquals("Very good", StreamSettingsLogic.label(Preset.VERY_GOOD));
        assertEquals(0, StreamSettingsLogic.indexOf(Preset.VERY_GOOD));
        assertEquals(1, StreamSettingsLogic.indexOf(null));
        assertEquals(Preset.GOOD, StreamSettingsLogic.orderFor(ScreenType.Type.TV)[0]);
        assertEquals(Preset.VERY_GOOD, StreamSettingsLogic.orderFor(ScreenType.Type.PHONE)[0]);
        assertEquals("Good", StreamSettingsLogic.label(Preset.GOOD));
        assertEquals("Very poor", StreamSettingsLogic.label(Preset.VERY_POOR));
        assertEquals(1, StreamSettingsLogic.indexOf(Preset.GOOD));
        assertEquals(2, StreamSettingsLogic.indexOf(Preset.OK));
        assertEquals(3, StreamSettingsLogic.indexOf(Preset.POOR));
        assertEquals(4, StreamSettingsLogic.indexOf(Preset.VERY_POOR));
    }
}
