package app.kynthos.home;

/**
 * Tells when a touch on a stick is the second tap of a double tap, which presses the stick in
 * (L3 or R3), like the original on-screen controller. The first touch has to be a quick tap that
 * hardly moved; the second has to land soon after it, close to it. Nothing here touches Android, so
 * it is plain to test. One detector per stick.
 */
final class StickClick {
    /** The second touch must start within this long of the first tap lifting. */
    static final long DOUBLE_TAP_MS = 300;
    /** A touch longer than this, or one that wandered, was a push and not a tap. */
    static final long TAP_MAX_MS = 220;

    private long downAt = -1;
    private float downX;
    private float downY;
    private boolean moved;
    private boolean wasSecond;
    private long tappedAt = -1;
    private float tappedX;
    private float tappedY;

    /**
     * A finger came down. True when this is the second tap of a double tap, within {@code slopPx}
     * of where the first one was.
     */
    boolean onDown(long nowMs, float x, float y, float slopPx) {
        boolean second = tappedAt >= 0 && nowMs - tappedAt <= DOUBLE_TAP_MS
                && distance(x, y, tappedX, tappedY) <= slopPx;
        tappedAt = -1;
        downAt = nowMs;
        downX = x;
        downY = y;
        moved = false;
        wasSecond = second;
        return second;
    }

    /** The finger moved; a tap that slid more than {@code slopPx} is a push, not a tap. */
    void onMove(float x, float y, float slopPx) {
        if (downAt >= 0 && distance(x, y, downX, downY) > slopPx) moved = true;
    }

    /** The finger lifted. A quick, still touch is remembered as a first tap. */
    void onUp(long nowMs) {
        if (downAt >= 0 && !wasSecond && !moved && nowMs - downAt <= TAP_MAX_MS) {
            tappedAt = nowMs;
            tappedX = downX;
            tappedY = downY;
        } else {
            tappedAt = -1;
        }
        downAt = -1;
    }

    /** Forget a half-made double tap, such as when the controls hide. */
    void reset() {
        downAt = -1;
        tappedAt = -1;
        moved = false;
    }

    private static float distance(float ax, float ay, float bx, float by) {
        float dx = ax - bx;
        float dy = ay - by;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }
}
