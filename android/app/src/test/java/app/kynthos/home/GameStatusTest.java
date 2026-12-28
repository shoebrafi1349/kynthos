package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

public class GameStatusTest {
    @Test
    public void statusCopyWhenReady() {
        KynthosPcState.StatusCopy ready = KynthosPcState.statusCopy(false);
        assertEquals("Your PC is ready", ready.title);
        assertEquals("Tap Play to start", ready.body);
        assertEquals("Your PC is ready", KynthosPcState.statusTitle(false));
        assertEquals("Tap Play to start", KynthosPcState.statusBody(false));
    }

    @Test
    public void statusCopyWhenAsleep() {
        KynthosPcState.StatusCopy asleep = KynthosPcState.statusCopy(true);
        assertEquals("Your PC is asleep", asleep.title);
        assertEquals("We can wake it for you", asleep.body);
        assertEquals("Your PC is asleep", KynthosPcState.statusTitle(true));
        assertEquals("We can wake it for you", KynthosPcState.statusBody(true));
    }

    @Test
    public void constantsMatchMockupSpec() {
        assertEquals("Your PC is ready", KynthosPcState.STATUS_READY_TITLE);
        assertEquals("Tap Play to start", KynthosPcState.STATUS_READY_BODY);
        assertEquals("Your PC is asleep", KynthosPcState.STATUS_ASLEEP_TITLE);
        assertEquals("We can wake it for you", KynthosPcState.STATUS_ASLEEP_BODY);
    }

    @Test
    public void statusCopyHasNoDashes() {
        String all = KynthosPcState.STATUS_READY_TITLE + KynthosPcState.STATUS_READY_BODY
                + KynthosPcState.STATUS_ASLEEP_TITLE + KynthosPcState.STATUS_ASLEEP_BODY;
        assertFalse(all.indexOf((char) 0x2014) >= 0);
        assertFalse(all.indexOf((char) 0x2013) >= 0);
    }
}
