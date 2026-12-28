package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlayLoadingLogicTest {

    @Test
    public void normalStartShowsConnectingToYourPc() {
        assertEquals("Connecting to your PC", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.CONNECTING, 0));
        assertEquals("Connecting to your PC", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.CONNECTING, 5000));
        assertNull(PlayLoadingLogic.technicalStage(5000, "RTSP handshake"));
    }

    @Test
    public void startingGamePhaseShowsStartingTheGame() {
        assertEquals("Starting the game", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.STARTING_GAME, 2000));
        assertNull(PlayLoadingLogic.technicalStage(2000, "Video stream"));
    }

    @Test
    public void wakingHostShowsWakingYourPcAndSweepPulses() {
        assertEquals("Waking your PC", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.WAKING, 1000));
        assertEquals("Waking your PC", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.WAKING, 10000));
        assertTrue(PlayLoadingLogic.isSweepPulse(PlayLoadingLogic.State.WAKING));
        assertFalse(PlayLoadingLogic.isSweepPulse(PlayLoadingLogic.State.CONNECTING));
        assertFalse(PlayLoadingLogic.isSweepPulse(PlayLoadingLogic.State.STARTING_GAME));
    }

    @Test
    public void slowAfterEightSecondsShowsStillWorkingAndAppendsTechnicalStage() {
        long elapsedMs = 8000;
        assertTrue(PlayLoadingLogic.isSlow(elapsedMs));
        assertEquals("Still working...", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.CONNECTING, elapsedMs));
        assertEquals("RTSP handshake", PlayLoadingLogic.technicalStage(elapsedMs, "RTSP handshake"));
    }

    @Test
    public void slowUnderEightSecondsHidesTechnicalStage() {
        long elapsedMs = 7999;
        assertFalse(PlayLoadingLogic.isSlow(elapsedMs));
        assertEquals("Connecting to your PC", PlayLoadingLogic.statusLine(PlayLoadingLogic.State.CONNECTING, elapsedMs));
        assertNull(PlayLoadingLogic.technicalStage(elapsedMs, "RTSP handshake"));
    }

    @Test
    public void stateInferenceFromStage() {
        assertEquals(PlayLoadingLogic.State.CONNECTING,
                PlayLoadingLogic.stateForStage("RTSP handshake", false));
        assertEquals(PlayLoadingLogic.State.CONNECTING,
                PlayLoadingLogic.stateForStage("", false));
        assertEquals(PlayLoadingLogic.State.STARTING_GAME,
                PlayLoadingLogic.stateForStage("Control stream", false));
        assertEquals(PlayLoadingLogic.State.STARTING_GAME,
                PlayLoadingLogic.stateForStage("Video stream", false));
        assertEquals(PlayLoadingLogic.State.STARTING_GAME,
                PlayLoadingLogic.stateForStage("Audio stream", false));
        assertEquals(PlayLoadingLogic.State.STARTING_GAME,
                PlayLoadingLogic.stateForStage("Starting app", false));
        assertEquals(PlayLoadingLogic.State.WAKING,
                PlayLoadingLogic.stateForStage("Video stream", true));
    }

    @Test
    public void qualityBadgeFormattingContainsNoEmDash() {
        String badge = PlayLoadingLogic.formatQualityBadge("Example-PC", 1080, 45);
        assertEquals("Example-PC \u00B7 1080p 45 fps", badge);
        assertFalse(badge.contains("\u2014")); // em dash
        assertFalse(badge.contains("\u2013")); // en dash
    }

    @Test
    public void tvTextSizesRespectMinimumFloor() {
        assertTrue(PlayLoadingLogic.TV_STATUS_TEXT_CQ >= PlayLoadingLogic.TV_TEXT_MIN_CQ);
        assertEquals(24f, PlayLoadingLogic.TV_TEXT_MIN_CQ * 19.2f, 0.01f);
    }
}
