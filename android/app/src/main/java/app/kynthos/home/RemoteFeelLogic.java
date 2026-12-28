package app.kynthos.home;

/** The numbers behind the remote's feel (round 62): pure, so a test can hold them. */
final class RemoteFeelLogic {
    static final int HOLD_MS = 500;
    static final int REPEAT_FIRST_MS = 420;
    static final int REPEAT_MS = 140;
    /** Finger travel that makes one swipe step (dp). */
    static final int SWIPE_STEP_DP = 34;
    /** The OK thumbstick: nothing happens inside the dead zone; full pull is at MAX (dp). */
    static final int STICK_DEAD_DP = 14;
    static final int STICK_MAX_DP = 46;
    static final float LIGHT_GAIN = 1f;
    static final float STRONG_GAIN = 1.6f;

    private RemoteFeelLogic() {}

    /** True when a volume key would change nothing: up at the maximum, down at zero. Unknown volume is never a limit. */
    static boolean volumeAtLimit(boolean up, int[] volume) {
        if (volume == null || volume.length < 2 || volume[1] <= 0) return false;
        return up ? volume[0] >= volume[1] : volume[0] <= 0;
    }

    /** Delay between thumbstick steps: faster the further the thumb is pulled. */
    static int stickRepeatMs(float pull) {
        if (pull > 0.8f) return 110;
        if (pull > 0.5f) return 200;
        return 320;
    }

    /** How far the thumb is pulled, 0 to 1. */
    static float pull(float dxPx, float dyPx, float maxPx) {
        return Math.min(1f, (float) Math.hypot(dxPx, dyPx) / maxPx);
    }

    /** True once the finger has left the dead zone. */
    static boolean outsideDeadZone(float dxPx, float dyPx, float deadPx) {
        return Math.hypot(dxPx, dyPx) >= deadPx;
    }

    /** The D-pad direction of a drag, or null for none (a tie goes to the vertical axis). */
    static TvRemote.Key direction(float dx, float dy) {
        if (dx == 0 && dy == 0) return null;
        if (Math.abs(dx) > Math.abs(dy)) return dx > 0 ? TvRemote.Key.RIGHT : TvRemote.Key.LEFT;
        return dy > 0 ? TvRemote.Key.DOWN : TvRemote.Key.UP;
    }

    /** Strength multiplier for the chosen level; 0 means off. */
    static float gain(String level) {
        if (RemoteFeel.LEVEL_OFF.equals(level)) return 0f;
        return RemoteFeel.LEVEL_STRONG.equals(level) ? STRONG_GAIN : LIGHT_GAIN;
    }

    /** Scale for a vibration primitive, kept inside what the motor accepts. */
    static float scale(float base, float gain) {
        return Math.max(0f, Math.min(1f, base * gain));
    }
}
