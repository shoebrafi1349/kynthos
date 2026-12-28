package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class PowerWatchTest {
    private static final int T = 30;

    private static PowerWatch.Sample plugged(int pct) {
        return new PowerWatch.Sample(true, true, false, pct);
    }

    private static PowerWatch.Sample battery(int pct) {
        return new PowerWatch.Sample(true, false, true, pct);
    }

    private static List<PowerWatch.Event> none() {
        return Collections.emptyList();
    }

    private static List<PowerWatch.Event> one(PowerWatch.Event e) {
        return Collections.singletonList(e);
    }

    @Test
    public void chargerLostFiresOnceWhenPluggedBecomesUnplugged() {
        PowerWatch w = new PowerWatch();
        assertEquals(none(), w.next(plugged(80), true, T, false));
        assertEquals(one(PowerWatch.Event.CHARGER_LOST), w.next(battery(79), true, T, false));
        assertEquals(none(), w.next(battery(78), true, T, false));
    }

    @Test
    public void startingAlreadyOnBatteryIsNotAChargerLoss() {
        PowerWatch w = new PowerWatch();
        assertEquals(none(), w.next(battery(80), true, T, false));
    }

    @Test
    public void chargerLostFiresAgainAfterThePlugWentBackIn() {
        PowerWatch w = new PowerWatch();
        w.next(plugged(80), true, T, false);
        w.next(battery(79), true, T, false);
        w.next(plugged(79), true, T, false);
        assertEquals(one(PowerWatch.Event.CHARGER_LOST), w.next(battery(78), true, T, false));
    }

    @Test
    public void lowFiresOnceAtTheThresholdAndAgainAtFifteen() {
        PowerWatch w = new PowerWatch();
        assertEquals(none(), w.next(battery(31), true, T, false));
        assertEquals(one(PowerWatch.Event.BATTERY_LOW), w.next(battery(30), true, T, false));
        assertEquals(none(), w.next(battery(29), true, T, false));
        assertEquals(none(), w.next(battery(16), true, T, false));
        assertEquals(one(PowerWatch.Event.BATTERY_LOW), w.next(battery(15), true, T, false));
        assertEquals(none(), w.next(battery(14), true, T, false));
    }

    @Test
    public void firstSampleAlreadyUnderFifteenFiresOnlyOneLowWarning() {
        PowerWatch w = new PowerWatch();
        assertEquals(one(PowerWatch.Event.BATTERY_LOW), w.next(battery(12), true, T, false));
        assertEquals(none(), w.next(battery(11), true, T, false));
    }

    @Test
    public void unplugAtLowBatteryGivesBothEvents() {
        PowerWatch w = new PowerWatch();
        w.next(plugged(25), true, T, false);
        assertEquals(Arrays.asList(PowerWatch.Event.CHARGER_LOST, PowerWatch.Event.BATTERY_LOW),
                w.next(battery(25), true, T, false));
    }

    @Test
    public void aReturningChargerClearsLowSoItCanFireAgain() {
        PowerWatch w = new PowerWatch();
        w.next(battery(25), true, T, false);
        w.next(plugged(26), true, T, false);
        assertEquals(Arrays.asList(PowerWatch.Event.CHARGER_LOST, PowerWatch.Event.BATTERY_LOW),
                w.next(battery(25), true, T, false));
    }

    @Test
    public void aBatteryBouncingAroundTheThresholdWarnsOnce() {
        PowerWatch w = new PowerWatch();
        assertEquals(one(PowerWatch.Event.BATTERY_LOW), w.next(battery(29), true, T, false));
        assertEquals(none(), w.next(battery(31), true, T, false));
        assertEquals(none(), w.next(battery(32), true, T, false));
        assertEquals(none(), w.next(battery(29), true, T, false));
    }

    @Test
    public void lowRearmsOnceTheBatteryIsThreeAboveTheThreshold() {
        PowerWatch w = new PowerWatch();
        w.next(battery(29), true, T, false);
        assertEquals(none(), w.next(battery(33), true, T, false));
        assertEquals(one(PowerWatch.Event.BATTERY_LOW), w.next(battery(29), true, T, false));
    }

    @Test
    public void noBatteryMeansNoEvents() {
        PowerWatch w = new PowerWatch();
        PowerWatch.Sample desktop = new PowerWatch.Sample(false, false, false, null);
        assertEquals(none(), w.next(desktop, true, T, false));
        assertEquals(none(), w.next(null, true, T, false));
    }

    @Test
    public void unknownPercentNeverWarnsLow() {
        PowerWatch w = new PowerWatch();
        assertEquals(none(), w.next(new PowerWatch.Sample(true, false, true, null), true, T, false));
    }

    @Test
    public void disabledAndMutedSilenceEverything() {
        PowerWatch off = new PowerWatch();
        off.next(plugged(80), false, T, false);
        assertEquals(none(), off.next(battery(10), false, T, false));
        PowerWatch muted = new PowerWatch();
        muted.next(plugged(80), true, T, true);
        assertEquals(none(), muted.next(battery(10), true, T, true));
        assertTrue(muted.next(battery(9), true, T, true).isEmpty());
    }

    @Test
    public void mutingAfterTheFactDoesNotReplayEarlierWarnings() {
        PowerWatch w = new PowerWatch();
        w.next(plugged(80), true, T, false);
        w.next(battery(29), true, T, false);
        assertEquals(none(), w.next(battery(28), true, T, true));
    }

    @Test
    public void aLowerThresholdDelaysTheWarning() {
        PowerWatch w = new PowerWatch();
        assertEquals(none(), w.next(battery(30), true, 20, false));
        assertEquals(one(PowerWatch.Event.BATTERY_LOW), w.next(battery(20), true, 20, false));
    }
}
