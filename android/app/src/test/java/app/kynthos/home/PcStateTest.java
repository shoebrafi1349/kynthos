package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import app.kynthos.home.KynthosPcState.Act;
import app.kynthos.home.KynthosPcState.Library;
import app.kynthos.home.KynthosPcState.Page;
import app.kynthos.home.KynthosPcState.WakeAction;

import java.util.Arrays;
import java.util.Calendar;
import java.util.TimeZone;

import org.junit.Test;

public class PcStateTest {
    private static final TimeZone IST = TimeZone.getTimeZone("Asia/Kolkata");

    private static long ist(int y, int month0, int d, int h, int min) {
        Calendar c = Calendar.getInstance(IST);
        c.clear();
        c.set(y, month0, d, h, min);
        return c.getTimeInMillis();
    }

    // ---- An answered failure is not an asleep PC

    @Test
    public void anHttp500IsAnAnsweredFailureNotAnUnreachablePc() {
        assertEquals(KynthosPcState.Reach.ANSWERED_BUT_FAILED,
                KynthosPcState.reach(new KynthosApi.ApiException(500, "boom")));
        assertEquals(KynthosPcState.Reach.ANSWERED_BUT_FAILED,
                KynthosPcState.reach(new KynthosApi.ApiException(404, "missing")));
    }

    @Test
    public void anUnreadableReplyFromAnAwakePcIsAnAnsweredFailure() {
        assertEquals(KynthosPcState.Reach.ANSWERED_BUT_FAILED,
                KynthosPcState.reach(new com.google.gson.JsonSyntaxException("bad json")));
    }

    @Test
    public void aTimeoutRefusalOrUnreachableHostIsTheUnreachableState() {
        assertEquals(KynthosPcState.Reach.UNREACHABLE, KynthosPcState.reach(new java.net.SocketTimeoutException("slow")));
        assertEquals(KynthosPcState.Reach.UNREACHABLE, KynthosPcState.reach(new java.net.ConnectException("refused")));
        assertEquals(KynthosPcState.Reach.UNREACHABLE, KynthosPcState.reach(new java.net.UnknownHostException("gone")));
        assertEquals(KynthosPcState.Reach.UNREACHABLE, KynthosPcState.reach(new java.io.IOException("reset")));
        assertEquals(KynthosPcState.Reach.UNREACHABLE, KynthosPcState.reach(null));
    }

    @Test
    public void anApiExceptionWithoutAStatusIsNotAnAnswer() {
        assertEquals(KynthosPcState.Reach.UNREACHABLE, KynthosPcState.reach(new KynthosApi.ApiException(0, "no reply")));
    }

    @Test
    public void aLoadFailureOnAnAwakePcShowsCouldNotLoadWithTryAgainOnly() {
        assertEquals(Library.LOAD_FAILED, KynthosPcState.library(true, true, true, 0, 0));
        assertEquals(Library.LOAD_FAILED, KynthosPcState.library(true, true, true, 5, 2));
        assertEquals(Library.UNREACHABLE, KynthosPcState.library(true, false, false, 5, 2));
        Page p = KynthosPcState.libraryLoadFailed();
        assertEquals(Arrays.asList(Act.RETRY), p.acts);
        assertEquals("Could not load", p.title);
        assertEquals(Arrays.asList(Act.RETRY), Arrays.asList(KynthosPcState.homeLoadFailedCard().act));
        assertFalse(p.body.indexOf((char) 0x2014) >= 0);
    }

    // ---- Library page

    @Test
    public void nothingIsDecidedBeforeTheFirstAnswer() {
        assertEquals(Library.LOADING, KynthosPcState.library(false, false, 0, 0));
        assertEquals(Library.LOADING, KynthosPcState.library(false, true, 0, 0));
    }

    @Test
    public void aPcThatAnsweredWithNothingIsEmpty() {
        assertEquals(Library.EMPTY, KynthosPcState.library(true, true, 0, 0));
    }

    @Test
    public void appsAloneAreNotEmpty() {
        assertEquals(Library.GAMES, KynthosPcState.library(true, true, 0, 2));
        assertEquals(Library.GAMES, KynthosPcState.library(true, true, 3, 0));
    }

    @Test
    public void aPcThatDidNotAnswerIsUnreachableEvenWithSavedGames() {
        assertEquals(Library.UNREACHABLE, KynthosPcState.library(true, false, 5, 0));
        assertEquals(Library.UNREACHABLE, KynthosPcState.library(true, false, 0, 0));
    }

    @Test
    public void theEmptyPageOffersTryAgainOnly() {
        Page p = KynthosPcState.libraryEmpty();
        assertEquals("No games on your PC yet", p.title);
        assertEquals(Arrays.asList(Act.RETRY), p.acts);
    }

    @Test
    public void anAsleepPcOffersWakeAndTryAgain() {
        Page p = KynthosPcState.libraryUnreachable(true, false);
        assertEquals("Your PC is asleep", p.title);
        assertEquals(Arrays.asList(Act.WAKE, Act.RETRY), p.acts);
        assertEquals("Wake my PC", Act.WAKE.label);
    }

    @Test
    public void aPcThatJustDoesNotAnswerOffersTryAgainOnly() {
        Page p = KynthosPcState.libraryUnreachable(false, false);
        assertEquals("Your PC is not answering", p.title);
        assertEquals(Arrays.asList(Act.RETRY), p.acts);
    }

