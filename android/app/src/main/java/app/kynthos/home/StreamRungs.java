package app.kynthos.home;

import app.kynthos.home.StreamPlan.Step;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Moving along a ladder: one rung leaner, one rung richer, and the link limit. A cap is often a
 * ladder step, but a Custom cap can sit between rungs or beyond the ends. For those the walk down
 * adds steps derived from the cap itself (the same size and frame rate at a lower bitrate) so a step
 * down is always small and a custom 480p step can still step down. Pure logic, no Android types.
 */
final class StreamRungs {
    private StreamRungs() {}

    /**
     * One rung leaner, always the nearest. A leaner ladder step of the same shape and frame rate is
     * preferred (any leaner step when there is none); before it, the same size at a lower ladder
     * bitrate is offered, so a custom step eases down instead of jumping a whole size. The step
     * itself when nothing leaner exists (the bitrate is already at the floor).
     */
    static Step lower(List<Step> ladder, Step step) {
        Step sameKind = null, first = null;
        for (Step s : ladder) {
            if (!StreamPlan.isLeaner(s, step)) continue;
            if (first == null) first = s;
            if (sameKind == null && s.shape == step.shape && s.fps == step.fps) sameKind = s;
        }
        Step next = sameKind != null ? sameKind : first;
        Step eased = lowerBitrate(ladder, step, next == null ? 0 : next.kbps);
        if (eased != null) return eased;
        return next != null ? next : step;
    }

    /** The same size at the highest ladder bitrate that is under the step and over {@code floorKbps}. */
    private static Step lowerBitrate(List<Step> ladder, Step step, int floorKbps) {
        int best = 0;
        for (Step s : ladder) {
            if (s.kbps < step.kbps && s.kbps > floorKbps && s.kbps > best) best = s.kbps;
        }
        return best >= StreamQuality.MIN_KBPS ? new Step(step.height, step.fps, best, step.shape) : null;
    }

    /** The cap, then each rung leaner in turn, best first: the walk a stream can take down from the cap. */
    static List<Step> path(List<Step> ladder, Step cap) {
        List<Step> steps = new ArrayList<>();
        Step s = cap;
        while (true) {
            steps.add(s);
            Step next = lower(ladder, s);
            if (next.equals(s)) break;
            s = next;
        }
        return Collections.unmodifiableList(steps);
    }

    /**
     * One rung richer, never above the cap. On the walk down from the cap it is the rung just before
     * this one. A step off that walk goes to the nearest richer ladder step that the cap allows.
     */
    static Step higher(List<Step> ladder, Step step, Step cap) {
        List<Step> path = path(ladder, cap);
        int at = path.indexOf(step);
        if (at == 0) return step;
        if (at > 0) return path.get(at - 1);
        for (int i = ladder.size() - 1; i >= 0; i--) {
            Step s = ladder.get(i);
            if (s.height >= step.height && s.fps >= step.fps && s.kbps > step.kbps) {
                return StreamPlan.isNoBetter(s, cap) ? s : step;
            }
        }
        return step;
    }

    /**
     * The best step on the walk down from the cap that fits the link; the leanest step when none
     * does. Null while the downlink is unknown. A cap between rungs is eased down at its own size
     * (1080p30 at 20 Mb/s on a 12 Mb/s link starts at 1080p30 8), not dropped to the ladder's bottom.
     */
    static Step linkStep(List<Step> ladder, Step cap, int downlinkKbps) {
        if (downlinkKbps <= 0) return null;
        List<Step> path = path(ladder, cap);
        for (Step s : path) if (StreamPlan.fitsLink(s, downlinkKbps)) return s;
        return path.get(path.size() - 1);
    }
}
