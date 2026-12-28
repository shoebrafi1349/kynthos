package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PhoneWakeTest {
    @Test
    public void wakeWordsNameThePc() {
        assertEquals("Waking MY-PC...", PhoneWake.wakingText("MY-PC"));
        assertEquals("MY-PC is awake", PhoneWake.awakeText("MY-PC"));
        assertTrue(PhoneWake.failedText("MY-PC").startsWith("MY-PC did not wake up."));
    }

    @Test
    public void noDashesInTheWords() {
        String all = PhoneWake.wakingText("X") + PhoneWake.awakeText("X") + PhoneWake.failedText("X");
        assertFalse(all.indexOf((char) 0x2014) >= 0);
    }

    @Test
    public void thePhoneWaitsAFullMinute() {
        assertEquals(60_000L, PhoneWake.TIMEOUT_MS);
    }

    @Test
    public void relayIdFromPcName() {
        assertEquals("my-pc", WakeRelay.relayId("MY-PC"));
    }
}
