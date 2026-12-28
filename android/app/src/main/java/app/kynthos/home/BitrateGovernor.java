package app.kynthos.home;

/**
 * Decides the bitrate of a running stream, once a second, from what the link does. When a stream sends more
 * than the link carries, the extra data queues up: the round trip climbs from about 40 ms to over a second, and
 * the PC ends the stream after about 5 s without an answer (measured 2026-12-21). So the round trip is the main
 * signal, before any frame is lost.
 *
 * <p>Down fast, to just under what really arrives. Up again as soon as the link is clear: quickly to the edge of the
 * rate that was too much, then in steps that grow with every one that works, so a link that got better is used within
 * half a minute, and one that did not is only tested gently.
 *
 * <p>All rates are what the stream asks for on the wire (video, error correction and sound), the same unit as
 * {@link StreamPlan.Step#kbps}. {@link #encoderKbps} turns one into what the PC's encoder is told.
 * Pure logic, no Android types.
 */
public final class BitrateGovernor {
    /** Never asks for less than this, unless the stream's own cap is lower. */
    static final int FLOOR_KBPS = 800;
    /** The round trip may rise this much over its best before it counts as a queue. */
    static final int QUEUE_MS = 80;
    static final int SEVERE_QUEUE_MS = 300;
    /** Below this rise the link has room. */
    static final int CLEAR_MS = 40;
    static final float LOSS_PERCENT = 3f;
    static final float SEVERE_LOSS_PERCENT = 12f;
    static final float CLEAR_LOSS_PERCENT = 1f;
    /** No picture for this long is a stall. The host sends about 10 pictures a second even on a still screen. */
    static final long STALL_MS = 1_500;
    /** After a cut the queue needs time to drain before the numbers mean anything. */
    static final long HOLD_MS = 3_000;
    /** Seconds without trouble before each step up. */
    static final int CLEAR_SECONDS = 2;
    static final int PROBE_SECONDS = 3;
    /** A link that keeps refusing more is asked at most this seldom. */
    static final int MAX_PROBE_SECONDS = 12;
    /**
     * The measured round trip is a slow average: after a 3 s queue it needs about 15 s to look normal again. A steady
     * fall over this many seconds already means that nothing is queued behind it.
     */
    private static final int FALLING_SECONDS = 3;
    private static final float FAST_GROW = 1.5f;
    private static final float FIRST_PROBE = 1.1f;
    /** The best round trip is looked for in this many recent seconds, so a new route is learned. */
    private static final int BASE_WINDOW = 60;
    /** A link that starts with a full queue must not make that queue look normal. */
    private static final int BASE_MAX_MS = 250;

    /** One slow second says little about a link; this many in a row do. */
    private static final int MEASURE_SECONDS = 2;
    /** Loss without a queue lowers the rate only when it lasts: one lost frame at 30 fps is already 3 %. */
    private static final int LOSSY_SECONDS = 2;
    /**
     * A round trip that stays this even at the lowest rate, below {@link #FAR_MAX_MS} and without loss, is the way to the
     * PC and not a queue. (A full link of that kind loses frames, or holds seconds of data.)
     */
    private static final int FAR_SECONDS = 8;
    private static final int FAR_MAX_MS = 1_000;
    private static final float FAR_EVEN = 0.15f;

    private final int capKbps;
    private final int floorKbps;
    private final int[] rtts = new int[BASE_WINDOW];
    private int rttCount;
    private int lastRttMs;
    private int fallingSeconds;
    private int slowSeconds;
    private int slowBestKbps;
    private int lossySeconds;
    private int farSeconds;
    private int farRttMs;
    private int baseLimitMs = BASE_MAX_MS;
    private int targetKbps;
    /** The rate that was too much, or 0. */
    private int limitKbps;
    /** What came through the last time the link was full, or 0. */
    private int measuredKbps;
    private long measuredAt;
    private long holdUntil;
    private boolean lastCutWasMild;
    private int clearSeconds;
    private int probeSeconds = PROBE_SECONDS;
    private float probeGrow = FIRST_PROBE;
    private boolean everCut;

    public BitrateGovernor(int startKbps, int capKbps) {
        this(startKbps, capKbps, FLOOR_KBPS);
    }

