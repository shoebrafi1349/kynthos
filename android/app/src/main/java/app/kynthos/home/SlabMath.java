package app.kynthos.home;

/**
 * The glass focus slab's movement (round 19, screen 1), as plain maths so it is unit tested. The slab
 * travels from where it is to where the focused tile is over 150 ms, ease-out. The target is read live
 * every frame, so pressing again mid-move simply starts the next move from the current spot (the
 * "interruptible" rule of the design system), and a row that scrolls under it never leaves it behind.
 */
final class SlabMath {
    private SlabMath() {}

    /** Ease-out (cubic): quick at first, settling at the end. 0 to 1 in, 0 to 1 out. */
    static float ease(float t) {
        float c = Math.max(0f, Math.min(1f, t));
        float r = 1f - c;
        return 1f - r * r * r;
    }

    static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }

    /** Progress of a move that started {@code startedMs} ago and lasts {@code durationMs}, 0 to 1. */
    static float progress(long startedMs, long nowMs, long durationMs) {
        if (durationMs <= 0) return 1f;
        return Math.max(0f, Math.min(1f, (nowMs - startedMs) / (float) durationMs));
    }

    /** The rect (left, top, right, bottom) between two rects at progress {@code t} (already eased by the caller or not). */
    static float[] between(float[] from, float[] to, float t) {
        float[] out = new float[4];
        for (int i = 0; i < 4; i++) out[i] = lerp(from[i], to[i], t);
        return out;
    }

    /** The slab sits this far outside the tile (cq), the mock-up's -0.5 inset. */
    static final float OUTSET_CQ = 0.5f;
}
