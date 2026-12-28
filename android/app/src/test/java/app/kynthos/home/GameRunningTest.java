package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import app.kynthos.home.GameRunning.Mode;

import org.junit.Test;

public class GameRunningTest {
    @Test
    public void nothingRunningLeavesThePageAlone() {
        assertEquals(Mode.NONE, GameRunning.mode("a", null, null));
    }

    @Test
    public void thisGameOnTheTvLeavesThePageAloneSoThePhoneCanJoin() {
        assertEquals(Mode.NONE, GameRunning.mode("a", "a", null));
        assertEquals(Mode.NONE, GameRunning.mode("a", "a", "a"));
    }

    @Test
    public void anotherGameOnTheTvOffersJoinAndSwitch() {
        assertEquals("Join Elden Ring here", GameRunning.joinLabel("Elden Ring"));
        assertEquals("Switch to Palworld", GameRunning.switchLabel("Palworld"));
    }

    @Test
    public void anotherGameOnTheTv() {
        assertEquals(Mode.OTHER_ON_TV, GameRunning.mode("a", "b", null));
        assertEquals(Mode.OTHER_ON_TV, GameRunning.mode("a", "b", "b"));
    }

    @Test
    public void aStaleTvMarkIsIgnoredWhenAnotherSessionRuns() {
        assertEquals(Mode.OTHER_RUNNING, GameRunning.mode("a", "b", "c"));
        assertEquals(Mode.NONE, GameRunning.mode("a", "b", "a"));
    }

    @Test
    public void anotherGameOnTheLaptopIsStillRunning() {
        assertEquals(Mode.OTHER_RUNNING, GameRunning.mode("a", null, "b"));
        assertEquals(Mode.NONE, GameRunning.mode("a", null, "a"));
    }

    @Test
    public void wordsNameTheGame() {
        assertEquals("Elden Ring is still running", GameRunning.stillRunning(" Elden Ring "));
        assertEquals("The game is still running", GameRunning.stillRunning(null));
        assertEquals("Resume Elden Ring", GameRunning.resumeLabel("Elden Ring"));
    }

    @Test
    public void theStreamPanelsRedButtonSaysEndDesktopOnTheDesktop() {
        assertEquals("End desktop", GameRunning.streamQuitLabel(KynthosLaunch.isDesktop("Windows Desktop")));
        assertEquals("Quit game", GameRunning.streamQuitLabel(KynthosLaunch.isDesktop("Elden Ring")));
        assertEquals("End the desktop?", GameRunning.streamQuitTitle(true));
        org.junit.Assert.assertFalse(GameRunning.streamQuitBody(true).contains("progress"));
        org.junit.Assert.assertTrue(GameRunning.streamQuitBody(false).contains("unsaved progress"));
    }
}
