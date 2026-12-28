package app.kynthos.home;

import java.util.Locale;

/**
 * Pure logic and constants for the play loading screen (round 47 layout A).
 * Manages the status text by state and elapsed time, the 8-second slow rule,
 * sweep line behavior, and badge formatting.
 */
public final class PlayLoadingLogic {
    public static final String STATUS_CONNECTING = "Connecting to your PC";
    public static final String STATUS_STARTING_GAME = "Starting the game";
    public static final String STATUS_WAKING = "Waking your PC";
    public static final String STATUS_SLOW = "Still working...";

    public static final String STATUS_NO_ANSWER = "Your PC did not answer";
    public static final String STATUS_NO_WAKE = "Your PC did not wake up";
    public static final String HINT_NO_ANSWER =
            "Check that it is on and awake and that you are on the same Wi-Fi or Tailscale. Tap Cancel to go back and try again.";

    public static final long SLOW_THRESHOLD_MS = 8000L;
    /** Connecting with no answer for this long: say so instead of "Still working..." for ever (host wedged, 2026-11-28). */
    public static final long GIVE_UP_MS = 30_000L;
    /** Waking a PC can take a while: give it longer before saying it did not wake. */
    public static final long WAKE_GIVE_UP_MS = 90_000L;
    public static final long SWEEP_DURATION_MS = 1700L;
    public static final long BREATHE_DURATION_MS = 3200L;
    public static final long READY_DURATION_MS = 800L; // 700 to 900 ms

    public static final float LOGO_BREATHE_SCALE = 1.035f;
    public static final float READY_SCALE = 1.06f;
    public static final float TV_TEXT_MIN_CQ = 1.25f;

    // Sizing tokens in percent of screen width (cqw)
    public static final float TV_LOGO_MAX_W_CQ = 46f;
    public static final float TV_LOGO_MAX_H_CQ = 24f;
    public static final float PHONE_LOGO_MAX_W_CQ = 34f;
    public static final float PHONE_LOGO_MAX_H_CQ = 18f;

    public static final float TV_SWEEP_W_CQ = 22f;
    public static final float PHONE_SWEEP_W_CQ = 20f;
    public static final float SWEEP_H_CQ = 0.32f;

    public static final float TV_STATUS_TEXT_CQ = 1.7f;
    public static final float PHONE_STATUS_TEXT_CQ = 2.2f;

    public enum State {
        CONNECTING,
        STARTING_GAME,
        WAKING
    }

    private PlayLoadingLogic() {}

    public static boolean isSlow(long elapsedMs) {
        return elapsedMs >= SLOW_THRESHOLD_MS;
    }

    public static String primaryStatus(State state) {
        if (state == State.WAKING) {
            return STATUS_WAKING;
        }
        if (state == State.STARTING_GAME) {
            return STATUS_STARTING_GAME;
        }
        return STATUS_CONNECTING;
    }

    /** True when the PC never answered (connecting) or never woke (waking) in time. Starting the game never gives up. */
    public static boolean isGivenUp(State state, long elapsedMs) {
        if (state == State.WAKING) {
            return elapsedMs >= WAKE_GIVE_UP_MS;
        }
        return state == State.CONNECTING && elapsedMs >= GIVE_UP_MS;
    }

    /** A line under the status once given up, else null. */
    public static String hint(State state, long elapsedMs) {
        return isGivenUp(state, elapsedMs) ? HINT_NO_ANSWER : null;
    }

    public static String statusLine(State state, long elapsedMs) {
        if (state == State.WAKING) {
            return isGivenUp(state, elapsedMs) ? STATUS_NO_WAKE : STATUS_WAKING;
        }
        if (isGivenUp(state, elapsedMs)) {
            return STATUS_NO_ANSWER;
        }
        if (isSlow(elapsedMs)) {
            return STATUS_SLOW;
        }
        return primaryStatus(state);
    }

    public static String technicalStage(long elapsedMs, String stage) {
        if (isSlow(elapsedMs) && stage != null && !stage.isEmpty()) {
            return stage;
        }
        return null;
    }

    public static boolean isSweepPulse(State state) {
        return state == State.WAKING;
    }

    public static State stateForStage(String stage, boolean isWaking) {
        if (isWaking) {
            return State.WAKING;
        }
        if (stage == null || stage.isEmpty()) {
            return State.CONNECTING;
        }
        String s = stage.toLowerCase(Locale.US);
        if (s.contains("control") || s.contains("video") || s.contains("audio")
                || s.contains("input") || s.contains("starting app")
                || s.contains("launch") || s.contains("game")) {
            return State.STARTING_GAME;
        }
        return State.CONNECTING;
    }

    public static String formatQualityBadge(String pcName, int height, int fps) {
        String name = (pcName != null && !pcName.isEmpty()) ? pcName : "PC";
        return name + " \u00B7 " + height + "p " + fps + " fps";
    }

    public static String formatQualityBadge(String pcName, String quality) {
        String name = (pcName != null && !pcName.isEmpty()) ? pcName : "PC";
        return name + " \u00B7 " + (quality != null ? quality : "1080p 60 fps");
    }
}
