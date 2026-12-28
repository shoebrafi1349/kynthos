package app.kynthos.home;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

public class PcStatusLineTest {
    private static final String[] ASLEEP = {"PC asleep · Play wakes it", "down"};

    @Test
    public void aRunningGameIsNamed() {
        assertArrayEquals(new String[]{"Playing Sekiro", "up"}, PcStatusLine.line(true, "Sekiro"));
    }

    @Test
    public void anAnsweringPcWithNothingRunningIsOn() {
        assertArrayEquals(new String[]{"PC on", "up"}, PcStatusLine.line(true, null));
    }

    @Test
    public void aSilentPcIsAsleep() {
        assertArrayEquals(ASLEEP, PcStatusLine.line(false, null));
    }
}
