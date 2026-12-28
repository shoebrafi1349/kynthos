package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

public class PcsLogicTest {
    private static final Gson GSON = new Gson();

    @Test
    public void playChipIsHiddenForZeroOrOnePcAndShownForTwoOrMore() {
        assertFalse(PcsLogic.shouldShowPlayChip(-1));
        assertFalse(PcsLogic.shouldShowPlayChip(0));
        assertFalse(PcsLogic.shouldShowPlayChip(1));
        assertTrue(PcsLogic.shouldShowPlayChip(2));
        assertTrue(PcsLogic.shouldShowPlayChip(5));
    }

    @Test
    public void pcsSummaryFormatsCountsPlainly() {
        assertEquals("none", PcsLogic.pcsSummary(0));
        assertEquals("1 PC", PcsLogic.pcsSummary(1));
        assertEquals("2 PCs", PcsLogic.pcsSummary(2));
        assertEquals("4 PCs", PcsLogic.pcsSummary(4));
    }

    @Test
    public void stateWordsMapPlayStatesCleanly() {
        assertEquals("Ready", PcsLogic.stateWord(LaptopStatus.State.READY));
        assertEquals("Ready", PcsLogic.stateWord(LaptopStatus.State.PLAYING_HERE));
        assertEquals("Ready", PcsLogic.stateWord(LaptopStatus.State.ON_TV));
        assertEquals("Asleep", PcsLogic.stateWord(LaptopStatus.State.ASLEEP));
        assertEquals("Waking", PcsLogic.stateWord(LaptopStatus.State.WAKING));
        assertEquals("Host stuck", PcsLogic.stateWord(LaptopStatus.State.HOST_STUCK));
        assertEquals("In use", PcsLogic.stateWord(LaptopStatus.State.OTHER_DEVICE));
        assertEquals("Can't reach", PcsLogic.stateWord(LaptopStatus.State.OFF));
        assertEquals("", PcsLogic.stateWord(null));
    }

    @Test
    public void probeStateWordAndToneCoverAllOutcomes() {
        assertEquals("Ready", PcsLogic.probeStateWord(true, true, false));
        assertEquals(LaptopStatus.Tone.OK, PcsLogic.probeTone(true, true, false));

        assertEquals("Host stuck", PcsLogic.probeStateWord(true, false, false));
        assertEquals(LaptopStatus.Tone.WARN, PcsLogic.probeTone(true, false, false));

        assertEquals("Asleep", PcsLogic.probeStateWord(false, false, true));
        assertEquals(LaptopStatus.Tone.WARN, PcsLogic.probeTone(false, false, true));

        assertEquals("Can't reach", PcsLogic.probeStateWord(false, false, false));
        assertEquals(LaptopStatus.Tone.BAD, PcsLogic.probeTone(false, false, false));
    }

    @Test
    public void sheetStatusLineIncludesGameCountForEveryReadyPcWithKnownLibrary() {
        assertEquals("Ready · 12 games", PcsLogic.sheetStatusLine("Ready", true, true, 12));
        assertEquals("Ready · 1 game", PcsLogic.sheetStatusLine("Ready", true, true, 1));
        assertEquals("Ready · 0 games", PcsLogic.sheetStatusLine("Ready", true, true, 0));
        assertEquals("Ready", PcsLogic.sheetStatusLine("Ready", true, false, 12));
        assertEquals("Ready", PcsLogic.sheetStatusLine("Ready", true, true, -1));
        assertEquals("Ready · 12 games", PcsLogic.sheetStatusLine("Ready", false, true, 12));
        assertEquals("Asleep", PcsLogic.sheetStatusLine("Asleep", true, true, 12));
        assertEquals("Can't reach", PcsLogic.sheetStatusLine("Can't reach", true, true, 12));
    }

    @Test
    public void hasBatteryDetectsLaptopFromPcInfoAndPowerVariants() {
        assertFalse(PcsLogic.hasBattery((KynthosApi.PcInfo) null));
        assertFalse(PcsLogic.hasBattery((KynthosApi.Power) null));

        KynthosApi.PcInfo snake = GSON.fromJson("{\"has_battery\":true}", KynthosApi.PcInfo.class);
        assertTrue(PcsLogic.hasBatteryField(snake));
        assertTrue(PcsLogic.hasBattery(snake));

        KynthosApi.PcInfo camel = GSON.fromJson("{\"hasBattery\":true}", KynthosApi.PcInfo.class);
        assertTrue(PcsLogic.hasBatteryField(camel));
        assertTrue(PcsLogic.hasBattery(camel));

        KynthosApi.PcInfo boolField = GSON.fromJson("{\"battery\":true}", KynthosApi.PcInfo.class);
        assertTrue(PcsLogic.hasBatteryField(boolField));
        assertTrue(PcsLogic.hasBattery(boolField));

        KynthosApi.PcInfo objPresent = GSON.fromJson("{\"battery\":{\"present\":true}}", KynthosApi.PcInfo.class);
        assertTrue(PcsLogic.hasBatteryField(objPresent));
        assertTrue(PcsLogic.hasBattery(objPresent));

        KynthosApi.PcInfo objHasBattery = GSON.fromJson("{\"battery\":{\"has_battery\":true}}", KynthosApi.PcInfo.class);
        assertTrue(PcsLogic.hasBatteryField(objHasBattery));
        assertTrue(PcsLogic.hasBattery(objHasBattery));

        KynthosApi.PcInfo desktop = GSON.fromJson("{\"has_battery\":false}", KynthosApi.PcInfo.class);
        assertTrue(PcsLogic.hasBatteryField(desktop));
        assertFalse(PcsLogic.hasBattery(desktop));

        KynthosApi.PcInfo missing = GSON.fromJson("{\"awake\":true}", KynthosApi.PcInfo.class);
        assertFalse(PcsLogic.hasBatteryField(missing));
        assertFalse(PcsLogic.hasBattery(missing));

        KynthosApi.Power powerLaptop = new KynthosApi.Power();
        powerLaptop.has_battery = true;
        assertTrue(PcsLogic.hasBattery(powerLaptop));

        KynthosApi.Power powerDesktop = new KynthosApi.Power();
        powerDesktop.has_battery = false;
        assertFalse(PcsLogic.hasBattery(powerDesktop));
    }

    @Test
    public void copyContainsNoEmDashes() {
        String combined = PcsLogic.pcsSummary(2)
                + PcsLogic.sheetStatusLine("Ready", true, true, 5)
                + PcsLogic.forgetTitle("My PC")
                + PcsLogic.forgetMessage()
                + PcsLogic.nowUsingMessage("My PC")
                + PcsLogic.addedMessage("My PC");
        assertEquals(-1, combined.indexOf('\u2014'));
    }
}
