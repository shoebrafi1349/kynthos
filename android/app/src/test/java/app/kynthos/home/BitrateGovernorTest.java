package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BitrateGovernorTest {

    /** A link that carries {@code capacity} kb/s: anything above it queues, and the queue is the extra delay. */
    private static final class Link {
        final int baseRtt;
        double queuedKbit;
        double smoothRtt;
        int silentSeconds;
        int worstSilence;

        Link(int baseRtt) {
            this.baseRtt = baseRtt;
            this.smoothRtt = baseRtt;
        }

        /** One second; returns what arrived. */
        int second(int sentKbps, int capacity) {
            double total = queuedKbit + sentKbps;
            double arrived = Math.min(total, capacity);
            // The network holds about 3 s of data, then drops the rest.
            queuedKbit = Math.min(total - arrived, capacity * 3.0);
            double rtt = baseRtt + 1000.0 * queuedKbit / Math.max(1, capacity);
            smoothRtt += (rtt - smoothRtt) * 0.7;
            silentSeconds = rtt > 2500 ? silentSeconds + 1 : 0;
            worstSilence = Math.max(worstSilence, silentSeconds);
            return (int) arrived;
        }
    }

    /** Runs a stream; a change reaches the PC two seconds after it was decided (it had to connect first). */
    private static int[] run(BitrateGovernor g, Link link, int[] capacity) {
        return run(g, link, capacity, false);
    }

    /** @param ready a connection was open already, so a change counts from the next second */
    private static int[] run(BitrateGovernor g, Link link, int[] capacity, boolean ready) {
        int[] sent = new int[capacity.length];
        int applied = g.targetKbps(), inFlight = applied;
        for (int t = 0; t < capacity.length; t++) {
            sent[t] = applied;
            int got = link.second(applied, capacity[t]);
            applied = inFlight;
            inFlight = g.tick(t * 1000L, (int) link.smoothRtt, 0f, 30, got);
            if (ready) applied = inFlight;
        }
        return sent;
    }

    private static int[] flat(int kbps, int seconds) {
        int[] c = new int[seconds];
        java.util.Arrays.fill(c, kbps);
        return c;
    }

    @Test
    public void onAGoodLinkItClimbsToTheCapAndStays() {
        BitrateGovernor g = new BitrateGovernor(1500, 5000);
        run(g, new Link(35), flat(20_000, 30));
        assertEquals(5000, g.targetKbps());
        assertFalse(g.everCut());
    }

    @Test
    public void onAWeakLinkItNeverGoesSilentLongEnoughToBeDropped() {
        // 2026-12-21: 2.5 Mb/s and up was too much for the link and every stream ended within 30 s.
        for (int capacity : new int[]{900, 1200, 1800, 2400}) {
            Link link = new Link(40);
            BitrateGovernor g = new BitrateGovernor(1500, 5000);
            int[] sent = run(g, link, flat(capacity, 300));
            assertTrue(capacity + ": silent for " + link.worstSilence + " s", link.worstSilence < 3);
            long sum = 0;
            for (int t = 60; t < 300; t++) sum += sent[t];
            double share = sum / 240.0 / capacity;
            assertTrue(capacity + ": uses " + share, share > 0.6 && share < 1.05);
        }
    }

    @Test
    public void whenTheLinkCollapsesItFollowsAndComesBack() {
        int[] c = flat(6000, 200);
        for (int t = 40; t < 80; t++) c[t] = 1000;
        Link link = new Link(40);
        BitrateGovernor g = new BitrateGovernor(4000, 5000);
        int[] sent = run(g, link, c);
        assertTrue("silent for " + link.worstSilence, link.worstSilence < 5);
        assertTrue(sent[60] <= 1100);
        assertTrue("back at " + sent[199], sent[199] >= 4000);
    }

    /** 2026-12-23: the network can get better too, a bad moment must not leave the stream stuck low. */
    @Test
    public void afterABadMinuteItIsBackAtFullWithinHalfAMinute() {
        for (int bad : new int[]{900, 1500, 3000}) {
            int[] c = flat(20_000, 160);
            for (int t = 20; t < 80; t++) c[t] = bad;
            int[] sent = run(new BitrateGovernor(12_000, 12_000), new Link(40), c);
            int back = 80;
            while (back < 160 && sent[back] < 12_000) back++;
            assertTrue(bad + ": back after " + (back - 80) + " s", back - 80 <= 35);
        }
    }

    @Test
    public void aLinkThatGoesUpAndDownIsFollowedBothWays() {
        int[] c = new int[300];
        for (int t = 0; t < c.length; t++) c[t] = (t / 30) % 2 == 0 ? 8000 : 1500;
        Link link = new Link(40);
        int[] sent = run(new BitrateGovernor(1500, 12_000), link, c, true);
        assertTrue("silent for " + link.worstSilence, link.worstSilence < 5);
        for (int from = 60; from < 300; from += 60) {
            int best = 0;
            for (int t = from; t < from + 30; t++) best = Math.max(best, sent[t]);
            assertTrue("good half from " + from + " reached " + best, best >= 5000);
        }
    }

    @Test
    public void aStalledPictureHalvesTheRateOnce() {
        BitrateGovernor g = new BitrateGovernor(4000, 5000);
        g.tick(0, 40, 0, 30, 4000);
        assertEquals(2000, g.tick(1000, 40, 0, 2000, -1));
        assertEquals(2000, g.tick(2000, 40, 0, 3000, -1));
        assertEquals(1000, g.tick(4000, 40, 0, 5000, -1));
    }

    @Test
    public void lostFramesAloneLowerIt() {
        BitrateGovernor g = new BitrateGovernor(4000, 5000);
        assertEquals(4000, g.tick(0, 40, 4f, 30, 4000));
        assertEquals(3000, g.tick(1000, 40, 4f, 30, 4000));
    }

    @Test
    public void homeWifiHiccupsDoNotLowerIt() {
        BitrateGovernor g = new BitrateGovernor(25_000, 25_000);
        int[] rtts = {4, 5, 3, 40, 60, 12, 5, 30, 4};
        for (int i = 0; i < rtts.length; i++) g.tick(i * 1000L, rtts[i], 0.5f, 20, 24_000);
        assertEquals(25_000, g.targetKbps());
    }

    @Test
    public void itStaysBetweenTheFloorAndTheCap() {
        BitrateGovernor g = new BitrateGovernor(1000, 5000);
        for (int i = 0; i < 60; i++) g.tick(i * 4000L, 1500, 50f, 9000, 100);
        assertEquals(BitrateGovernor.FLOOR_KBPS, g.targetKbps());
        assertEquals(600, new BitrateGovernor(2000, 600).targetKbps());
    }

    @Test
    public void aNewSlowerRouteIsLearned() {
        BitrateGovernor g = new BitrateGovernor(2000, 5000);
        for (int i = 0; i < 20; i++) g.tick(i * 1000L, 10, 0, 30, 2000);
        for (int i = 20; i < 200; i++) g.tick(i * 1000L, 150, 0, 30, 2000);
        assertEquals(5000, g.targetKbps());
    }

    @Test
    public void withoutARoundTripItDoesNotClimb() {
        BitrateGovernor g = new BitrateGovernor(1500, 5000);
        for (int i = 0; i < 30; i++) g.tick(i * 1000L, 0, 0, 30, 1500);
        assertEquals(1500, g.targetKbps());
    }

    /** The rates Vibepollo 2.18.9 logged for these requests in December 2026. */
    @Test
    public void theEncoderRateMatchesTheHostsOwnSum() {
        int[][] logged = {{2500, 1290}, {3500, 1875}, {4000, 2168}, {5000, 2753}, {8000, 4508}, {12_000, 7108}};
        for (int[] l : logged) {
            int got = BitrateGovernor.encoderKbps(l[0]);
            assertTrue(l[0] + " gives " + got + ", host " + l[1], Math.abs(got - l[1]) <= l[1] / 50 + 15);
        }
    }

    /** A stray lost frame every few seconds is the radio, not a full link. */
    @Test
    public void singleLostFramesDoNotWalkItDown() {
        BitrateGovernor g = new BitrateGovernor(4000, 5000);
        for (int t = 0; t < 120; t++) g.tick(t * 1000L, 40, t % 4 == 0 ? 3.4f : 0f, 30, 4000);
        assertEquals(5000, g.targetKbps());
    }

    /** A relayed way to the PC can take half a second all the time, with plenty of room. */
    @Test
    public void aLongButEvenRoundTripIsNotAQueue() {
        for (int rtt : new int[]{340, 600}) {
            BitrateGovernor g = new BitrateGovernor(1500, 5000);
            for (int t = 0; t < 60; t++) g.tick(t * 1000L, rtt + t % 3 * 5, 0f, 30, g.targetKbps());
            assertEquals("at " + rtt + " ms", 5000, g.targetKbps());
            assertEquals(0, g.measuredKbps(60_000, 60_000));
        }
    }

    @Test
    public void theFloorFollowsTheFrameRate() {
        assertEquals(1203, BitrateGovernor.floorKbps(60, 1392));
        assertEquals(885, BitrateGovernor.floorKbps(60, 1024));
        assertEquals(800, BitrateGovernor.floorKbps(30, 1024));
    }

    @Test
    public void aFullLinkTellsWhatItCarries() {
        BitrateGovernor g = new BitrateGovernor(5000, 5000);
        g.tick(0, 40, 0, 30, 4000);
        g.tick(1000, 900, 0, 30, 1500);
        assertEquals("one slow second is no measure", 0, g.measuredKbps(1000, 60_000));
        g.tick(2000, 1900, 0, 30, 200);
        assertEquals(1500, g.measuredKbps(10_000, 60_000));
        assertEquals(0, g.measuredKbps(90_000, 60_000));
    }

    /** A drop to 1.5 Mb/s must come back at 30 fps: 60 fps cannot go under about 2 Mb/s. */
    @Test
    public void thePictureForABadLinkHasFewerFrames() {
        assertEquals(new StreamPlan.Step(540, 30, 2500), StreamQuality.stepForRate(StreamPlan.ladder(false), 1500));
        assertEquals(new StreamPlan.Step(360, 30, 1200), StreamQuality.stepForRate(StreamPlan.ladder(false), 600));
        assertEquals(new StreamPlan.Step(1080, 60, 15_000), StreamQuality.stepForRate(StreamPlan.ladder(false), 10_000));
    }

    @Test
    public void homeStartsFullAndAwayStartsLow() {
        assertEquals(25_000, BitrateGovernor.startKbps(true, 25_000, 0));
        assertEquals(1500, BitrateGovernor.startKbps(false, 5000, 0));
        assertEquals(2800, BitrateGovernor.startKbps(false, 5000, 4000));
        assertEquals(800, BitrateGovernor.startKbps(false, 5000, 900));
        assertEquals(800, BitrateGovernor.startKbps(false, 800, 0));
    }
}
