package app.kynthos.home;

/**
 * The TV Look settings, Comfort section (round-14 screen 7): the plain rules
 * behind "Protect the screen", "Reduce motion" and "Safe margins", kept free
 * of Android so they can be tested. ComfortController applies them.
 */
final class KynthosComfort {
    private KynthosComfort() {
    }

    /** How often the still parts of the home screen move a little. */
    static final long SHIFT_EVERY_MS = 3L * 60 * 1000;
    /** No key press for this long and the still parts dim. */
    static final long IDLE_DIM_AFTER_MS = 45L * 1000;
    /** How bright the still parts are when dimmed. */
    static final float DIMMED_ALPHA = 0.4f;

    /**
     * The shift cycle, in px. Each step moves 2 to 4 px along X and Y (the
     * first is rest), and the last steps walk back, so the picture never
     * drifts away from its place.
     */
    private static final int[][] SHIFT_CYCLE = {
            {0, 0}, {2, 3}, {4, 2}, {3, 4}, {-2, 3}, {-4, 2}, {-3, -3}, {2, -4}, {4, -2}, {-2, -3},
    };

    /** The X and Y offset in px for the given step; any step number, it wraps round. */
    static int[] shiftFor(int step) {
        int[] s = SHIFT_CYCLE[Math.floorMod(step, SHIFT_CYCLE.length)];
        return new int[]{s[0], s[1]};
    }

    /** How many steps the cycle has before it starts again. */
    static int shiftSteps() {
        return SHIFT_CYCLE.length;
    }

    /** Which shift step it is after the screen has been up for elapsedMs. */
    static int shiftStepAt(long elapsedMs) {
        return (int) Math.max(0, elapsedMs / SHIFT_EVERY_MS);
    }

    /** True when the still parts should be dimmed: no key for the idle time, and protection is on. */
    static boolean shouldDim(boolean protect, long lastKeyMs, long nowMs) {
        return protect && nowMs - lastKeyMs >= IDLE_DIM_AFTER_MS;
    }

    /** How long until the dim check is due again (at least a little, so it never spins). */
    static long dimCheckDelay(long lastKeyMs, long nowMs) {
        long left = IDLE_DIM_AFTER_MS - (nowMs - lastKeyMs);
        return Math.max(250L, left);
    }

    /** The alpha the still parts should have right now. */
    static float stillAlpha(boolean protect, long lastKeyMs, long nowMs) {
        return shouldDim(protect, lastKeyMs, nowMs) ? DIMMED_ALPHA : 1f;
    }

    /**
     * Reduce motion is on when asked for, or when the TV's own animation
     * scale is 0 (Developer options, "Animator duration scale: off").
     */
    static boolean reduceMotion(boolean chosen, float animatorScale) {
        return chosen || animatorScale == 0f;
    }

    /** How long a focus or row change fades when motion is reduced. */
    static final long QUICK_FADE_MS = 120;

    /** Interactive things stay this far in from the screen edges, as a share of the screen. */
    static final float SAFE_INTERACTIVE = 0.04f;
    /** Text stays this far in. */
    static final float SAFE_TEXT = 0.05f;

    /**
     * Edge gaps in px for the status line and the button hints: {left, top,
     * right, bottom}. Interactive things need 4 percent of the width and of
     * the height, text 5 percent; the larger of the two applies to a block
     * that holds both. With the switch off, or when the block already sits
     * inside the margin, the gap it has is returned unchanged (a no-op).
     */
    static int[] edgeGaps(boolean safe, int screenW, int screenH, boolean hasText, int[] current) {
        if (!safe) return new int[]{current[0], current[1], current[2], current[3]};
        float share = hasText ? SAFE_TEXT : SAFE_INTERACTIVE;
        int x = Math.round(screenW * share);
        int y = Math.round(screenH * share);
        return new int[]{
                Math.max(current[0], x), Math.max(current[1], y),
                Math.max(current[2], x), Math.max(current[3], y),
        };
    }
}