    @Test
    public void awayFromHomeTheNotAnsweringPageSaysWhereWakeWorks() {
        assertTrue(KynthosPcState.libraryUnreachable(false, true).body.contains("Wake works on your home Wi-Fi"));
        assertFalse(KynthosPcState.libraryUnreachable(false, false).body.contains("Wake works"));
    }

    // ---- Wake decision

    @Test
    public void wakeIsOfferedOnlyAtHomeWithAKnownAddressWhenThePcIsSilent() {
        assertTrue(KynthosPcState.asleep(false, true, true));
        assertFalse(KynthosPcState.asleep(true, true, true));
        assertFalse(KynthosPcState.asleep(false, false, true));
        assertFalse(KynthosPcState.asleep(false, true, false));
    }

    @Test
    public void awayFromHomeWithAnAddressGetsTheHint() {
        assertTrue(KynthosPcState.awayHint(false, true, false));
        assertFalse(KynthosPcState.awayHint(false, true, true));
        assertFalse(KynthosPcState.awayHint(true, true, false));
        assertFalse(KynthosPcState.awayHint(false, false, false));
    }

    @Test
    public void pressingWakeDecidesByNetworkAndAddress() {
        assertEquals(WakeAction.NONE, KynthosPcState.wakeAction(true, true, true));
        assertEquals(WakeAction.WAKE, KynthosPcState.wakeAction(false, true, true));
        assertEquals(WakeAction.AWAY, KynthosPcState.wakeAction(false, true, false));
        assertEquals(WakeAction.AWAY, KynthosPcState.wakeAction(false, false, false));
        assertEquals(WakeAction.NO_ADDRESS, KynthosPcState.wakeAction(false, false, true));
    }

    @Test
    public void refusalsHaveTheirOwnWords() {
        assertEquals("Wake works on your home Wi-Fi.", KynthosPcState.wakeRefusal(WakeAction.AWAY));
        assertTrue(KynthosPcState.wakeRefusal(WakeAction.NO_ADDRESS).contains("does not know your PC"));
        assertNull(KynthosPcState.wakeRefusal(WakeAction.WAKE));
        assertNull(KynthosPcState.wakeRefusal(WakeAction.NONE));
    }

    @Test
    public void theFailureTextPointsAtWakeOnLan() {
        assertEquals("Could not wake it. Check that Wake on LAN is on in Settings, Phone and TV, on the PC.",
                KynthosPcState.WAKE_FAILED);
        assertEquals("Wake and play", KynthosPcState.WAKE_AND_PLAY);
    }

    // ---- Home card

    @Test
    public void theAsleepCardHasALastSeenLineAndAWakeButton() {
        KynthosPcState.Card c = KynthosPcState.homeCard(true, "last seen 6:12 PM", false);
        assertEquals("Your PC is asleep", c.title);
        assertEquals("last seen 6:12 PM", c.line);
        assertEquals(Act.WAKE, c.act);
        assertEquals("Wake", KynthosPcState.cardButton(c.act));
    }

    @Test
    public void theAsleepCardWithoutALastSeenStillSaysWhatToDo() {
        assertEquals("Tap Wake to turn it on", KynthosPcState.homeCard(true, "", false).line);
    }

    @Test
    public void aSilentPcThatCannotBeWokenGetsTryAgain() {
        KynthosPcState.Card c = KynthosPcState.homeCard(false, "last seen 6:12 PM", true);
        assertEquals("Your PC is not answering", c.title);
        assertEquals(Act.RETRY, c.act);
        assertTrue(c.line.startsWith("last seen 6:12 PM"));
        assertTrue(c.line.contains("Wake works on your home Wi-Fi"));
        assertEquals("Try again", KynthosPcState.cardButton(c.act));
    }

    // ---- Last seen

    @Test
    public void lastSeenTodayIsTwelveHourWithAmPm() {
        long seen = ist(2026, Calendar.OCTOBER, 14, 18, 12);
        long now = ist(2026, Calendar.OCTOBER, 14, 20, 0);
        assertEquals("last seen 6:12 PM", KynthosPcState.lastSeen(seen, now, IST));
    }

    @Test
    public void lastSeenInTheMorningSaysAm() {
        long seen = ist(2026, Calendar.OCTOBER, 14, 9, 5);
        assertEquals("last seen 9:05 AM", KynthosPcState.lastSeen(seen, ist(2026, Calendar.OCTOBER, 14, 10, 0), IST));
    }

    @Test
    public void lastSeenOnAnotherDayNamesTheDay() {
        long seen = ist(2026, Calendar.OCTOBER, 13, 18, 12);
        long now = ist(2026, Calendar.OCTOBER, 14, 8, 0);
        assertEquals("last seen 13 Oct, 6:12 PM", KynthosPcState.lastSeen(seen, now, IST));
    }

    @Test
    public void neverSeenHasNoLine() {
        assertEquals("", KynthosPcState.lastSeen(0, 1000, IST));
    }

    @Test
    public void noTextUsesADash() {
        String all = KynthosPcState.WAKE_AWAY + KynthosPcState.WAKE_NO_ADDRESS + KynthosPcState.WAKE_FAILED + KynthosPcState.WAKE_SHEET_TEXT
                + KynthosPcState.libraryEmpty().body + KynthosPcState.NOT_ANSWERING_TOAST;
        assertFalse(all.indexOf((char) 0x2014) >= 0);
        assertFalse(all.indexOf((char) 0x2013) >= 0);
    }
}
