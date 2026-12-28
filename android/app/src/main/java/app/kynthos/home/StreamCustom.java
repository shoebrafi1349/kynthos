package app.kynthos.home;

import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Shape;
import app.kynthos.home.StreamPlan.Step;

import java.util.ArrayList;
import java.util.List;

/**
 * The Custom screen's choices (round-15-stream-plan-l3r3.html, section 2): which heights and frame
 * rates are offered, the top-bitrate slider's range, and how a change builds a new step. Pure and
 * immutable; the screen only draws what this decides.
 */
final class StreamCustom {
    /** A frame size on a chip: a height in a shape. */
    static final class Size {
        final int height;
        final Shape shape;

        Size(int height, Shape shape) {
            this.height = height;
            this.shape = shape;
        }

        /** "Native 1080p", "1080p", "540p": the chip's text. */
        String label() {
            return StreamPlan.sizeLabel(height, shape);
        }

        boolean matches(Step s) {
            return s.height == height && s.shape == shape;
        }
    }

    /**
     * The phone's sizes, best first: its own screen shape only (the 16:9 sizes were never used).
     * 1440 shows only on a screen that tall (the S24, the Note 20).
     */
    static final Size[] SIZES = {
            new Size(1440, Shape.NATIVE), new Size(1080, Shape.NATIVE), new Size(720, Shape.NATIVE),
            new Size(540, Shape.NATIVE), new Size(480, Shape.NATIVE), new Size(360, Shape.NATIVE)};
    /** The TV's sizes: 16:9 only (the TV has no screen shape of its own), best first. */
    static final Size[] TV_SIZES = {
            new Size(1080, Shape.STANDARD), new Size(720, Shape.STANDARD), new Size(540, Shape.STANDARD),
            new Size(480, Shape.STANDARD), new Size(360, Shape.STANDARD)};
    /** Frame rates on both devices (round-27): 60, 45 and 30. 120 stays the home opt-in on a 120 Hz phone. */
    static final int[] FPS = {60, 45, 30};
    /** The slider's top; the quick panel's old slider went to 80 but a phone link never needs it. */
    static final int MAX_KBPS = 40_000;
    static final int STEP_KBPS = StreamQuality.ROUND_KBPS;

    private StreamCustom() {}

    /** The step the screen starts from: the person's custom step, else the step of the current cap. */
    static Step initial(Step custom, Step cap) {
        return custom != null ? custom : cap;
    }

    /** The sizes the screen can show: none taller than its short edge (0 = no limit), the smallest always. */
    static List<Size> sizes(int shortEdgePx) {
        List<Size> offered = new ArrayList<>();
        for (int i = 0; i < SIZES.length; i++) {
            if (shortEdgePx <= 0 || SIZES[i].height <= shortEdgePx || i == SIZES.length - 1) offered.add(SIZES[i]);
        }
        return offered;
    }

    static List<Size> tvSizes() {
        return java.util.Collections.unmodifiableList(java.util.Arrays.asList(TV_SIZES));
    }

    /** The frame rates a height offers: 4K only 30, every other height 60, 45 and 30. */
    static int[] fpsChoices(int height) {
        return height == StreamPlan.FOUR_K ? new int[]{StreamPlan.FOUR_K_FPS} : FPS.clone();
    }

    /** The rate a height really gets: 4K is locked to 30. */
    static int fpsFor(int height, int fps) {
        return height == StreamPlan.FOUR_K ? StreamPlan.FOUR_K_FPS : fps;
    }

    static Step withSize(Step s, Size size) {
        return new Step(size.height, fpsFor(size.height, s.fps), s.kbps, size.shape);
    }

    static Step withFps(Step s, int fps) {
        return new Step(s.height, fpsFor(s.height, fps), s.kbps, s.shape);
    }

    /** The bitrate one slider position up (+1) or down (-1), for a remote's arrow keys. Stops at the ends. */
    static int nudgeKbps(int kbps, int direction) {
        return progressToKbps(kbpsToProgress(kbps) + Integer.signum(direction));
    }

    static Step withKbps(Step s, int kbps) {
        return new Step(s.height, s.fps, clampKbps(kbps), s.shape);
    }

    static int clampKbps(int kbps) {
        return Math.max(StreamQuality.MIN_KBPS, Math.min(MAX_KBPS, kbps));
    }

    /**
     * The slider's positions: the floor, then the 360p step's 1.2 Mb/s (so that step shows its exact
     * label and is not nudged to 1 or 1.5 by a touch), then every {@link #STEP_KBPS} up to the top.
     */
    private static final int[] GRID = buildGrid();

    private static int[] buildGrid() {
        List<Integer> g = new ArrayList<>();
        g.add(StreamQuality.MIN_KBPS);
        g.add(EXTRA_RUNG_KBPS);
        for (int k = StreamQuality.MIN_KBPS + STEP_KBPS; k <= MAX_KBPS; k += STEP_KBPS) g.add(k);
        int[] out = new int[g.size()];
        for (int i = 0; i < out.length; i++) out[i] = g.get(i);
        return out;
    }

    /** The 360p rung's bitrate, which is not on the 500 kb/s grid. */
    static final int EXTRA_RUNG_KBPS = 1_200;

    /** The largest slider position. */
    static int sliderMax() {
        return GRID.length - 1;
    }

    static int progressToKbps(int progress) {
        return GRID[Math.max(0, Math.min(GRID.length - 1, progress))];
    }

    /** The slider position nearest to {@code kbps}. */
    static int kbpsToProgress(int kbps) {
        int want = clampKbps(kbps);
        int best = 0;
        for (int i = 1; i < GRID.length; i++) {
            if (Math.abs(GRID[i] - want) < Math.abs(GRID[best] - want)) best = i;
        }
        return best;
    }

    /** Returns {@code before} or the network's default preset when unset. */
    static Preset backTo(Preset before, StreamPlan.Network n) {
        return before == null ? StreamPlan.defaultPreset(n) : before;
    }
}
