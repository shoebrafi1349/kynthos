package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Round 69: a way back to pairing when the TV forgot the phone. */
public class RemoteForgotNoticeTest {
    @Test
    public void aTvThatAnswersOnOrOffKnowsThePhone() {
        assertTrue(RemoteForgotNotice.knowsPhone(TvRemote.State.ON));
        assertTrue(RemoteForgotNotice.knowsPhone(TvRemote.State.OFF));
    }

    @Test
    public void aRefusedOrUnreachableTvKeepsTheNotice() {
        assertFalse(RemoteForgotNotice.knowsPhone(TvRemote.State.UNKNOWN));
        assertFalse(RemoteForgotNotice.knowsPhone(TvRemote.State.UNREACHABLE));
        assertFalse(RemoteForgotNotice.knowsPhone(null));
    }

    @Test
    public void settingsRowSaysWhatToDo() {
        assertEquals("set up", SettingsActivity.pairWord(false, null));
        assertEquals("set up", SettingsActivity.pairWord(false, TvRemote.State.ON));
        assertEquals("paired", SettingsActivity.pairWord(true, null));
        assertEquals("paired", SettingsActivity.pairWord(true, TvRemote.State.ON));
        assertEquals("paired", SettingsActivity.pairWord(true, TvRemote.State.UNREACHABLE));
        assertEquals("pair again", SettingsActivity.pairWord(true, TvRemote.State.UNKNOWN));
    }

    @Test
    public void theToastNoLongerAsksForSomethingItCannotDo() {
        assertFalse(RemoteForgotNotice.TOAST.contains("Set the remote up"));
    }
}