    public BitrateGovernor(int startKbps, int capKbps, int floorKbps) {
        this.capKbps = Math.max(1, capKbps);
        this.floorKbps = Math.min(floorKbps, this.capKbps);
        this.targetKbps = clamp(startKbps);
    }

    private int clamp(int kbps) {
        return Math.max(floorKbps, Math.min(capKbps, kbps));
    }

    public int targetKbps() {
        return targetKbps;
    }

    /** True while there is still room to go down. */
    public boolean canGoLower() {
        return targetKbps > floorKbps;
    }

    /** What the link carried when it was last full, or 0 when that was more than {@code withinMs} ago. */
    public int measuredKbps(long nowMs, long withinMs) {
        return measuredKbps > 0 && nowMs - measuredAt <= withinMs ? measuredKbps : 0;
    }

    /** True when the link forced a cut in this stream. */
    public boolean everCut() {
        return everCut;
    }

    /**
     * One second of the stream.
     *
     * @param rttMs        round trip, or 0 and below when not measured
     * @param lossPercent  frames lost, or below 0 when not measured
     * @param frameAgeMs   time since the last picture arrived
     * @param receivedKbps measured download rate, or below 0 when not known
     * @return the rate the stream should ask for now
     */
    public int tick(long nowMs, int rttMs, float lossPercent, long frameAgeMs, int receivedKbps) {
        int rise = 0;
        boolean draining = false;
        if (rttMs > 0) {
            rtts[rttCount++ % BASE_WINDOW] = rttMs;
            rise = rttMs - baseMs();
            draining = lastRttMs > 0 && rttMs < lastRttMs * 0.95f;
            fallingSeconds = draining ? fallingSeconds + 1 : 0;
            if (fallingSeconds >= FALLING_SECONDS) rise = 0;
            lastRttMs = rttMs;
            if (isFarAway(rttMs, rise, lossPercent)) rise = 0;
        }
        measure(nowMs, rise, receivedKbps);
        lossySeconds = lossPercent >= LOSS_PERCENT ? lossySeconds + 1 : 0;
        boolean stalled = frameAgeMs >= STALL_MS;
        boolean severe = stalled || rise >= SEVERE_QUEUE_MS || lossPercent >= SEVERE_LOSS_PERCENT;
        boolean queued = rise >= QUEUE_MS || lossySeconds >= LOSSY_SECONDS;

        if (severe || queued) {
            clearSeconds = 0;
            boolean held = nowMs < holdUntil && !(severe && lastCutWasMild);
            if (held || (draining && !stalled)) return targetKbps;
            int arrived = rise >= SEVERE_QUEUE_MS ? receivedKbps : -1;
            // Nothing left to give: more cuts would only make the way back up slower.
            return targetKbps <= floorKbps ? targetKbps : cut(nowMs, severe, arrived);
        }
        if (nowMs < holdUntil || rttMs <= 0) {
            clearSeconds = 0;
            return targetKbps;
        }
        // In between (a little delay, a frame lost) it neither climbs nor starts the wait again.
        if (rise > CLEAR_MS || lossPercent > CLEAR_LOSS_PERCENT) return targetKbps;
        clearSeconds++;
        return targetKbps >= capKbps ? targetKbps : climb();
    }

    /** Keeps the best second of a full link: a stall or a still screen within it brings less than the link carries. */
    private void measure(long nowMs, int rise, int receivedKbps) {
        if (rise < SEVERE_QUEUE_MS) {
            slowSeconds = 0;
            slowBestKbps = 0;
            return;
        }
        slowSeconds++;
        slowBestKbps = Math.max(slowBestKbps, receivedKbps);
        if (slowSeconds < MEASURE_SECONDS || slowBestKbps <= 0) return;
        measuredKbps = slowBestKbps;
        measuredAt = nowMs;
    }

    /** True in the second in which a long but even round trip is accepted as normal. */
    private boolean isFarAway(int rttMs, int rise, float lossPercent) {
        boolean even = Math.abs(rttMs - farRttMs) <= farRttMs * FAR_EVEN;
        boolean candidate = rise >= QUEUE_MS && rttMs < FAR_MAX_MS && targetKbps <= floorKbps
                && lossPercent <= CLEAR_LOSS_PERCENT;
        if (!candidate || !even) {
            farSeconds = 0;
            farRttMs = rttMs;
            return false;
        }
        if (++farSeconds < FAR_SECONDS) return false;
        farSeconds = 0;
        baseLimitMs = rttMs;
        rttCount = 0;
        rtts[rttCount++] = rttMs;
        // What was measured and learned under the wrong idea of this link does not count.
        measuredKbps = 0;
        limitKbps = 0;
        return true;
    }

