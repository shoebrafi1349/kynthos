package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;

import org.junit.Test;

public class PadModeTest {
    // ---- orientation

    @Test
    public void aControllerConnectingTurnsTheScreenSideways() {
        assertEquals(PadMode.Orientation.FORCE_LANDSCAPE, PadMode.decide(false, false, true, false));
    }

    @Test
    public void aSecondControllerChangesNothing() {
        assertEquals(PadMode.Orientation.KEEP, PadMode.decide(false, false, true, true));
    }

    @Test
    public void theLastControllerGoingRestoresTheEarlierSetting() {
        assertEquals(PadMode.Orientation.RESTORE, PadMode.decide(false, false, false, true));
    }

    @Test
    public void noControllerAndNothingForcedLeavesTheScreenAlone() {
        assertEquals(PadMode.Orientation.KEEP, PadMode.decide(false, false, false, false));
    }

    @Test
    public void onlyTvNeverRotatesEvenWithAController() {
        assertEquals(PadMode.Orientation.KEEP, PadMode.decide(true, false, true, false));
    }

    @Test
    public void onlyTvSwitchedOnWhileSidewaysGivesTheScreenBack() {
        assertEquals(PadMode.Orientation.RESTORE, PadMode.decide(true, false, true, true));
    }

    @Test
    public void aTvDeviceNeverRotates() {
        assertEquals(PadMode.Orientation.KEEP, PadMode.decide(false, true, true, false));
    }

    @Test
    public void aDisconnectCountsOnlyAfterTheGrace() {
        assertFalse(PadMode.disconnectSettled(1_000 + PadMode.DISCONNECT_GRACE_MS - 1, 1_000));
        assertTrue(PadMode.disconnectSettled(1_000 + PadMode.DISCONNECT_GRACE_MS, 1_000));
    }

    // ---- controller launcher mode

    @Test
    public void controllerLauncherRequiresConnectedAndSideways() {
        assertTrue(PadMode.isControllerMode(true, true, false, false));
        assertFalse(PadMode.isControllerMode(false, true, false, false));
        assertFalse(PadMode.isControllerMode(true, false, false, false));
    }

    @Test
    public void controllerLauncherNeverInOnlyTvOrOnTv() {
        assertFalse(PadMode.isControllerMode(true, true, true, false));
        assertFalse(PadMode.isControllerMode(true, true, false, true));
    }

    // ---- launcher key actions

    @Test
    public void aPlaysNowWhenPcIsAwake() {
        assertEquals(PadMode.Action.PLAY_NOW, PadMode.actionFor(KeyEvent.KEYCODE_BUTTON_A, true));
    }

    @Test
    public void aWakesPcWhenPcIsOff() {
        assertEquals(PadMode.Action.WAKE_PC, PadMode.actionFor(KeyEvent.KEYCODE_BUTTON_A, false));
    }

    @Test
    public void bLeavesControllerMode() {
        assertEquals(PadMode.Action.LEAVE, PadMode.actionFor(KeyEvent.KEYCODE_BUTTON_B, true));
        assertEquals(PadMode.Action.LEAVE, PadMode.actionFor(KeyEvent.KEYCODE_BUTTON_B, false));
    }

    @Test
    public void dpadLeftAndRightMoveBetweenGames() {
        assertEquals(PadMode.Action.PREV_GAME, PadMode.actionFor(KeyEvent.KEYCODE_DPAD_LEFT, true));
        assertEquals(PadMode.Action.NEXT_GAME, PadMode.actionFor(KeyEvent.KEYCODE_DPAD_RIGHT, true));
    }

    @Test
    public void bumpersDoNotSwitchTabsInLauncher() {
        assertEquals(PadMode.Action.NONE, PadMode.actionFor(KeyEvent.KEYCODE_BUTTON_L1, true));
        assertEquals(PadMode.Action.NONE, PadMode.actionFor(KeyEvent.KEYCODE_BUTTON_R1, true));
    }

    // ---- edge states and messages

    @Test
    public void connectedToastIncludesControllerName() {
        assertEquals("Controller connected: Xbox Wireless Controller",
                PadMode.connectedMessage("Xbox Wireless Controller"));
        assertEquals("Controller connected", PadMode.connectedMessage(null));
        assertEquals("Controller connected", PadMode.connectedMessage("  "));
    }

    @Test
    public void disconnectedToastIsShort() {
        assertEquals("Controller disconnected", PadMode.DISCONNECTED_MESSAGE);
    }

    @Test
    public void pcOffMessagePromptsAOrB() {
        assertEquals("PC is off, press A to wake it, B to leave", PadMode.PC_OFF_MESSAGE);
    }

    @Test
    public void noMessageUsesAnEmDash() {
        char emDash = 0x2014;
        assertFalse(PadMode.DISCONNECTED_MESSAGE.contains(String.valueOf(emDash)));
        assertFalse(PadMode.PC_OFF_MESSAGE.contains(String.valueOf(emDash)));
        assertFalse(PadMode.HINT_PLAY.contains(String.valueOf(emDash)));
        assertFalse(PadMode.HINT_LEAVE.contains(String.valueOf(emDash)));
        assertFalse(PadMode.HINT_WAKE.contains(String.valueOf(emDash)));
        assertFalse(PadMode.connectedMessage("Xbox").contains(String.valueOf(emDash)));
    }

    // ---- proportions and text minimum

    @Test
    public void focusedCoverIsLandscape() {
        assertEquals(34.0f, PadMode.FOCUSED_WIDTH_CQW, 0.01f);
        assertTrue(PadMode.FOCUSED_HEIGHT_CQW < PadMode.FOCUSED_WIDTH_CQW);
    }

    @Test
    public void neighborSquaresFallOffInSize() {
        assertTrue(PadMode.SQR_1_WIDTH_CQW > PadMode.SQR_2_WIDTH_CQW);
        assertTrue(PadMode.SQR_2_WIDTH_CQW > PadMode.SQR_3_WIDTH_CQW);
        assertTrue(PadMode.SQR_1_OPACITY > PadMode.SQR_2_OPACITY);
        assertTrue(PadMode.SQR_2_OPACITY > PadMode.SQR_3_OPACITY);
    }

    @Test
    public void textSizesMeetMinimumProportion() {
        assertTrue(PadMode.TEXT_SIZE_CQW >= PadMode.MIN_TEXT_PERCENT);
        float minSp = PadMode.minimumTextSp(2316f, 2.0f);
        assertTrue(minSp >= 14.0f);
    }

    @Test
    public void playStationPadsGetTheirOwnShapes() {
        assertEquals("✕", PadMode.glyph("A", true));
        assertEquals("○", PadMode.glyph("B", true));
        assertEquals("□", PadMode.glyph("X", true));
        assertEquals("△", PadMode.glyph("Y", true));
        assertEquals("A", PadMode.glyph("A", false));
    }

    @Test
    public void libraryColumnsInPortraitMode() {
        assertEquals(3, PadMode.libraryColumns(412));
        assertEquals(5, PadMode.libraryColumns(600));
    }

    @Test
    public void pauseActionFollowsTheDownloadState() {
        assertEquals("pause", PadMode.pauseActionFor("active"));
        assertEquals("pause", PadMode.pauseActionFor("queued"));
        assertEquals("resume", PadMode.pauseActionFor("paused"));
        assertEquals("retry", PadMode.pauseActionFor("failed"));
        assertEquals("retry", PadMode.pauseActionFor("attention"));
        assertEquals(null, PadMode.pauseActionFor("installing"));
        assertEquals(null, PadMode.pauseActionFor("complete"));
    }
}
