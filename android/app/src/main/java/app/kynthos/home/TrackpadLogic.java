package app.kynthos.home;

/**
 * Pure logic for the phone remote's trackpad (round-41 frame b), kept apart from
 * Android views so it can be thoroughly unit tested: gesture classification (tap,
 * two-finger tap, swipe directions, swipe speed scaling, scroll strip hit testing,
 * scroll steps) and sizing conversions.
 */
final class TrackpadLogic {
    private TrackpadLogic() {}

    enum Direction { UP, DOWN, LEFT, RIGHT }

    /** Scroll strip width as a proportion of trackpad width (8cqw of 100cqw phone width). */
    static final float SCROLL_STRIP_CQW = 8.0f;
    /** Minimum text proportion of screen width (1.25%). */
    static final float MIN_TEXT_PERCENT = 1.25f;

    /**
     * True if the touch X coordinate falls within the right scroll strip.
     * @param x Touch X within trackpad
     * @param padWidth Total width of trackpad
     * @param stripWidthPx Width of the right scroll strip in pixels
     */
    static boolean isScrollStrip(float x, float padWidth, float stripWidthPx) {
        if (padWidth <= 0 || stripWidthPx <= 0) return false;
        return x >= (padWidth - stripWidthPx);
    }

    /**
     * Determines the primary direction of a swipe from delta X and delta Y.
     */
    static Direction swipeDirection(float dx, float dy) {
        if (Math.abs(dx) >= Math.abs(dy)) {
            return dx >= 0 ? Direction.RIGHT : Direction.LEFT;
        } else {
            return dy >= 0 ? Direction.DOWN : Direction.UP;
        }
    }

    /**
     * Calculates the number of focus steps for a swipe.
     * Longer/faster swipes produce more steps (1, 2, or 3).
     */
    static int swipeSteps(float distancePx, float velocityPxPerSec, float padWidthPx) {
        if (distancePx <= 0 || padWidthPx <= 0) return 1;
        float ratio = distancePx / padWidthPx;
        if (ratio >= 0.55f || velocityPxPerSec >= 2200f) {
            return 3;
        }
        if (ratio >= 0.30f || velocityPxPerSec >= 1100f) {
            return 2;
        }
        return 1;
    }

    /**
     * Checks if a touch was a tap (moved less than slop within timeout).
     */
    static boolean isTap(float distancePx, long durationMs, float slopPx, long tapTimeoutMs) {
        return distancePx <= slopPx && durationMs <= tapTimeoutMs;
    }

    /**
     * Checks if a gesture was a two-finger tap (two pointers released quickly).
     */
    static boolean isTwoFingerTap(int pointerCount, long durationMs, long tapTimeoutMs) {
        return pointerCount == 2 && durationMs <= tapTimeoutMs;
    }

    /**
     * Computes the number of scroll steps for a slide on the scroll strip.
     * @param cumDy Cumulative vertical distance moved since last step
     * @param stepThreshold Distance in pixels required for one scroll step
     * @return Positive steps for scrolling down, negative steps for scrolling up
     */
    static int scrollSteps(float cumDy, float stepThreshold) {
        if (stepThreshold <= 0) return 0;
        return (int) (cumDy / stepThreshold);
    }

    /** Converts cqw (percentage of 1080p screen width) to pixels. */
    static int cqwToPx(float screenWidth, float cqw) {
        return Math.round(screenWidth * (cqw / 100f));
    }

    /** Ensures text size meets the minimum percentage requirement (at least 1.25% of screen width). */
    static float minimumTextSp(float screenWidth, float density) {
        float minPx = screenWidth * (MIN_TEXT_PERCENT / 100f);
        return density > 0 ? minPx / density : minPx;
    }
}
