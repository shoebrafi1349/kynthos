package app.kynthos.home;

/**
 * The timing of the hold-Home ring (round 26): nothing shows for a normal tap, the ring starts
 * after a short delay and fills until the long-press threshold, where the homes switch. Pure maths
 * on how long Home has been held, so it is tested without a device.
 */
final class HoldHomeLogic {
    /** How long Home must be held before the homes switch. */
    static final long LONG_PRESS_MS = 500;
    /** A tap shorter than this shows no ring at all. */
    static final long SHOW_DELAY_MS = 150;
    /** How often the ring redraws while it fills. */
    static final long TICK_MS = 33;

    private HoldHomeLogic() {}

    /** True once the hold has lasted long enough to switch homes. */
    static boolean reachedThreshold(long heldMs) {
        return heldMs >= LONG_PRESS_MS;
    }

    /** True while the ring should be on screen: past the delay and before the switch. */
    static boolean shouldShow(long heldMs) {
        return heldMs >= SHOW_DELAY_MS && heldMs < LONG_PRESS_MS;
    }

    /** How full the ring is, 0 at the delay and 1 at the threshold. */
    static float progress(long heldMs) {
        if (heldMs <= SHOW_DELAY_MS) return 0f;
        if (heldMs >= LONG_PRESS_MS) return 1f;
        return (float) (heldMs - SHOW_DELAY_MS) / (float) (LONG_PRESS_MS - SHOW_DELAY_MS);
    }

    /** Milliseconds until the next look at a hold that has lasted heldMs; never past the threshold. */
    static long nextTickDelay(long heldMs) {
        if (heldMs < SHOW_DELAY_MS) return SHOW_DELAY_MS - heldMs;
        return Math.max(1, Math.min(TICK_MS, LONG_PRESS_MS - heldMs));
    }
}
