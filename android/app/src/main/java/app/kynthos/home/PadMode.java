package app.kynthos.home;

import android.view.KeyEvent;

/**
 * The rules of controller mode on the phone (round-43 frame b5), kept apart
 * from Android views so they can be tested: orientation rules, controller actions
 * in the game launcher, sizing proportions for the carousel, and edge-state messages.
 */
final class PadMode {
    private PadMode() {}

    /** What a controller button asks the launcher to do. */
    enum Action { NONE, PLAY_NOW, WAKE_PC, LEAVE, PREV_GAME, NEXT_GAME }

    /** What to do with the screen's orientation. */
    enum Orientation { FORCE_LANDSCAPE, RESTORE, KEEP }

    /** A Bluetooth pad that sleeps and wakes must not flip the screen: a disconnect counts after this long. */
    static final long DISCONNECT_GRACE_MS = 4000;

    /** Edge-state messages (no em dashes). */
    static final String DISCONNECTED_MESSAGE = "Controller disconnected";
    static final String PC_OFF_MESSAGE = "PC is off, press A to wake it, B to leave";
    static final String HINT_PLAY = "Play";
    static final String HINT_LEAVE = "Leave";
    static final String HINT_WAKE = "Wake PC";

    /** Round-43 Frame B5 proportions (100cqw = phone width sideways, 2316 x 1080). */
    static final float LOGO_TOP_CQW = 3.0f;
    static final float LOGO_MAX_HEIGHT_CQW = 8.0f;
    static final float ROW_TOP_CQW = 14.0f;
    static final float ROW_GAP_CQW = 1.6f;
    static final float FOCUSED_WIDTH_CQW = 34.0f;
    static final float FOCUSED_ASPECT = 430f / 920f;
    static final float FOCUSED_HEIGHT_CQW = FOCUSED_WIDTH_CQW * FOCUSED_ASPECT;
    static final float SQR_1_WIDTH_CQW = 11.4f;
    static final float SQR_1_OPACITY = 0.8f;
    static final float SQR_2_WIDTH_CQW = 9.4f;
    static final float SQR_2_OPACITY = 0.6f;
    static final float SQR_3_WIDTH_CQW = 7.4f;
    static final float SQR_3_OPACITY = 0.4f;
    static final float META_TOP_CQW = 34.6f;
    static final float HINTS_TOP_CQW = 39.6f;
    static final float TEXT_SIZE_CQW = 2.1f;
    static final float MIN_TEXT_PERCENT = 1.25f;

    // Kept for backward compatibility
    static final int PAD_WIDE_COLUMNS = 2;
    private static final int TABLET_WIDTH_DP = 600;

    /**
     * Whether controller launcher mode applies: only with a controller connected, the phone
     * sideways, not in Only TV mode and not on a TV.
     */
    static boolean isControllerMode(boolean controller, boolean landscape, boolean onlyTv, boolean tvDevice) {
        return controller && landscape && !onlyTv && !tvDevice;
    }

    /** Toast text when a controller connects. */
    static String connectedMessage(String padName) {
        if (padName == null || padName.trim().isEmpty()) {
            return "Controller connected";
        }
        return "Controller connected: " + padName.trim();
    }

    /**
     * Landscape while a controller is connected; the earlier setting back when the last one goes. Never
     * in Only TV, and never on a TV. forced is true while this rule is the one holding the screen sideways.
     */
    static Orientation decide(boolean onlyTv, boolean tvDevice, boolean controller, boolean forced) {
        if (onlyTv || tvDevice) return forced ? Orientation.RESTORE : Orientation.KEEP;
        if (controller) return forced ? Orientation.KEEP : Orientation.FORCE_LANDSCAPE;
        return forced ? Orientation.RESTORE : Orientation.KEEP;
    }

    /** True once the last controller has been gone long enough to count as unplugged. */
    static boolean disconnectSettled(long nowMs, long goneSinceMs) {
        return nowMs - goneSinceMs >= DISCONNECT_GRACE_MS;
    }

    /** Library columns in normal mode: 5 on wide tablet screens, 3 on standard phone portrait. */
    static int libraryColumns(int screenWidthDp) {
        return screenWidthDp >= TABLET_WIDTH_DP ? 5 : 3;
    }

    /**
     * What a key does in the controller launcher:
     * Left/Right moves between games, A plays (or wakes if PC is off), B leaves.
     */
    static Action actionFor(int keyCode, boolean pcAwake) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
                return pcAwake ? Action.PLAY_NOW : Action.WAKE_PC;
            case KeyEvent.KEYCODE_BUTTON_B:
                return Action.LEAVE;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return Action.PREV_GAME;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return Action.NEXT_GAME;
            default:
                return Action.NONE;
        }
    }

    /** What X does to a download in this state (kept for DownloadsScreen). */
    static String pauseActionFor(String state) {
        if ("installing".equals(state) || "complete".equals(state) || "removed".equals(state)) return null;
        if ("failed".equals(state) || "retrying".equals(state) || "attention".equals(state)) return "retry";
        return "paused".equals(state) ? "resume" : "pause";
    }

    /** Converts cqw value to pixels given total screen width. */
    static int cqwToPx(float screenWidth, float cqw) {
        return Math.round(screenWidth * (cqw / 100f));
    }

    /** Ensures text size meets the minimum percentage requirement (at least 1.25% of screen width). */
    static float minimumTextSp(float screenWidth, float density) {
        float minPx = screenWidth * (MIN_TEXT_PERCENT / 100f);
        return density > 0 ? minPx / density : minPx;
    }

    /** A button's name on this kind of pad: Xbox letters, or the PlayStation shapes for A, B, X and Y. */
    static String glyph(String button, boolean playStation) {
        if (!playStation) return button;
        switch (button) {
            case "A": return "✕";
            case "B": return "○";
            case "X": return "□";
            case "Y": return "△";
            case "Start": return "Options";
            case "LB RB": return "L1 R1";
            default: return button;
        }
    }
}
