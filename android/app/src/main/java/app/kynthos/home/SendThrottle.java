package app.kynthos.home;

/**
 * At most {@code perSecond} sends a second (the Wall Studio's live preview sends about 5). Time is passed in so the
 * rule is tested. {@link #waitMs} says how long to hold a send back: 0 means send now, and {@link #sent} records it.
 */
final class SendThrottle {
    private final long gapMs;
    private long lastAt = Long.MIN_VALUE / 2;

    SendThrottle(int perSecond) {
        this.gapMs = Math.max(1, 1000L / Math.max(1, perSecond));
    }

    long waitMs(long nowMs) {
        return Math.max(0L, lastAt + gapMs - nowMs);
    }

    void sent(long nowMs) {
        lastAt = nowMs;
    }
}
