package app.kynthos.home;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The stream numbers the stats pill shows (round-9-stream-tools.html, frames 1 and 2), and how
 * they are read. Every value comes from what the stream engine already measures once a second
 * (MediaCodecDecoderRenderer): nothing here is estimated or invented. A value that was not
 * measured is negative, and the pill leaves it out.
 */
public final class StreamStats {
    /** Loss at or above this share of frames is a warning (amber). */
    static final float LOSS_WARN_PERCENT = 1f;
    static final float LOSS_BAD_PERCENT = 5f;
    /** Network round trip plus decode, in milliseconds. */
    static final int DELAY_WARN_MS = 40;
    static final int DELAY_BAD_MS = 80;
    /**
     * Share of the frames that arrived which the screen actually showed, under which the stream
     * counts as a warning or as bad. The requested frame rate is not used: a host limiter can
     * send fewer frames than asked, and that is not a fault of the link or the screen.
     */
    static final float FPS_WARN_SHARE = 0.9f;
    static final float FPS_BAD_SHARE = 0.6f;

    private StreamStats() {}

    public enum Health { OK, WARN, BAD }

    /** One second of the stream, measured on the phone or TV. Immutable. */
    public static final class Snapshot {
        public final float fps;
        public final float receivedFps;
        public final float renderedFps;
        public final int rttMs;
        public final float decodeMs;
        /** Average host encode latency in ms, or -1 when the host reports none. */
        public final float hostMs;
        public final float lossPercent;
        public final int framesLost;
        /** Measured download rate in Mb/s, or -1 when Android cannot say. */
        public final float bitrateMbps;
        public final int width;
        public final int height;
        public final String codec;
        public final float targetFps;

        public Snapshot(float fps, float receivedFps, float renderedFps, int rttMs, float decodeMs,
                        float hostMs, float lossPercent, int framesLost, float bitrateMbps,
                        int width, int height, String codec, float targetFps) {
            this.fps = fps;
            this.receivedFps = receivedFps;
            this.renderedFps = renderedFps;
            this.rttMs = rttMs;
            this.decodeMs = decodeMs;
            this.hostMs = hostMs;
            this.lossPercent = lossPercent;
            this.framesLost = framesLost;
            this.bitrateMbps = bitrateMbps;
            this.width = width;
            this.height = height;
            this.codec = codec;
            this.targetFps = targetFps;
        }

        /** Network round trip plus decode, plus the host's encode when it reports it. */
        public int delayMs() {
            return Math.round(rttMs + decodeMs + (hostMs > 0 ? hostMs : 0));
        }
    }

    /** Frames shown over frames that arrived; 1 when none arrived (see {@link #stalled}). */
    static float renderedShare(Snapshot s) {
        return s.receivedFps > 0 ? s.renderedFps / s.receivedFps : 1f;
    }

    /** No frames arrived at all while the stream is meant to be running. */
    static boolean stalled(Snapshot s) {
        return s.targetFps > 0 && s.receivedFps <= 0;
    }

    public static Health health(Snapshot s) {
        int delay = s.delayMs();
        boolean fpsBad = stalled(s) || renderedShare(s) < FPS_BAD_SHARE;
        if (s.lossPercent >= LOSS_BAD_PERCENT || fpsBad || delay >= DELAY_BAD_MS) return Health.BAD;
        boolean fpsWarn = renderedShare(s) < FPS_WARN_SHARE;
        if (s.lossPercent >= LOSS_WARN_PERCENT || fpsWarn || delay >= DELAY_WARN_MS) return Health.WARN;
        return Health.OK;
    }

    /** True when the delay number itself is the problem, so the pill paints it amber. */
    public static boolean delayIsHigh(Snapshot s) {
        return s.delayMs() >= DELAY_WARN_MS;
    }

    public static String healthWord(Health h) {
        switch (h) {
            case BAD: return "struggling";
            case WARN: return "busy";
            default: return "healthy";
        }
    }

    public static String fpsText(Snapshot s) {
        return Math.round(s.fps) + " fps";
    }

    public static String delayText(Snapshot s) {
        return s.delayMs() + " ms";
    }

    /** "42 Mb/s", or null when the bitrate was not measured. */
    public static String bitrateText(Snapshot s) {
        if (s.bitrateMbps < 0) return null;
        return s.bitrateMbps >= 10
                ? Math.round(s.bitrateMbps) + " Mb/s"
                : String.format(Locale.US, "%.1f Mb/s", s.bitrateMbps);
    }

    /** The pill's parts, in order: fps, delay, then bitrate when measured. */
    public static List<String> pillParts(Snapshot s) {
        List<String> parts = new ArrayList<>();
        parts.add(fpsText(s));
        parts.add(delayText(s));
        String b = bitrateText(s);
        if (b != null) parts.add(b);
        return parts;
    }

    /** Label and value rows of the expanded pill, top to bottom (no host row: that is separate). */
    public static List<String[]> rows(Snapshot s) {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"frames", Math.round(s.fps) + " fps · " + s.framesLost + " dropped"});
        rows.add(new String[]{"decode", String.format(Locale.US, "%.1f ms", s.decodeMs)});
        rows.add(new String[]{"network", s.rttMs + " ms · " + String.format(Locale.US, "%.1f", s.lossPercent) + " % lost"});
        String b = bitrateText(s);
        if (b != null) rows.add(new String[]{"bitrate", b});
        rows.add(new String[]{"video", s.width + "×" + s.height + " " + s.codec});
        return rows;
    }

    /** "HEVC 10-bit", "H.264", "AV1": from the stream's video format flags. */
    public static String codecName(boolean h264, boolean h265, boolean av1, boolean tenBit) {
        String name = av1 ? "AV1" : h265 ? "HEVC" : h264 ? "H.264" : "video";
        return tenBit ? name + " 10-bit" : name;
    }

    /** A bounded history for the sparkline: the newest value last, at most {@code max} kept. */
    public static List<Float> pushHistory(List<Float> history, float value, int max) {
        List<Float> next = new ArrayList<>(history);
        next.add(value);
        while (next.size() > max) next.remove(0);
        return next;
    }
}
