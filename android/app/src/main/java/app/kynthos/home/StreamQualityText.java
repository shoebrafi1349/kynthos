package app.kynthos.home;

import app.kynthos.home.StreamPlan.Network;
import app.kynthos.home.StreamPlan.Preset;
import app.kynthos.home.StreamPlan.Step;

import java.util.Locale;

/**
 * The words of the stream quality screens (round-15-stream-plan-l3r3.html): the network line, a
 * card's summary, the "Fits your link" note, the pill's step text and the step-down toast. Pure
 * text with no Android types, so every line is unit tested.
 */
final class StreamQualityText {
    private StreamQualityText() {}

    /** Whether a step fits what the link was measured to carry. */
    enum Fit { FITS, TIGHT, UNKNOWN }

    /** The result of {@link #fit}: the status and the sentence that explains it. */
    static final class KynthosNote {
        final Fit fit;
        final String text;

        KynthosNote(Fit fit, String text) {
            this.fit = fit;
            this.text = text;
        }

        /** The short word on the right of the row. */
        String word() {
            return fit == Fit.FITS ? "OK" : fit == Fit.TIGHT ? "Tight" : "?";
        }
    }

    /** "Home Wi-Fi", "Other Wi-Fi", "Mobile data", "This TV": the name on a card. */
    static String networkName(Network n) {
        switch (n) {
            case HOME: return "Home Wi-Fi";
            case OTHER_WIFI: return "Other Wi-Fi";
            case MOBILE: return "Mobile data";
            default: return "This TV";
        }
    }

    /** As {@link #networkName(Network)}, saying "PC hotspot" when the phone is on the PC's own hotspot. */
    static String networkName(Network n, boolean onPcHotspot) {
        return n == Network.HOME && onPcHotspot ? "PC hotspot" : networkName(n);
    }

    /** "You are on mobile data": which network the phone is on now. */
    static String youAreOn(Network n) {
        switch (n) {
            case HOME: return "You are on your home Wi-Fi";
            case OTHER_WIFI: return "You are on another Wi-Fi";
            case MOBILE: return "You are on mobile data";
            default: return "You are on this TV's connection";
        }
    }

    /** "5.4" or "3": a bitrate in Mb/s with one decimal only when needed. */
    static String mbps(int kbps) {
        float v = kbps / 1000f;
        return v == Math.rint(v) ? String.valueOf((int) v) : String.format(Locale.US, "%.1f", v);
    }

    /** "about 5.4 Mb/s", or "speed not measured yet" when the system gave no figure. */
    static String downlinkText(int downlinkKbps) {
        return downlinkKbps <= 0 ? "speed not measured yet" : "about " + mbps(downlinkKbps) + " Mb/s";
    }

    /** "720p · 30 fps · up to 3.5 Mb/s": a card's line under its name. */
    static String capLine(Step s) {
        return s.sizeLabel() + " · " + s.fps + " fps · up to " + mbps(s.kbps) + " Mb/s";
    }

    /** Every profile (Very good to Very poor) resolves to a concrete target step. */
    static boolean hasFixedValues(Preset p) {
        return p != null;
    }

    /**
     * The line under the picture choice: "1080p · 60 · 25 Mb/s" (or "4K · 60 · 55 Mb/s").
     */
    static String valuesLine(Preset p, Step step) {
        if (step == null) return presetLabel(p);
        String size = step.height >= StreamPlan.FOUR_K ? "4K" : (step.height + "p");
        return size + " · " + step.fps + " · " + mbps(step.kbps) + " Mb/s";
    }

    static String presetLabel(Preset p) {
        if (p == null) return "OK";
        switch (p) {
            case VERY_GOOD: return "Very good";
            case GOOD: return "Good";
            case POOR: return "Poor";
            case VERY_POOR: return "Very poor";
            case OK:
            default: return "OK";
        }
    }

    /** The "Fits your link" row: honest about what was measured, never invented. */
    static KynthosNote fit(Step step, int downlinkKbps) {
        if (downlinkKbps <= 0) {
            return new KynthosNote(Fit.UNKNOWN, "Link speed not measured yet, so this cannot be checked.");
        }
        String carries = "This link carries about " + mbps(downlinkKbps) + " Mb/s, so " + mbps(step.kbps) + " Mb/s ";
        if (StreamPlan.fitsLink(step, downlinkKbps)) {
            return new KynthosNote(Fit.FITS, carries + "leaves room for dips.");
        }
        return new KynthosNote(Fit.TIGHT, carries + "may stutter.");
    }

    /** "Native 720p 30": the running step on the stats pill. */
    static String pillStep(Step s) {
        return s.sizeLabel() + " " + s.fps;
    }

    /** The toast after Auto quality lowered the next start. */
    static String stepDownMessage(Step next) {
        return "Slow connection. Next stream starts at " + next.summary() + ".";
    }

    /** The toast when Fix my stream lowered the picture. */
    static String fixStreamToast(Step s) {
        return "Lowered to " + s.summary() + ".";
    }

    /** Toast when already at the smoothest rung. */
    static String alreadySmoothestText() {
        return "Already on the smoothest picture. Try moving closer to the router.";
    }

    /** The TV quality screen's line under its title; null when the speed is not known. */
    static String tvLinkLine(int downlinkKbps) {
        return downlinkKbps <= 0 ? null : "This connection carries " + downlinkText(downlinkKbps);
    }

    /** Does the next start differ from the stream that is running? (A step is only used at a start.) */
    static boolean isPending(Step next, Step running) {
        return running != null && next != null && !next.equals(running);
    }

    /**
     * Whether the TV Quality screen shows "Apply and reconnect": whenever the next start differs from the
     * running stream. With no running step known (the stream did not report one), a card picked on
     * this screen still counts, so the row never vanishes right after a choice.
     */
    static boolean applyOffered(Step next, Step running, boolean pickedHere) {
        if (running == null) return pickedHere;
        return isPending(next, running);
    }
}
