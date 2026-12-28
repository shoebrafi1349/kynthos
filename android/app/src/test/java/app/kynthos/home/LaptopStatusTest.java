package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import app.kynthos.home.LaptopStatus.Fix;
import app.kynthos.home.LaptopStatus.Holder;
import app.kynthos.home.LaptopStatus.Info;
import app.kynthos.home.LaptopStatus.State;
import app.kynthos.home.LaptopStatus.Tone;

import org.junit.Test;

public class LaptopStatusTest {
    private static State of(boolean waking, boolean answered, boolean canWake, Boolean host, Holder holder) {
        return LaptopStatus.state(waking, answered, canWake, host, holder);
    }

    @Test
    public void wakingBeatsEverythingElse() {
        assertEquals(State.WAKING, of(true, false, true, null, Holder.NONE));
        assertEquals(State.WAKING, of(true, true, true, false, Holder.TV));
    }

    @Test
    public void silentLaptopIsAsleepWhenItCanBeWokenAndOffWhenNot() {
        assertEquals(State.ASLEEP, of(false, false, true, null, Holder.NONE));
        assertEquals(State.OFF, of(false, false, false, null, Holder.NONE));
    }

    @Test
    public void answeringLaptopWithStuckHostIsHostStuck() {
        assertEquals(State.HOST_STUCK, of(false, true, true, Boolean.FALSE, Holder.NONE));
        assertEquals(State.READY, of(false, true, true, Boolean.TRUE, Holder.NONE));
        assertEquals(State.READY, of(false, true, true, null, Holder.NONE));
    }

    @Test
    public void whoHoldsTheStreamDecidesTheBusyStates() {
        assertEquals(State.PLAYING_HERE, of(false, true, true, true, Holder.THIS_PHONE));
        assertEquals(State.ON_TV, of(false, true, true, true, Holder.TV));
        assertEquals(State.OTHER_DEVICE, of(false, true, true, true, Holder.OTHER));
    }

    @Test
    public void holderTellsPhoneTvAndOtherApart() {
        assertEquals(Holder.NONE, LaptopStatus.holder(false, true, "S24", "S24", false));
        assertEquals(Holder.NONE, LaptopStatus.holder(true, false, "S24", "S24", false));
        assertEquals(Holder.THIS_PHONE, LaptopStatus.holder(true, true, "s24 ", "S24", false));
        assertEquals(Holder.THIS_PHONE, LaptopStatus.holder(true, true, null, "S24", false));
        assertEquals(Holder.OTHER, LaptopStatus.holder(true, true, "Mum's phone", "S24", false));
        assertEquals(Holder.TV, LaptopStatus.holder(true, true, "S24", "S24", true));
        assertEquals(Holder.TV, LaptopStatus.holder(false, false, null, "S24", true));
    }

    @Test
    public void routeWordFollowsTheNetwork() {
        assertEquals("Away", LaptopStatus.route(false, false));
        assertEquals("Away", LaptopStatus.route(false, true));
        assertEquals("Cable", LaptopStatus.route(true, true));
        assertEquals("Wi-Fi", LaptopStatus.route(true, false));
    }

    @Test
    public void readyIslandShowsRouteAndMilliseconds() {
        Info i = LaptopStatus.describe(State.READY, "Wi-Fi", 6, null);
        assertEquals(Tone.OK, i.tone);
        assertEquals("Wi-Fi · 6 ms", i.island);
        assertEquals("Awake, 6 ms away", i.detail);
        assertNull(i.fix);
        assertEquals("Wi-Fi", LaptopStatus.describe(State.READY, "Wi-Fi", null, null).island);
        assertEquals("PC", LaptopStatus.describe(State.READY, "", null, null).island);
    }

    @Test
    public void everyProblemStateHasAToneAndAFix() {
        assertEquals(Tone.WARN, LaptopStatus.describe(State.WAKING, "", null, null).tone);
        assertNull(LaptopStatus.describe(State.WAKING, "", null, null).fix);
        assertEquals(Fix.WAKE, LaptopStatus.describe(State.ASLEEP, "", null, null).fix);
        assertEquals(Tone.BAD, LaptopStatus.describe(State.OFF, "", null, null).tone);
        assertEquals(Fix.CHECK_AGAIN, LaptopStatus.describe(State.OFF, "", null, null).fix);
        assertEquals(Tone.WARN, LaptopStatus.describe(State.HOST_STUCK, "", null, null).tone);
        assertEquals(Fix.RESUME, LaptopStatus.describe(State.PLAYING_HERE, "Wi-Fi", 6, null).fix);
        assertEquals(Fix.STOP_ON_TV, LaptopStatus.describe(State.ON_TV, "Wi-Fi", 6, null).fix);
    }

    @Test
    public void otherDeviceNamesWhoIsStreaming() {
        Info i = LaptopStatus.describe(State.OTHER_DEVICE, "", null, "Mum's phone");
        assertEquals("Mum's phone is streaming", i.title);
        assertEquals(Fix.TAKE_OVER, i.fix);
        assertEquals("Another device is streaming", LaptopStatus.describe(State.OTHER_DEVICE, "", null, " ").title);
    }

    @Test
    public void noWordsAreEmDashed() {
        for (State s : State.values()) {
            Info i = LaptopStatus.describe(s, "Wi-Fi", 6, "Mum's phone");
            assertEquals(-1, (i.title + i.detail + i.island).indexOf('—'));
        }
    }
}
