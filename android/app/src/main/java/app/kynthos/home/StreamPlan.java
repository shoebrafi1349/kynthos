package app.kynthos.home;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The stream plan (docs/stream-plan.md): one client-owned owner for resolution, frame rate and
 * bitrate together. A {@link Step} is (height, fps, kbps); a ladder lists steps from best to leanest.
 * This class is pure logic with no Android types, so every decision here is unit tested.
 * <p>
 * A stream starts at the person's chosen preset (the cap, never exceeded), made leaner by what Auto
 * quality learned or by the connection's own downlink figure, or by a step locked on the quick panel.
 */
public final class StreamPlan {
    /** A start may use at most this share of the estimated downlink: the rest is headroom. */
    static final float LINK_SHARE = 0.7f;
    /** The stream's shape is 16:9 where the phone's own screen shape does not apply (the TV). */
    private static final int WIDE_NUMERATOR = 16, WIDE_DENOMINATOR = 9;

    private StreamPlan() {}

    /**
     * The shape of a step's picture. NATIVE is the height in the phone's own screen shape (S24 Native
     * 720p is 1560x720); STANDARD is 16:9 (1280x720). The TV is 16:9, so its steps are STANDARD.
     */
    enum Shape {
        NATIVE("n"), STANDARD("s");

        final String code;

        Shape(String code) {
            this.code = code;
        }

        static Shape fromCode(String code) {
            for (Shape s : values()) if (s.code.equals(code)) return s;
            return null;
        }
    }

    /** Heights from here up also have a standard 16:9 form, so a native one is named "Native 720p". */
    private static final int STANDARD_FROM = 720;

    /** The frame height called 4K, which locks the frame rate to 30 (the HDMI link carries no 4K60). */
    static final int FOUR_K = 2160;
    /** The only frame rate of a 4K step. */
    static final int FOUR_K_FPS = 30;

    /** "Native 1080p", "1080p", "540p", "4K": a frame size as a person reads it. */
    static String sizeLabel(int height, Shape shape) {
        if (height == FOUR_K) return "4K";
        boolean named = shape == Shape.NATIVE && height >= STANDARD_FROM;
        return (named ? "Native " : "") + height + "p";
    }

    /** One rung: a frame height and its shape, a frame rate and a bitrate. Immutable. */
    static final class Step {
        final int height;
        final int fps;
        final int kbps;
        final Shape shape;

        /** A native step: what a phone's steps, and every step saved before shapes existed, mean. */
        Step(int height, int fps, int kbps) {
            this(height, fps, kbps, Shape.NATIVE);
        }

        Step(int height, int fps, int kbps, Shape shape) {
            this.height = height;
            this.fps = fps;
            this.kbps = kbps;
            this.shape = shape;
        }

        /** "Native 720p": the frame size alone. */
        String sizeLabel() {
            return StreamPlan.sizeLabel(height, shape);
        }

        /** "Native 720p · 30" or "1080p · 60": what the quick panel and the toast call a step. */
        String label() {
            return sizeLabel() + " · " + fps;
        }

        /** "Native 720p · 30 · 3.5 Mbps": the label with its bitrate, for a settings row. */
        String summary() {
            float mbps = kbps / 1000f;
            String rate = mbps == Math.rint(mbps) ? String.valueOf((int) mbps) : String.format(Locale.US, "%.1f", mbps);
            return label() + " · " + rate + " Mbps";
        }

        /** "720/30/3500/n": how a step is saved (the last field is the shape). */
        String serialize() {
            return height + "/" + fps + "/" + kbps + "/" + shape.code;
        }

        /** The step {@link #serialize} wrote, or null when the text is missing or damaged. A saved step without a shape is native. */
        static Step parse(String text) {
            return parse(text, Shape.NATIVE);
        }

        /** As {@link #parse(String)}, with the shape a step saved before shapes existed meant (STANDARD on the TV). */
        static Step parse(String text, Shape legacy) {
            if (text == null) return null;
            String[] p = text.split("/");
            if (p.length != 3 && p.length != 4) return null;
            Shape shape = p.length == 4 ? Shape.fromCode(p[3]) : legacy;
            if (shape == null) return null;
            try {
                int h = Integer.parseInt(p[0]), f = Integer.parseInt(p[1]), k = Integer.parseInt(p[2]);
                return h > 0 && f > 0 && k > 0 ? new Step(h, f, k, shape) : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Step)) return false;
            Step s = (Step) o;
            return height == s.height && fps == s.fps && kbps == s.kbps && shape == s.shape;
        }

