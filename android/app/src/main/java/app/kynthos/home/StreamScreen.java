package app.kynthos.home;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A step never asks for more pixels than the screen has: this drops the heights above the display's
 * short edge (docs/stream-plan.md, "Screen shape and naming"). The short edge comes from the real
 * display metrics, so a display-size override counts (the Note 20 runs 720x1544: short edge 720).
 * Pure logic with no Android types; {@code shortEdgePx <= 0} means no limit (the TV).
 */
final class StreamScreen {
    private StreamScreen() {}

    /** The landscape width of a native-shape frame this tall on a screen of these pixels, even (S24 720 gives 1560). */
    static int nativeWidth(int height, int screenWidthPx, int screenHeightPx) {
        int longEdge = Math.max(screenWidthPx, screenHeightPx);
        int shortEdge = Math.max(1, Math.min(screenWidthPx, screenHeightPx));
        int w = Math.round(height * (float) longEdge / shortEdge);
        return w + (w & 1);
    }

    /** The ladder without the steps taller than the screen. The leanest step always stays. */
    static List<Step> clampLadder(List<Step> ladder, int shortEdgePx) {
        if (shortEdgePx <= 0) return ladder;
        List<Step> kept = new ArrayList<>();
        for (int i = 0; i < ladder.size(); i++) {
            Step s = ladder.get(i);
            if (s.height <= shortEdgePx || i == ladder.size() - 1) kept.add(s);
        }
        return Collections.unmodifiableList(kept);
    }

    /**
     * A step that fits the screen: itself when it is not too tall, else the best step of the clamped
     * ladder that is no better in frame rate and bitrate (the leanest when none is).
     */
    static Step fit(Step step, List<Step> clamped, int shortEdgePx) {
        if (shortEdgePx <= 0 || step.height <= shortEdgePx) return step;
        for (Step s : clamped) if (s.fps <= step.fps && s.kbps <= step.kbps) return s;
        return clamped.get(clamped.size() - 1);
    }

    /** The step of a preset on this screen: the plan's step, moved down the clamped ladder when too tall. */
    static Step presetStep(Preset preset, boolean isTv, Step custom, int shortEdgePx) {
        Step plain = StreamPlan.presetStep(preset, isTv, custom);
        return fit(plain, clampLadder(StreamPlan.ladder(isTv), shortEdgePx), shortEdgePx);
    }
}
