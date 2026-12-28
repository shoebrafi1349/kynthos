package app.kynthos.home;

import app.kynthos.home.StreamPlan.Step;

import java.util.Locale;

/**
 * The "detail per frame" hint (round-27-stream-quality-everywhere.html): bits per pixel per frame, shown
 * as Good, OK or Low under the Custom screens' link check. A rule of thumb for people picking a bitrate,
 * not a measurement. Pixels are counted in the 16:9 frame of the step's height, so a phone's own screen
 * shape does not change the figure. Pure logic with no Android types.
 */
final class StreamDetail {
    /** Good from this many bits per pixel per frame. */
    static final double GOOD_BPP = 0.10;
    /** OK from here, below Good; under it is Low. */
    static final double OK_BPP = 0.06;

    private StreamDetail() {}

    enum Level {
        GOOD("Good"), OK("OK"), LOW("Low");

        final String word;

        Level(String word) {
            this.word = word;
        }
    }

    /** Bits per pixel per frame of a step. */
    static double bitsPerPixel(Step s) {
        double pixels = (double) StreamPlan.wideWidth(s.height) * s.height;
        return s.kbps * 1000.0 / (pixels * s.fps);
    }

    static Level level(double bitsPerPixel) {
        if (bitsPerPixel >= GOOD_BPP) return Level.GOOD;
        return bitsPerPixel >= OK_BPP ? Level.OK : Level.LOW;
    }

    static Level level(Step s) {
        return level(bitsPerPixel(s));
    }

    /** "0.12": the figure as the screens print it. */
    static String bppText(Step s) {
        return String.format(Locale.US, "%.2f", bitsPerPixel(s));
    }

    /** The phone's one line under the link check: "About 0.12 bits per pixel: good detail at 45 fps." */
    static String phoneLine(Step s) {
        String head = "About " + bppText(s) + " bits per pixel: ";
        switch (level(s)) {
            case GOOD: return head + "good detail at " + s.fps + " fps.";
            case OK: return head + "fair detail at " + s.fps + " fps, soft in fast scenes.";
            default: return head + "soft, blocky detail at " + s.fps + " fps. Raise the bitrate or lower the frame rate.";
        }
    }

    /** The TV's line: "Detail per frame: 0.12 bits per pixel. Plenty for this frame rate." */
    static String tvLine(Step s) {
        String head = "Detail per frame: " + bppText(s) + " bits per pixel. ";
        switch (level(s)) {
            case GOOD: return head + "Plenty for this frame rate.";
            case OK: return head + "Fine for most games, soft in fast scenes.";
            default: return head + "Expect blockiness in motion. Raise the bitrate or lower the frame rate.";
        }
    }
}