        @Override
        public int hashCode() {
            return ((height * 31 + fps) * 31 + kbps) * 31 + shape.ordinal();
        }

        @Override
        public String toString() {
            return label() + " " + kbps + " kbps";
        }
    }

    /**
     * What a person picks per network (each editable per screen type). Very good is for a phone or tablet straight
     * on the PC's own hotspot; the TV has no such link and treats it as Good.
     */
    public enum Preset { VERY_GOOD, GOOD, OK, POOR, VERY_POOR }

    /** The kinds of network a stream can start on. The TV is its own network. */
    enum Network {
        HOME("home"), OTHER_WIFI("other"), MOBILE("mobile"), TV("tv");

        final String key;

        Network(String key) {
            this.key = key;
        }

        /** The network saved under this key, or null. */
        static Network fromKey(String key) {
            for (Network n : values()) if (n.key.equals(key)) return n;
            return null;
        }
    }

    // ------------------------------------------------------------ ladders and presets

    /**
     * The phone ladder (native shape), best first (round-27): 1080p60 15, 1080p30 8, 720p60 8, 720p60 5,
     * 720p45 4, 720p30 3.5, 540p30 2.5, 360p30 1.2 Mb/s. The round-27 page counts nine; its list has eight.
     */
    private static final List<Step> PHONE_LADDER = Collections.unmodifiableList(java.util.Arrays.asList(
            new Step(1080, 60, 15_000), new Step(1080, 30, 8_000), new Step(720, 60, 8_000),
            new Step(720, 60, 5_000), new Step(720, 45, 4_000), new Step(720, 30, 3_500),
            new Step(540, 30, 2_500), new Step(360, 30, 1_200)));

    /**
     * The TV ladder (16:9), best first (round-27, eleven steps): 1080p60 at 20, 15 and 8, 1080p45 at 11,
     * 1080p30 at 11 and 6, 720p at 60 (5), 45 (4) and 30 (3.5), then 540p30 2.5 and 360p30 1.2 Mb/s.
     * Sizes and frame rates group the rows, so the bitrate alone does not fall from one row to the next.
     */
    private static final List<Step> TV_LADDER = Collections.unmodifiableList(java.util.Arrays.asList(
            wide(1080, 60, 20_000), wide(1080, 60, 15_000), wide(1080, 60, 8_000),
            wide(1080, 45, 11_000), wide(1080, 30, 11_000), wide(1080, 30, 6_000),
            wide(720, 60, 5_000), wide(720, 45, 4_000), wide(720, 30, 3_500),
            wide(540, 30, 2_500), wide(360, 30, 1_200)));

    private static Step wide(int height, int fps, int kbps) {
        return new Step(height, fps, kbps, Shape.STANDARD);
    }

    /** Phone ladder positions of Sharp, Balanced and Smooth. */
    private static final int PHONE_SHARP = 0, PHONE_BALANCED = 2, PHONE_SMOOTH = 5;
    /** TV ladder positions of Sharp, Balanced and Smooth. */
    private static final int TV_SHARP = 0, TV_BALANCED = 1, TV_SMOOTH = 2;

    /**
     * The higher steps for a phone on the home network, best first ("the PC can support better
     * resolutions, so increase it to 1440p"). The 1080p cap of 2026-11-29 came from the old laptop streaming over the
     * router Wi-Fi (1440p at 40 Mb/s lost most frames there); the new PC streams to the phone over its own hotspot.
     * 1440p60 at 40 and 30 Mb/s, then 1080p60 at 30 and 20. Measured 2026-12-11 on the Note 20 over the PC hotspot with
     * a full-motion noise picture: 1440p60 at 30, 40 and 50 Mb/s all ran at a full 60 fps with no lost frames (7 to 8 ms
     * end to end), so 40 keeps headroom. Steps taller than the screen are dropped; Auto starts at 1080p60 20 and climbs.
     */
    private static final List<Step> HOME_STEPS = Collections.unmodifiableList(java.util.Arrays.asList(
            new Step(1440, 60, 40_000), new Step(1440, 60, 30_000), new Step(1080, 60, 30_000),
            new Step(1080, 60, 20_000)));

    /**
     * 1440p at 120 fps, offered as Auto's top step only on the PC's own hotspot with a phone screen that shows 120 Hz at
     * 1440 (Hotspot). Measured 2026-12-11 on the S24 over the hotspot at 40 Mb/s: 117 of 120 frames a second, no
     * recoveries.
     */
    static final Step HOTSPOT_TOP = new Step(1440, 120, 40_000);

    /** The home steps no taller than the screen's short edge ({@code shortEdgePx} 0 keeps them all), best first. */
    static List<Step> homeSteps(int shortEdgePx) {
        return homeSteps(shortEdgePx, false);
    }

    /** As {@link #homeSteps(int)}, with 1440p 120 fps in front when {@code top120} (and the screen is tall enough). */
    static List<Step> homeSteps(int shortEdgePx, boolean top120) {
        List<Step> kept = new java.util.ArrayList<>();
        if (top120 && (shortEdgePx <= 0 || HOTSPOT_TOP.height <= shortEdgePx)) kept.add(HOTSPOT_TOP);
        for (Step s : HOME_STEPS) if (shortEdgePx <= 0 || s.height <= shortEdgePx) kept.add(s);
        return Collections.unmodifiableList(kept);
    }

    /** Where Auto starts at home before it has learned anything: the 1080p60 20 Mb/s home step. */
    static Step homeAutoStart(int shortEdgePx) {
        for (Step s : homeSteps(shortEdgePx)) if (s.kbps <= 20_000) return s;
        return null;
    }

    /** The home steps that fit this screen, in front of a ladder (a new list). */
    static List<Step> withHomeSteps(List<Step> ladder, int shortEdgePx) {
        return withHomeSteps(ladder, shortEdgePx, false);
    }

    /** As {@link #withHomeSteps(List, int)}, with 1440p 120 fps first when {@code top120}. */
    static List<Step> withHomeSteps(List<Step> ladder, int shortEdgePx, boolean top120) {
        List<Step> all = new java.util.ArrayList<>(homeSteps(shortEdgePx, top120));
        all.addAll(ladder);
        return Collections.unmodifiableList(all);
    }

    static List<Step> ladder(boolean isTv) {
        return isTv ? TV_LADDER : PHONE_LADDER;
    }

    /** Default step for a screen type and profile preset. */
    static Step defaultStep(ScreenType.Type screen, Preset preset) {
        if (screen == null) screen = ScreenType.Type.PHONE;
        if (preset == null) preset = Preset.OK;
        switch (screen) {
            case TV:
                switch (preset) {
                    case VERY_GOOD:
                    case GOOD: return wide(2160, 60, 55_000);
                    case POOR: return wide(720, 30, 10_000);
                    case VERY_POOR: return wide(480, 30, 1_200);
                    case OK:
                    default:   return wide(1080, 60, 24_000);
                }
            case TABLET:
                switch (preset) {
                    case VERY_GOOD: return HOTSPOT_TOP;
                    case GOOD: return new Step(1440, 60, 35_000);
                    case POOR: return new Step(720, 30, 7_000);
                    case VERY_POOR: return new Step(360, 30, 1_000);
                    case OK:
                    default:   return new Step(1080, 60, 16_000);
                }
            case PHONE:
            default:
                switch (preset) {
                    case VERY_GOOD: return HOTSPOT_TOP;
                    case GOOD: return new Step(1080, 60, 25_000);
                    case POOR: return new Step(720, 30, 5_000);
                    case VERY_POOR: return new Step(360, 30, 800);
                    case OK:
                    default:   return new Step(900, 60, 12_000);
                }
        }
    }

    /**
     * The Very good step on this panel: never taller than it, and 120 fps only where it shows 120. Unlike the other
     * profiles it keeps its rate when the height goes down, because the link is not the limit.
     */
    static Step fitVeryGood(Step step, int panelShortEdge, boolean shows120) {
        int height = panelShortEdge > 0 && step.height > panelShortEdge ? 1080 : step.height;
        int fps = shows120 ? step.fps : Math.min(step.fps, 60);
        return new Step(height, fps, step.kbps, step.shape);
    }

    /** The step of a preset for Phone or TV, using an optional saved profile step. */
    static Step presetStep(Preset preset, boolean isTv, Step overrideStep) {
        if (overrideStep != null) return overrideStep;
        return defaultStep(isTv ? ScreenType.Type.TV : ScreenType.Type.PHONE, preset);
    }

    /** Applies battery saver throttling: clamp fps <= 30, half bitrate (min 1500 kbps, never above profile), resolution unchanged. */
    static Step applyBatterySaver(Step step) {
        if (step == null) return null;
        int fps = Math.min(step.fps, 30);
        int kbps = Math.min(step.kbps, Math.max(1500, Math.round(step.kbps * 0.5f)));
        return new Step(step.height, fps, kbps, step.shape);
    }

    /** Auto ceiling clamping helper: caps bitrate to ceiling in Mb/s. */
    static int capAutoCeiling(int kbps, int ceilMbps) {
        if (ceilMbps <= 0) return kbps;
        int ceilKbps = ceilMbps < 1000 ? ceilMbps * 1000 : ceilMbps;
        return Math.min(kbps, ceilKbps);
    }

    /** Resolves Auto bitrate between usable downlink and ceiling Mb/s. */
    static int resolveAuto(int usableDownlinkKbps, int ceilingMbps) {
        if (usableDownlinkKbps <= 0) {
            return ceilingMbps > 0 ? (ceilingMbps < 1000 ? ceilingMbps * 1000 : ceilingMbps) : 0;
        }
        if (ceilingMbps <= 0) {
            return usableDownlinkKbps;
        }
        if (usableDownlinkKbps < 1000) {
            return Math.min(usableDownlinkKbps, ceilingMbps);
        }
        int ceilKbps = ceilingMbps * 1000;
        return Math.min(usableDownlinkKbps, ceilKbps);
    }

    /** Home Wi-Fi starts Good, other Wi-Fi OK, mobile data Poor; the TV Good. */
    static Preset defaultPreset(Network n) {
        if (n == null) return Preset.OK;
        switch (n) {
            case HOME: case TV: return Preset.GOOD;
            case OTHER_WIFI: return Preset.OK;
            default: return Preset.POOR;
        }
    }

    // ------------------------------------------------------------ ordering

    /**
     * True when {@code a} asks for no more than {@code b} in height, frame rate and bitrate. The
     * shape is not compared: at one height a native frame can be wider than a 16:9 one, but heights
     * order the ladder and a person reads "1080" as the bigger number whatever its shape.
     */
    static boolean isNoBetter(Step a, Step b) {
        return a.height <= b.height && a.fps <= b.fps && a.kbps <= b.kbps;
    }

    /** Leaner: no better in any way and strictly lower in bitrate. */
    static boolean isLeaner(Step a, Step b) {
        return isNoBetter(a, b) && a.kbps < b.kbps;
    }

    /** One rung leaner, always the nearest (see {@link StreamRungs#lower}); this step when nothing is leaner. */
    static Step lowerStep(List<Step> ladder, Step step) {
        return StreamRungs.lower(ladder, step);
    }

    /** One rung richer, never above the cap (see {@link StreamRungs#higher}). */
    static Step higherStep(List<Step> ladder, Step step, Step cap) {
        return StreamRungs.higher(ladder, step, cap);
    }

    // ------------------------------------------------------------ link and start

    /** Does this step fit the estimated downlink with headroom? An unknown downlink (0) always fits. */
    static boolean fitsLink(Step step, int downlinkKbps) {
        return downlinkKbps <= 0 || step.kbps <= downlinkKbps * LINK_SHARE;
    }

    /** The first ladder step that fits the link; the last step is always allowed. Null if unknown. */
    static Step linkStep(List<Step> ladder, int downlinkKbps) {
        if (downlinkKbps <= 0) return null;
        for (Step s : ladder) if (fitsLink(s, downlinkKbps)) return s;
        return ladder.get(ladder.size() - 1);
    }

    /**
     * The step a stream starts at. The cap is the most it may ask for. A locked step (the quick panel)
     * beats the rest but can only be leaner than the cap. Otherwise a learned step and the link limit
     * each make the start leaner when they are leaner than where it is. Null inputs are "none".
     */
    static Step startStep(List<Step> ladder, Step cap, Step learned, Step locked, int downlinkKbps) {
        if (locked != null) return isLeaner(locked, cap) ? locked : cap;
        Step start = cap;
        if (learned != null && isLeaner(learned, start)) start = learned;
        Step link = StreamRungs.linkStep(ladder, cap, downlinkKbps);
        if (link != null && isLeaner(link, start)) start = link;
        return start;
    }

    /** The landscape width of a 16:9 stream at this height, even (1080 gives 1920, 720 gives 1280). */
    static int wideWidth(int height) {
        int w = Math.round(height * (float) WIDE_NUMERATOR / WIDE_DENOMINATOR);
        return w + (w & 1);
    }
}
