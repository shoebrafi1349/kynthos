package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ArriveTest {
    private static final long NOW = 1_000_000_000L;
    private static final long LONG_AGO = NOW - 8 * 60 * 60_000L;
    private static final int TUESDAY = 1;
    private static final int SUNDAY = 6;
    private static final int EVENING = 19 * 60;

    private static KynthosArrive.Rules on() {
        KynthosArrive.Rules r = new KynthosArrive.Rules();
        r.on = true;
        return r;
    }

    @Test
    public void comingHomeWakesOnlyOnTheChosenDaysAndHours() {
        assertTrue(KynthosArrive.shouldWake(on(), TUESDAY, EVENING, NOW, LONG_AGO, 0));
        assertFalse(KynthosArrive.shouldWake(new KynthosArrive.Rules(), TUESDAY, EVENING, NOW, LONG_AGO, 0));
        assertFalse(KynthosArrive.shouldWake(on(), SUNDAY, EVENING, NOW, LONG_AGO, 0));
        assertTrue(KynthosArrive.shouldWake(on(), TUESDAY, 23 * 60, NOW, LONG_AGO, 0));
        assertFalse(KynthosArrive.shouldWake(on(), TUESDAY, 23 * 60 + 1, NOW, LONG_AGO, 0));
        assertFalse("after midnight", KynthosArrive.shouldWake(on(), TUESDAY, 30, NOW, LONG_AGO, 0));
    }

    @Test
    public void aWifiDropAtHomeIsNotComingHome() {
        assertFalse(KynthosArrive.shouldWake(on(), TUESDAY, EVENING, NOW, 0, 0));
        assertFalse(KynthosArrive.shouldWake(on(), TUESDAY, EVENING, NOW, NOW - 60_000, 0));
        assertFalse("just woken", KynthosArrive.shouldWake(on(), TUESDAY, EVENING, NOW, LONG_AGO, NOW - 5 * 60_000));
        assertTrue("the clock went back", KynthosArrive.shouldWake(on(), TUESDAY, EVENING, NOW, LONG_AGO, NOW + 1));
    }

    @Test
    public void theLatestTimeStaysInsideTheDay() {
        assertEquals("23:59", KynthosArrive.clock(KynthosArrive.moveUntil(23 * 60 + 45, 60)));
        assertEquals("05:00", KynthosArrive.clock(KynthosArrive.moveUntil(5 * 60 + 15, -60)));
    }

    @Test
    public void theRowSaysHowItIsSet() {
        assertEquals("Off", KynthosArrive.summary(new KynthosArrive.Rules(), "Home"));
        assertEquals("On: Home, not after 23:00", KynthosArrive.summary(on(), "Home"));
        assertEquals("On: home Wi-Fi, not after 23:00", KynthosArrive.summary(on(), ""));
    }

    @Test
    public void anAddressRangeIsTheSameForEveryAddressInIt() {
        byte[] ip = {(byte) 192, 0, 2, (byte) 200};
        assertEquals("192.0.2.0/24", KynthosArrive.range(ip, 24));
        assertEquals("192.0.2.200/32", KynthosArrive.range(ip, 32));
        assertEquals("0.0.0.0/0", KynthosArrive.range(ip, 0));
    }
}
