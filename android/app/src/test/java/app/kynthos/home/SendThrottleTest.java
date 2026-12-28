package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SendThrottleTest {
    @Test
    public void theFirstSendGoesAtOnce() {
        assertEquals(0, new SendThrottle(5).waitMs(1_000));
    }

    @Test
    public void fivePerSecondMeansTwoHundredMillisecondsApart() {
        SendThrottle t = new SendThrottle(5);
        t.sent(1_000);
        assertEquals(200, t.waitMs(1_000));
        assertEquals(50, t.waitMs(1_150));
        assertEquals(0, t.waitMs(1_200));
        assertEquals(0, t.waitMs(5_000));
    }

    @Test
    public void aBurstIsHeldToTheLimit() {
        SendThrottle t = new SendThrottle(5);
        int sends = 0;
        for (long now = 0; now < 1_000; now += 10) {
            if (t.waitMs(now) == 0) {
                t.sent(now);
                sends++;
            }
        }
        assertEquals(5, sends);
    }
}
