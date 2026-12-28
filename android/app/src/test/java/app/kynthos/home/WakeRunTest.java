package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class WakeRunTest {
    /** A pretend phone and PC that write down what was asked of them. */
    private static final class Fake implements WakeRun.Pc {
        final List<String> did = new ArrayList<>();
        long clock;
        long wakesAt = -1;
        boolean awake;
        boolean hostUp = true;
        boolean wasAllowed = true;
        boolean replaced;
        UnlockKey.Can can = UnlockKey.Can.YES;
        WakeRun.Finger finger = WakeRun.Finger.OK;
        UnlockClient.View view = new UnlockClient.View();
        String end = UnlockClient.Attempt.UNLOCKED;
        UnlockClient.RefusedException refuses;
        int gaps;
        /** Kynthos took over from the power-on service: open, and it knows nothing of the try. */
        boolean handedOver;

        @Override public boolean answers() {
            if (wakesAt >= 0 && clock >= wakesAt) awake = true;
            return awake;
        }
        @Override public void sendWake() { did.add("wake"); }
        @Override public boolean hostReady() { return hostUp; }
        @Override public UnlockClient.View view() throws IOException {
            if (view.attempt != null) {
                if (gaps-- > 0) throw new IOException("gap");
                if (handedOver) {
                    UnlockClient.View other = new UnlockClient.View();
                    other.setUp = true;
                    other.locked = false;
                    return other;
                }
                view.attempt.state = end;
            }
            return view;
        }
        @Override public UnlockKey.Can canProve() { return can; }
        @Override public UnlockClient.View register() {
            did.add("key");
            return view;
        }
        @Override public boolean wasAllowed() { return wasAllowed; }
        @Override public boolean keyReplaced() { return replaced; }
        @Override public WakeRun.Finger askFinger() {
            did.add("finger");
            return finger;
        }
        @Override public UnlockClient.Challenge challenge(String purpose) throws IOException {
            if (refuses != null) throw refuses;
            did.add("challenge " + purpose);
            return new UnlockClient.Challenge();
        }
        @Override public UnlockClient.Attempt unlock(UnlockClient.Challenge c, String purpose) {
            did.add("unlock " + purpose);
            view.attempt = new UnlockClient.Attempt();
            view.attempt.state = UnlockClient.Attempt.SIGNING_IN;
            return view.attempt;
        }
        @Override public void woke() { did.add("woke"); }
        @Override public long now() { return clock; }
        @Override public void sleep(long ms) { clock += ms; }
    }

    private final Fake pc = new Fake();
    private final List<WakeRun.Step> steps = new ArrayList<>();

    @Before
    public void allowedAndLocked() {
        pc.view.setUp = true;
        pc.view.allowed = true;
        pc.view.locked = true;
    }

    private WakeRun.End run(boolean unlock) throws InterruptedException {
        return new WakeRun(pc, (s, h) -> {
            if (steps.isEmpty() || steps.get(steps.size() - 1) != s) steps.add(s);
        }).run(unlock).end;
    }

    @Test
    public void aSleepingPcIsWokenAndUnlockedWithOneFingerprint() throws Exception {
        pc.wakesAt = 3_000;
        assertEquals(WakeRun.End.READY, run(true));
        assertEquals(List.of("finger", "wake", "key", "challenge wake", "unlock wake"), pc.did);
        assertEquals(List.of(WakeRun.Step.values()), steps);
    }

    @Test
    public void anAwakePcIsUnlockedAsAPress() throws Exception {
        pc.awake = true;
        assertEquals(WakeRun.End.READY, run(true));
        assertEquals(List.of("key", "finger", "challenge press", "unlock press"), pc.did);
    }

    @Test
    public void theFirstSignInCountsWhenKynthosTakesOver() throws Exception {
        pc.awake = true;
        pc.gaps = 5;
        pc.handedOver = true;
        assertEquals(WakeRun.End.READY, run(true));
    }

    @Test
    public void wakeOnlyNeverUnlocks() throws Exception {
        pc.wakesAt = 3_000;
        assertEquals(WakeRun.End.LOCKED, run(false));
        assertEquals(List.of("wake", "woke"), pc.did);
    }

    @Test
    public void aPcThatStaysSilentIsToldSoAfterAMinute() throws Exception {
        assertEquals(WakeRun.End.NO_WAKE, run(false));
        assertTrue(pc.clock >= WakeRun.WAKE_TIMEOUT_MS);
        assertEquals("sent again every 8 seconds", 8, pc.did.size());
    }

    @Test
    public void aNewPhoneSendsItsKeyAndIsNotAskedForAFingerprint() throws Exception {
        pc.wakesAt = 1_000;
        pc.wasAllowed = false;
        pc.view.allowed = false;
        assertEquals(WakeRun.End.NOT_ALLOWED, run(true));
        assertEquals(List.of("wake", "key"), pc.did);
    }

    @Test
    public void changedFingerprintsAreSaidAsSuch() throws Exception {
        pc.awake = true;
        pc.replaced = true;
        pc.view.allowed = false;
        assertEquals(WakeRun.End.NEW_KEY, run(true));
    }

    @Test
    public void closingTheQuestionWakesNothing() throws Exception {
        pc.finger = WakeRun.Finger.CANCELLED;
        assertEquals(WakeRun.End.CANCELLED, run(true));
        assertEquals(List.of("finger"), pc.did);
    }

    @Test
    public void whatThePcLacksIsSaid() throws Exception {
        pc.awake = true;
        pc.view.needsNewPassword = true;
        assertEquals(WakeRun.End.NEW_PASSWORD, run(true));
        pc.view.stopped = true;
        pc.view.needsNewPassword = false;
        assertEquals(WakeRun.End.STOPPED, run(true));
        pc.view.stopped = false;
        pc.can = UnlockKey.Can.NO_FINGERPRINT;
        assertEquals(WakeRun.End.NO_FINGERPRINT, run(true));
        pc.view.setUp = false;
        assertEquals(WakeRun.End.NOT_SET_UP, run(true));
        assertFalse(pc.did.contains("finger"));
    }

    @Test
    public void theEndIsWhatThePcSaw() throws Exception {
        pc.awake = true;
        pc.gaps = 3; // a short network gap does not end it
        assertEquals(WakeRun.End.READY, run(true));
        pc.end = UnlockClient.Attempt.EXPIRED;
        assertEquals(WakeRun.End.EXPIRED, run(true));
        pc.end = "failed";
        assertEquals(WakeRun.End.FAILED, run(true));
        pc.end = UnlockClient.Attempt.SIGNING_IN;
        assertEquals("never says it worked by itself", WakeRun.End.FAILED, run(true));
    }

    @Test
    public void refusalsBecomeTheirOwnCards() throws Exception {
        pc.awake = true;
        pc.refuses = new UnlockClient.RefusedException("too_late", "Late.");
        assertEquals(WakeRun.End.EXPIRED, run(true));
        pc.refuses = new UnlockClient.RefusedException("busy", "Busy.");
        assertEquals(WakeRun.End.FAILED, run(true));
    }

    @Test
    public void anUnlockedPcNeedsNoFingerprint() throws Exception {
        pc.awake = true;
        pc.view.locked = false;
        assertEquals(WakeRun.End.READY, run(true));
        assertTrue(pc.did.isEmpty());
    }
}