    /** @param arrivedKbps what came through while the link was full, which is all it carries; 0 and below = unknown */
    private int cut(long nowMs, boolean severe, int arrivedKbps) {
        boolean failedProbe = limitKbps > 0 && targetKbps >= limitKbps * 0.85f && targetKbps <= limitKbps * 1.6f;
        probeSeconds = failedProbe ? Math.min(MAX_PROBE_SECONDS, probeSeconds * 2) : PROBE_SECONDS;
        probeGrow = FIRST_PROBE;

        float next = targetKbps * (severe ? 0.5f : 0.75f);
        limitKbps = targetKbps;
        if (arrivedKbps > 0) {
            // Well under what arrives drains the queue within seconds; the climb back to the edge is quick.
            next = Math.max(targetKbps * 0.05f, Math.min(next, arrivedKbps * 0.5f));
            limitKbps = arrivedKbps;
        }
        int cut = clamp(Math.round(next));
        if (cut < targetKbps) everCut = true;
        targetKbps = cut;
        lastCutWasMild = !severe;
        holdUntil = nowMs + HOLD_MS;
        return targetKbps;
    }

    private int climb() {
        float edge = limitKbps * 0.9f;
        if (limitKbps <= 0 || targetKbps < edge * 0.95f) {
            if (clearSeconds < CLEAR_SECONDS) return targetKbps;
            float next = targetKbps * FAST_GROW;
            return climbTo(limitKbps > 0 ? Math.min(next, edge) : next);
        }
        if (clearSeconds < probeSeconds) return targetKbps;
        float next = targetKbps * probeGrow;
        // It worked: wait less and step further next time.
        probeGrow = Math.min(FAST_GROW, 1f + (probeGrow - 1f) * 2f);
        probeSeconds = Math.max(CLEAR_SECONDS, probeSeconds / 2);
        if (next > limitKbps * 1.6f) limitKbps = 0;
        return climbTo(next);
    }

    private int climbTo(float kbps) {
        clearSeconds = 0;
        targetKbps = clamp(Math.max(targetKbps + 50, Math.round(kbps)));
        return targetKbps;
    }

    private int baseMs() {
        int best = baseLimitMs;
        int n = Math.min(rttCount, BASE_WINDOW);
        for (int i = 0; i < n; i++) best = Math.min(best, rtts[i]);
        return best;
    }

    /**
     * The least a stream can send: every picture goes out as at least three full packets, one with the picture and two
     * for repair (measured 2026-12-23: 1080p60 stays at 2.1 Mb/s however little is asked for). Asking for less than
     * fits in those only costs quality.
     */
    public static int floorKbps(int fps, int packetBytes) {
        return Math.max(FLOOR_KBPS, Math.round(fps * 3 * packetBytes * 8 / 1000f * 0.6f));
    }

    /**
     * What the PC's encoder must be told so that the whole stream stays at {@code wireKbps}. The host does this
     * itself for the rate a stream starts with (35% error correction, sound, overhead) but takes a change during
     * the stream as the bare video rate: 2500 at the start is 1290 for the encoder.
     */
    public static int encoderKbps(int wireKbps) {
        int video = wireKbps * 65 / 100;
        video -= Math.min(192, video / 5);
        video -= Math.min(500, video / 10);
        return Math.max(200, video);
    }

    /**
     * The rate a stream starts at. At home it is the full rate. Elsewhere it starts low and climbs within seconds:
     * a slow start costs a soft picture for a moment, a fast one can end the stream.
     *
     * @param lastGoodKbps what this network carried at the end of the last stream, or 0
     */
    public static int startKbps(boolean home, int capKbps, int lastGoodKbps) {
        if (home) return capKbps;
        int start = lastGoodKbps > 0 ? Math.round(lastGoodKbps * 0.7f) : 1_500;
        return Math.min(capKbps, Math.max(FLOOR_KBPS, start));
    }
}
