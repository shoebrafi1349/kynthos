package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import app.kynthos.home.ReadyLogic.Facts;
import app.kynthos.home.ReadyLogic.Fix;
import app.kynthos.home.ReadyLogic.Link;
import app.kynthos.home.ReadyLogic.Pc;
import app.kynthos.home.ReadyLogic.Tone;
import app.kynthos.home.ReadyLogic.Verdict;

public class ReadyLogicTest {
    private static Facts good() {
        Facts f = new Facts();
        f.rssi = -50;
        f.mhz = 5200;
        f.hostAnswering = true;
        f.pingMs = 8;
        f.speedTried = true;
        f.speedKbps = 200_000;
        f.neededKbps = 25_000;
        f.lighterKbps = 12_000;
        return f;
    }

    private static void says(Facts f, String line, Fix fix) {
        Verdict v = ReadyLogic.decide(f);
        assertEquals(line, v.line);
        assertEquals(fix, v.fix);
    }

    @Test
    public void allGoodIsReadyToPlay() {
        says(good(), "Ready to play", Fix.PLAY);
        assertEquals(Tone.OK, ReadyLogic.decide(good()).tone);
        assertEquals("Your connection is fast enough for this picture.", ReadyLogic.decide(good()).sentence());
    }

    @Test
    public void signalThreshold() {
        Facts f = good();
        f.rssi = -69;
        says(f, "Ready to play", Fix.PLAY);
        f.rssi = -70;
        says(f, "Wi-Fi is weak here", Fix.MOVE_CLOSER);
        assertTrue(ReadyLogic.decide(f).offersLighter(f));
        f.rssi = null;
        says(f, "Ready to play", Fix.PLAY);
        f.link = Link.CABLE;
        f.rssi = -90;
        says(f, "Ready to play", Fix.PLAY);
    }

    @Test
    public void weakSignalNeverSuggestsFiveGigahertz() {
        Facts f = good();
        f.rssi = -80;
        f.mhz = 2437;
        f.speedKbps = 10_000;
        says(f, "Wi-Fi is weak here", Fix.MOVE_CLOSER);
    }

    @Test
    public void slowSpeedUsesThePlansHeadroom() {
        Facts f = good();
        f.speedKbps = 36_000; // 25,000 fits inside 70 percent of this
        says(f, "Ready to play", Fix.PLAY);
        f.speedKbps = 35_000;
        says(f, "Wi-Fi is slow here", Fix.LIGHTER);
    }

    @Test
    public void slowOnTwoPointFourSuggestsFiveGigahertzOnlyWhenTheBandWasRead() {
        Facts f = good();
        f.speedKbps = 10_000;
        f.mhz = 2412;
        says(f, "Wi-Fi is slow here", Fix.SWITCH_5G);
        f.mhz = 0;
        says(f, "Wi-Fi is slow here", Fix.LIGHTER);
        f.lighterKbps = -1;
        says(f, "Wi-Fi is slow here", Fix.CHECK_AGAIN);
        f.link = Link.CABLE;
        says(f, "The connection is slow", Fix.CHECK_AGAIN);
    }

    @Test
    public void mobileDataSaysWhatItCostsAndThatSpeedWasNotTested() {
        Facts f = good();
        f.link = Link.MOBILE;
        f.metered = true;
        f.speedTried = false;
        f.speedKbps = -1;
        f.neededKbps = 12_000;
        f.lighterKbps = 5_000;
        says(f, "On mobile data (about 5 GB an hour)", Fix.LIGHTER);
        assertTrue(ReadyLogic.decide(f).sentence().contains("Speed was not tested"));
        f.lighterKbps = -1;
        says(f, "On mobile data (about 5 GB an hour)", Fix.PLAY);
        f.link = Link.WIFI;
        says(f, "This Wi-Fi counts data (about 5 GB an hour)", Fix.PLAY);
    }

    @Test
    public void dataPerHourWords() {
        assertEquals("about 2 GB an hour", ReadyLogic.dataPerHour(5_000));
        assertEquals("less than 1 GB an hour", ReadyLogic.dataPerHour(800));
    }

    @Test
    public void thePcComesBeforeTheConnection() {
        Facts f = good();
        f.rssi = -85;
        f.pc = Pc.SILENT;
        f.canWake = true;
        says(f, "Your PC may be asleep", Fix.WAKE);
        assertTrue(ReadyLogic.decide(f).sentence().contains("asleep"));
        f.canWake = false;
        says(f, "Your PC was not found", Fix.CHECK_AGAIN);
        f.pc = Pc.ERROR;
        says(f, "Could not check", Fix.CHECK_AGAIN);
        f.pc = Pc.ANSWERED;
        f.hostAnswering = false;
        says(f, "Your PC is not ready to stream", Fix.CHECK_AGAIN);
        f.hostAnswering = null;
        f.busy = true;
        says(f, "Another screen is playing", Fix.CHECK_AGAIN);
        f.link = Link.NONE;
        says(f, "No Wi-Fi or mobile data", Fix.CHECK_AGAIN);
    }

    @Test
    public void aFailedSpeedTestNeverReadsAsReady() {
        Facts f = good();
        f.speedKbps = -1;
        says(f, "Could not check the speed", Fix.CHECK_AGAIN);
        f.speedUnsupported = true;
        says(f, "Could not check the speed", Fix.PLAY);
        assertTrue(ReadyLogic.decide(f).sentence().contains("Update Kynthos"));
    }

    @Test
    public void slowOrLostReplies() {
        Facts f = good();
        f.pingMs = 60;
        f.lostCalls = 1;
        says(f, "Ready to play", Fix.PLAY);
        f.pingMs = 61;
        says(f, "The connection is unsteady", Fix.PLAY);
        f.pingMs = 8;
        f.lostCalls = 2;
        says(f, "The connection is unsteady", Fix.LIGHTER);
        f.lighterKbps = -1;
        says(f, "The connection is unsteady", Fix.MOVE_CLOSER);
    }

    @Test
    public void theQuickLineNeedsNoMeasurement() {
        Facts f = new Facts();
        f.neededKbps = 25_000;
        Verdict v = ReadyLogic.decide(f);
        assertEquals("Ready to play", v.line);
        assertEquals("Speed not tested", v.picture.result);
        assertFalse(v.offersLighter(f));
    }

    @Test
    public void speedFromBytes() {
        assertEquals(80_000, ReadyLogic.kbps(10_000_000, 1_000));
        assertEquals(-1, ReadyLogic.kbps(0, 5_000));
    }
}
