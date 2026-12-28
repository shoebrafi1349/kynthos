package app.kynthos.home;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The last minute of the stream, one sample a second (round 80, Connection details, Speed tab): the speed that
 * arrived and the share of frames lost. Both are already measured by the stream; this only keeps the newest 60.
 * Immutable: {@link #with} returns a new trace. A speed that was not measured is negative.
 */
final class StreamTrace {
    /** Seconds kept, as the strip's "60 s" label says. */
    static final int SECONDS = 60;

    static final StreamTrace EMPTY = new StreamTrace(Collections.<Float>emptyList(), Collections.<Float>emptyList());

    private final List<Float> rate;
    private final List<Float> loss;

    private StreamTrace(List<Float> rate, List<Float> loss) {
        this.rate = rate;
        this.loss = loss;
    }

    /** A new trace with one more second at the end; the oldest falls off past {@link #SECONDS}. */
    StreamTrace with(float mbps, float lossPercent) {
        return new StreamTrace(push(rate, mbps), push(loss, lossPercent));
    }

    private static List<Float> push(List<Float> list, float value) {
        List<Float> next = new ArrayList<>(list);
        next.add(value);
        while (next.size() > SECONDS) next.remove(0);
        return Collections.unmodifiableList(next);
    }

    int size() {
        return rate.size();
    }

    /** Speed in Mb/s per second, oldest first; negative when not measured. */
    List<Float> rate() {
        return rate;
    }

    /** Percent of frames lost per second, oldest first. */
    List<Float> loss() {
        return loss;
    }

    /** The largest measured speed, or 0 when none was measured. */
    float maxRate() {
        float max = 0f;
        for (float v : rate) max = Math.max(max, v);
        return max;
    }

    /** The strip's top: room above the target and the fastest second, never under 20 Mb/s. */
    static float axisMax(float targetMbps, float maxRate) {
        return Math.max(20f, Math.max(targetMbps * 1.25f, maxRate * 1.1f));
    }
}
