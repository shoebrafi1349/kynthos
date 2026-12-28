package app.kynthos.home;

/**
 * The TV's own remote protocol has no "set the volume to 30", only up and down. This counts the presses that take the
 * TV from the level it last reported to the one the slider asks for, one at a time, and checks the result against the
 * TV's next report. Pure, so it is unit tested; OnlyTvRemoteScreen sends the keys.
 */
final class TvVolumeSteps {
    enum Step { UP, DOWN, NONE }

    /** A TV that steps by more than one, or at its guard, must not be chased for ever. */
    private static final int MAX_CORRECTIONS = 2;

    private int level = -1;
    private int target = -1;
    private int corrections;

    /** True while the slider's level is still on its way. */
    boolean busy() {
        return target >= 0;
    }

    /** The slider asks for {@code wanted}; {@code reported} is the TV's last known level. */
    void aim(int wanted, int reported) {
        if (target < 0) level = reported;
        target = Math.max(0, wanted);
        corrections = 0;
    }

    /** The next key to send, or NONE when the count says the TV is there. */
    Step next() {
        if (target < 0 || level < 0 || level == target) return Step.NONE;
        boolean up = level < target;
        level += up ? 1 : -1;
        return up ? Step.UP : Step.DOWN;
    }

    /** What the TV says once the keys are through. True: it is off by some, send more; false: finished. */
    boolean correct(int reported) {
        if (target < 0) return false;
        if (reported < 0 || reported == target || corrections >= MAX_CORRECTIONS) {
            stop();
            return false;
        }
        corrections++;
        level = reported;
        return true;
    }

    /** The TV could not be reached, or the page closed. */
    void stop() {
        target = -1;
        level = -1;
    }
}
